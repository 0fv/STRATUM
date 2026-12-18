"""Build the eight STRATUM overlays from independent, pinned inputs (no network)."""
import csv
from hashlib import sha256
from io import TextIOWrapper
import math
import json
from pathlib import Path
import re
import struct
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
INPUT = ROOT / 'fixtures/annotations'
ASSETS = ROOT / 'app/src/main/assets'
DEEP = 'name,ra,dec,diameter,mag,alias'


def check(value, message):
    if not value:
        raise ValueError(message)


def rows(source, path, sep=','):
    with TextIOWrapper(source.open(path), encoding='utf-8-sig', newline='') as f:
        yield from csv.DictReader(f, delimiter=sep)


def table(header, records):
    # The native reader splits at every comma. Quoting a comma doesn't escape it.
    lines = [header]
    for fields in records:
        record = ','.join(fields)
        check(record.count(',') == header.count(',') and not set(record) & set('\n\r\0'), record)
        lines.append(record)
    return ('\n'.join(lines) + '\n').encode()


def aliases(values):
    return '/'.join(dict.fromkeys(s.strip() for s in values if s.strip() not in ('', '-')))


def degrees(value):
    h, m, s = map(float, value.lstrip('+-').split(':'))
    return (-1 if value.startswith('-') else 1) * (h + m / 60 + s / 3600)


def designation(value):
    # Keep the OpenNGC spelling as an alias for multi-galaxy systems.
    value = re.sub(r'^(NGC|IC)0*', r'\1', value)
    return re.sub(r' NED0*(\d+)$', r'_\1', value)


def deep_sky(source, out):
    lists = {'NGC': [], 'IC': []}
    messier = {}
    for file in ('NGC.csv', 'addendum.csv'):
        for r in rows(source, 'OpenNGC/database_files/' + file, ';'):
            if not r['RA'] or not r['Dec']:
                check(r['Type'] == 'NonEx', r['Name'])
                continue
            name = designation(r['Name'])
            if name == 'M102':  # Addendum lists a possible duplicate of M101. Keep the NGC5866 convention.
                continue
            details = [f"{degrees(r['RA']) * 15:.7f}", f"{degrees(r['Dec']):.7f}",
                       r['MajAx'], r['V-Mag'] or r['B-Mag']]
            names = r['Common names'].split(',')
            for k in lists:
                names += [designation(k + n.strip()) for n in r[k].split(',') if n.strip()]
            number = 102 if name == 'NGC5866' else int(r['M'] or 0)
            if number:
                check(number not in messier, number)
                messier[number] = [f'M{number}', *details, aliases([name, *names])]
            for k in lists:
                if name.startswith(k):
                    extra = [r['Name']] if ' NED' in r['Name'] else []
                    lists[k].append([name, *details, aliases(names + extra)])
    check(set(messier) == set(range(1, 111)), 'Messier coverage')
    out['messier.csv'] = table(DEEP, [messier[i] for i in sorted(messier)])
    for k, records in lists.items():
        out[k.lower() + '.csv'] = table(DEEP, records)


def j2000(a, b, t):
    # IAU 1976 precession, transposed from J2000 -> catalogue equinox.
    scale = math.pi / 648000
    zeta = (2306.2181 + (0.30188 + 0.017998*t)*t)*t*scale
    z = (2306.2181 + (1.09468 + 0.018203*t)*t)*t*scale
    theta = (2004.3109 - (0.42665 + 0.041833*t)*t)*t*scale
    a, b = math.radians(a)-z, math.radians(b)
    x, y, v = math.cos(b)*math.cos(a), math.cos(b)*math.sin(a), math.sin(b)
    return (math.degrees(math.atan2(y, x*math.cos(theta)+v*math.sin(theta))-zeta)%360,
            math.degrees(math.asin(v*math.cos(theta)-x*math.sin(theta))))


