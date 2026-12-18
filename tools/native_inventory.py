"""Build a reviewable ARM64 binary-to-source map. No network, builds or signing."""
import argparse
import csv
import hashlib
import io
import json
from pathlib import Path
import re
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
NOTICES = ASSETS / 'notices'
LIBS = ROOT / 'app/src/main/jniLibs/arm64-v8a'
TABLE = NOTICES / 'native-sources.tsv'
PINS = ROOT / 'tools/native-inputs.sha256'


def require(ok, why):
    if not ok:
        raise SystemExit(why)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def version():
    gradle = (ROOT / 'app/build.gradle').read_text()
    return re.search(r"versionName '([0-9.]+)'", gradle)[1]


def inputs():
    paths = []
    for folder in ('native', 'native/siril', 'native/glibc'):
        paths.extend(p for p in (ROOT / folder).iterdir()
                     if p.is_file() and not p.name.startswith('.') and p.suffix != '.md')
    return ''.join(f'{digest(p)}  {p.relative_to(ROOT).as_posix()}\n' for p in sorted(paths))


def inventory():
    data = json.loads((NOTICES / 'runtime-sources.json').read_text())
    builds = json.loads((ROOT / 'native/siril/build-sources.json').read_text())
    with (ROOT / 'tools/native-licenses.tsv').open() as f:
        rows = list(csv.reader(f, delimiter='\t'))
    terms = dict(rows)
    require(len(rows) == len(terms) and terms.keys() == data['debian'].keys()
            and all(terms.values()), 'Review version-specific terms in tools/native-licenses.tsv')
    with (NOTICES / 'runtime-audit.tsv').open() as f:
        audit = {r['file']: r for r in csv.DictReader(f, delimiter='\t')}
    manifest = (ROOT / 'tools/materials.sha256').read_text().splitlines()
    pins = {n: h for h, n in (row.split('  ', 1) for row in manifest)}
    require(len(pins) == len(manifest), 'Duplicate source path')
    dsc = {}
    for key, files in (data['debian'] | builds).items():
        for item in files:
            require(pins.get('runtime/' + item['path']) == item['sha256'], item['path'])
        dsc[key], = [f for f in files if f['path'].endswith('.dsc')]
    require(len(dsc) == 108, 'Review runtime and build source count')
    for item in data['termux']:
        require(pins.get('runtime/' + item['path']) == item['sha256'], item['path'])
    out = io.StringIO()
    write = csv.writer(out, delimiter='\t', lineterminator='\n').writerow
    write(['file', 'soname_or_module', 'source_version', 'binary_package', 'license_guide',
           'source_entry', 'source_sha256', 'notice_in_assets', 'library_sha256'])
    expected = set(audit) | {'libstratum.so', 'libskyengine.so'}
    require(len(expected) == 149 and expected == {p.name for p in LIBS.glob('*.so')},
            'Unexpected ARM64 files')
    write(['libstratum.so', 'STRATUM JNI', 'STRATUM@' + version(), 'STRATUM',
           'GPL-3.0-or-later; LibRaw LGPL-2.1; see static notices',
           'tools/native-inputs.sha256', hashlib.sha256(inputs().encode()).hexdigest(),
           'notices/NOTICE.md; notices/static-notices.zip; notices/LICENSE.LGPL',
           digest(LIBS / 'libstratum.so')])
    siril = 'native/siril/siril-1.4.5.tar.gz'
    write(['libskyengine.so', 'Siril CLI', 'Siril@1.4.5+STRATUM', 'STRATUM',
           'GPL-3.0-or-later; see bundled component terms', siril, digest(ROOT / siril),
           'siril/notices.zip!siril/LICENSE.md; notices/Build-credits.txt; notices/Siril-artwork.txt',
           digest(LIBS / 'libskyengine.so')])
    for file, row in sorted(audit.items()):
        key = row['source']
        if row['package'] == 'stratum-glibc':
            entry, = [f for f in data['termux'] if f['path'].endswith('.tar.xz')]
            license_guide = 'LGPL-2.1+; GNU LICENSES; Termux patches MIT / file notices'
        else:
            entry = dsc[key]
            license_guide = terms[key]
        require(row['library_sha256'] == digest(LIBS / file), 'Review changed library: ' + file)
        notice = '; '.join('siril/notices.zip!' + n for n in row['notices_zip_entries'].split(','))
        if row['package'] == 'stratum-glibc':
            notice += '; notices/native-notices.zip; notices/Termux-glibc-packages-MIT.txt'
        write([file, row['soname'], key, row['package'], license_guide,
               'materials/runtime/' + entry['path'], entry['sha256'], notice, row['library_sha256']])
    with ZipFile(NOTICES / 'android-notices.zip') as z:
        pin, = [n for n in z.namelist() if n.endswith('/arm64.sha256')]
        binary, name = z.read(pin).decode().split()
    src = 'android/graphics-path-1.0.1-androidx.tar.gz'
    write([name, 'AndroidX (APK only)', 'androidx.graphics:graphics-path:1.0.1',
           'graphics-path-1.0.1.aar', 'Apache-2.0', 'materials/' + src, pins[src],
           'notices/android-notices.zip; notices/Apache-2.0.txt', binary])
    return out.getvalue()


def check():
    require(PINS.read_bytes() == inputs().encode(), 'Native inputs changed. Review builds and licences.')
    require(TABLE.read_bytes() == inventory().encode(), 'Stale native-sources.tsv')
    for path in ('README.md', 'README_EN.md', 'THIRD_PARTY.md', 'app/src/main/jniLibs/README.md',
                 'NOTICE.md'):
        doc = (ROOT / path).read_text()
        for kind in ('source', 'third-party'):
            name = f'STRATUM-{version()}-{kind}-local.zip'
            require(name in doc, f'{path} should point to {name}')
    print('149 checked-in ARM64 files and AndroidX graphics-path mapped to pinned sources')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--write', action='store_true', help='Regenerate only after reviewing source and binary changes')
    if parser.parse_args().write:
        table = inventory()
        PINS.write_bytes(inputs().encode())
        TABLE.write_bytes(table.encode())
    else:
        check()