def reference_centres(path, kind):
    """Independent audit only. The NASA reference archives never ship."""
    import gzip
    file, pin = {
        'LDN': ('ldn', '23796fee4a3ca4609b58585386c8668d7b32c28188136d417317691afc72071d'),
        'Sh2': ('hiiregion', '4a34d07d16a956de4642d54cabce1b606bf6e90415dbaef32944534700bd03ef')
    }[kind]
    data = (path / (file + '.tdat.gz')).read_bytes()
    check(sha256(data).hexdigest() == pin, file)
    result = {}
    for line in gzip.decompress(data).decode('latin1').splitlines():
        row = line.split('|')
        if kind == 'LDN' and line.startswith('LDN '):
            result[int(row[0][4:])] = (float(row[1]), float(row[2]))
        if kind == 'Sh2' and len(row) > 17 and row[14].startswith('S'):
            result[int(row[14][1:])] = (float(row[15]), float(row[4]))
    return result


def separation(point, centre):
    a, b = point
    u, v = centre
    x = math.sin(math.radians(b-v)/2)**2
    y = math.cos(math.radians(b))*math.cos(math.radians(v))*math.sin(math.radians(a-u)/2)**2
    return math.degrees(2*math.asin(math.sqrt(min(1.0, x+y))))


def decisions(path, kind, cloud):
    refs = reference_centres(path, kind)
    check(cloud.keys() <= refs.keys(), kind)
    result = {}
    for n, ref in sorted(refs.items()):
        if n in cloud:
            raw = tuple(map(float, cloud[n][:2]))
            moved = j2000(*raw, -0.5 if kind == 'LDN' else -1)
            if separation(moved, ref) <= 0.03:
                continue
            if separation(raw, ref) <= 0.03:
                result[n] = 'J2000'
                continue
        # Individual missing or conflicting pointings, rounded to ~4 arcseconds.
        result[n] = [round(x, 3) for x in ref]
    return result


def clouds(source, out, reference=None):
    ldn, sh = {}, {}
    for row in rows(source, 'Cosmic_Explorer/catalog/nebulae.csv'):
        if row["ID"] == "CE-N-913":  # Duplicate Sh2-279. Prefer the NGC 1977 identification.
            continue
        others = row['Other_Names'].split(', ')
        for code in others:
            match = re.fullmatch(r'(LDN|Sh2) (\d+)', code)
            if not match:
                continue
            group, n = match[1], int(match[2])
            coords = [row['RA_deg'], row['DEC_deg']]
            dest = ldn if group == 'LDN' else sh
            check(n not in dest, code)
            if group == 'Sh2':
                coords.append(aliases([row['Primary_Name'], *(x for x in others if x != code)]))
            dest[n] = coords
    exceptions = json.loads((INPUT/'epochs.json').read_text())
    for kind, records in [('LDN', ldn), ('Sh2', sh)]:
        overrides = {int(k): v for k, v in exceptions[kind].items()}
        if reference:
            check(decisions(reference, kind, records) == overrides, 'Epoch audit: ' + kind)
        for n in sorted(records.keys() | overrides.keys()):
            point = overrides.get(n)
            if point == 'J2000':
                continue
            if point is None:
                rec = records[n]
                a, b = j2000(float(rec[0]), float(rec[1]), -0.5 if kind == 'LDN' else -1)
                rec[:2] = [f'{a:.6f}', f'{b:.6f}']
            else:
                records[n] = list(map(str, point))
                if kind == 'Sh2':
                    # Discard aliases of incorrectly associated objects as well.
                    records[n].append({131:'IC 1396', 252:'Monkey Head Nebula',
                                       296:'Seagull Nebula', 276:"Barnard's Loop"}.get(n, ''))
        if reference:
            centres = reference_centres(reference, kind)
            check(records.keys() == centres.keys(), kind)
            errors = [separation(tuple(map(float, records[n][:2])), centre) for n, centre in centres.items()]
            check(max(errors) <= 0.03, 'Pointing outside reference tolerance')
            print(kind, len(errors), 'centres verified, maximum offset %.6f degrees' % max(errors))
    check(len(ldn) == 1787 and set(sh) == set(range(1, 314)), 'Cloud coverage')
    out['ldn.csv'] = table('name,ra,dec', ([f'LdN-{n}', *ldn[n]] for n in sorted(ldn)))
    out['sh2.csv'] = table('name,ra,dec,alias', ([f'Sh2-{n}', *sh[n]] for n in sorted(sh)))


def star_rows(source):
    greek = {'alp':'alf', 'the':'tet', 'mu':'mu.', 'nu':'nu.', 'xi':'ksi',
             'pi':'pi.', 'omi':'omi', 'chi':'chi'}
    for r in rows(source, 'HYG/hygdata_v41.csv'):
        if r['id'] == '0' or not any(r[k] for k in ('proper', 'bayer', 'flam', 'var')):
            continue
        names = []
        if r['bayer']:
            bayer, _, suffix = r['bayer'].lower().partition('-')
            key = greek.get(bayer, bayer) + suffix.zfill(2) if suffix else greek.get(bayer, bayer)
            names += [key + ' ' + r['con'], r['bayer'] + ' ' + r['con']]
        names += [r[k] + ' ' + r['con'] for k in ('flam', 'var') if r[k]]
        names += [r['proper'], r['bf']]
        names += [k.upper() + r[k] for k in ('hip', 'hd', 'hr') if r[k]]
        name, *other = aliases(names).split('/')
        yield [name, f"{float(r['ra']) * 15:.7f}", r['dec'], r['pmra'], r['pmdec'],
               r['mag'], aliases(s for s in other if s.lower() != name.lower())]


def constellations(source, out):
    names = dict(re.findall(r'^([A-Za-z]{3})\s+"([^"]+)"',
                 source.read('Stellarium/constellation_names.eng.fab').decode(), re.M))
    # Use the exact same segments as the offline map, in modern.fab order.
    binary = (ASSETS / 'western.bin').read_bytes()
    segments = list(struct.iter_unpack('>ffff', binary))
    labels, start = [], 0
    for line in (ROOT / 'fixtures/constellations/modern.fab').read_text().splitlines():
        parts = line.partition('#')[0].split()
        if not parts:
            continue
        end = start + int(parts[1])
        points = {xy for s in segments[start:end] for xy in (s[:2], s[2:])}
        # Spherical centre handles fields crossing 0h and the poles.
        xyz = [(math.cos(b)*math.cos(a), math.cos(b)*math.sin(a), math.sin(b))
               for a, b in (map(math.radians, p) for p in sorted(points))]
        x, y, z = map(math.fsum, zip(*xyz))
        labels.append([names.pop(parts[0]), parts[0], f'{math.degrees(math.atan2(y,x)) % 360:.6f}',
                       f'{math.degrees(math.atan2(z,math.hypot(x,y))):.6f}'])
        start = end
    check(start == len(segments) and not names and len(labels) == 88, 'Constellation coverage')
    out['constellations.csv'] = table('ra,dec,ra1,dec1', ([f'{v:.7f}' for v in s] for s in segments))
    out['constellationsnames.csv'] = table('name,alias,ra,dec', labels)


def generate(reference=None):
    pins = {n: h for h, n in (line.split('  ', 1) for line in (INPUT/'SHA256SUMS').read_text().splitlines())}
    with ZipFile(INPUT/'sources.zip') as source:
        check(sorted(pins) == sorted(source.namelist()), 'Source set')
        for n, h in pins.items():
            check(sha256(source.read(n)).hexdigest() == h, n)
        out = {}
        deep_sky(source, out)
        clouds(source, out, reference)
        constellations(source, out)
        out['stars.csv'] = table('name,ra,dec,pmra,pmdec,mag,alias', star_rows(source))
    for name, raw in out.items():
        header, *records = raw.decode().splitlines()
        for record in records:
            r = dict(zip(header.split(','), record.split(',')))
            for suffix in ('', '1') if 'ra1' in r else ('',):
                check(0 <= float(r['ra'+suffix]) < 360 and -90 <= float(r['dec'+suffix]) <= 90, record)
            check('name' not in r or r['name'].strip(), record)
    return out
