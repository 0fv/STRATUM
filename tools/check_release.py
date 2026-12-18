"""Verify the full local build. A successful check does not grant redistribution rights."""
import argparse
import csv
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import shutil
import tarfile
import zlib
from zipfile import ZipFile
import static_notices
import native_inventory
from siril_tables import LEGACY
from android_sources import coordinates
from practice_field import OUTPUTS, generate
from trim_astrometry import PREFIX, allowed

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / 'app/src/main'
ASSETS = MAIN / 'assets'
ABI = 'arm64-v8a'
LIBS = MAIN / 'jniLibs' / ABI
RETIRED = set(LEGACY.values()) | set((ROOT / 'tools/retired-assets.sha256').read_text().splitlines())


def require(value, message):
    if not value:
        raise SystemExit(message)


VIDEO = re.compile(r'lib(?:ffms2|avcodec|avformat|avutil|avfilter|avdevice|swscale|swresample|postproc|x264|x265)\.so(?:\.|$)')


def check_elf():
    """Trace actual DT_NEEDED entries, including libraries renamed for the APK."""
    ndk = os.getenv('ANDROID_NDK_HOME')
    reader = next(Path(ndk).glob('toolchains/llvm/prebuilt/*/bin/llvm-readelf'), None) if ndk else None
    reader = reader or shutil.which('llvm-readelf') or shutil.which('readelf')
    require(reader, 'Set ANDROID_NDK_HOME or install readelf')
    files = sorted(LIBS.glob('libsky*.so'))
    tree = {}
    names = {s: f for f, s in (line.split() for line in (ASSETS / 'siril/sonames').read_text().splitlines())}
    data = subprocess.check_output([reader, '-dW', *files], text=True, env=dict(os.environ, LC_ALL='C'))
    for line in data.splitlines():
        if line.startswith('File:'):
            current = Path(line[5:].strip()).name
            tree[current] = set()
        tag = re.search(r'\((NEEDED|SONAME)\).*?\[(.*?)\]', line)
        if not tag:
            continue
        kind, dep = tag.groups()
        require(not VIDEO.match(dep), f'Video library: {current} -> {dep}')
        if kind == 'NEEDED':
            require(dep in names, f'Unresolved: {current} -> {dep}')
            tree[current].add(names[dep])
        else:
            require(names.get(dep) == current, f'Unexpected SONAME: {current} -> {dep}')
    require(set(tree) == {f.name for f in files}, 'Missing ELF output')
    todo = ['libskyengine.so']
    used = set()
    while todo:
        node = todo.pop()
        if node not in used:
            used.add(node)
            todo.extend(tree[node] - used)
    require(used == set(tree), 'Unreferenced libraries: ' + str(sorted(set(tree) - used)))
    print('Siril ELF dependency closure verified:', len(used) - 1, 'libraries')


def check_practice():
    field = generate()
    require(all(p.read_bytes() == field for p in OUTPUTS), 'Unexpected practice FITS')
    for directory in ('validation', 'fixtures', 'docs/manuals'):
        for path in (ROOT / directory).rglob('*'):
            if path.suffix.lower() in {'.png', '.pdf'} and path.is_file():
                require(sha256(path.read_bytes()).hexdigest() not in RETIRED, 'Retired asset: ' + str(path))
    with tarfile.open(ROOT / 'native/astrometry.tgz') as archive:
        names = set()
        for entry in archive:
            require(entry.isfile() and allowed(entry.name) and entry.name not in names,
                    'Unexpected Astrometry.net entry: ' + entry.name)
            names.add(entry.name)
        for path, notice in [('LICENSE', 'Astrometry-LICENSE'), ('libkd/LICENSE', 'Libkd-LICENSE'),
                             ('gsl-an/COPYING', 'GSL-COPYING')]:
            require(archive.extractfile(PREFIX + path).read() == (ASSETS / 'notices' / notice).read_bytes(),
                    'Missing or changed notice: ' + notice)
    print('Synthetic FITS and Astrometry.net build inputs verified:', len(names), 'files')


def check_siril_assets():
    """Audit the source archive, CLI GResource and standalone profiles together."""
    notices = ASSETS / 'notices'
    credits = (notices / 'Siril-artwork.txt').read_text()
    profiles = ASSETS / 'siril/icc'
    engine = (LIBS / 'libskyengine.so').read_bytes()
    with tarfile.open(ROOT / 'native/siril/siril-1.4.5.tar.gz') as src:
        def read(name):
            return src.extractfile('siril-1.4.5/' + name).read()
        caller = read('src/core/icc_profile.c')
        header = read('src/core/icc_default_profiles.h')
        require(b'STRATUM_ICC_DIR' in header and b'STRATUM_ICC_DIR' in engine,
                'Siril standalone profile loader missing')
        for name, digest in {
            'check_menu.svg': '90a360ea5c34e18987df718d36ae8c8dc462938cdea0b5e94a288690a595add4',
            'CIE1931.svg': '036cdc55ff4b13e014929d0f5d79e490361cc9c065a0a6a4a8160eca8da68e11',
        }.items():
            require(sha256(read('pixmaps/' + name)).hexdigest() == digest, 'Review artwork: ' + name)

    # In this GLib build each inline resource follows its key, alignment
    # padding, little-endian length and G_RESOURCE_FLAGS_COMPRESSED flag.
    for name, marker in [(b'check_menu.svg', b'stratum-proof'), (b'CIE1931.svg', b'494.6 525.8'),
                         (b'icc_gamut_dialog.ui', b'Myndex')]:
        pattern = re.escape(name) + rb'\x00{0,7}(.{4})\x01\x00\x00\x00(?=\x78)'
        matches = list(re.finditer(pattern, engine, re.S))
        require(len(matches) == 1, 'Missing or duplicate Siril resource: ' + name.decode())
        entry = matches[0]
        raw = zlib.decompressobj().decompress(engine[entry.end():entry.end()+65536], 65536)
        require(len(raw) == int.from_bytes(entry[1], 'little') and marker in raw,
                'Siril resource differs: ' + name.decode())

    lines = (notices / 'Siril-profiles.sha256').read_text().splitlines()
    names = set()
    for line in lines:
        digest, name = line.split('  ', 1)
        require(name.endswith('.icc') and Path(name).name == name and name not in names, name)
        names.add(name)
        raw = (profiles / name).read_bytes()
        require(sha256(raw).hexdigest() == digest and raw[36:40] == b'acsp', 'Changed profile: ' + name)
        require(name in credits and name.encode() in caller and name.encode() in engine, name)
        require(raw not in engine and raw not in header and (name[:-4] + '_icc[]').encode() not in header,
                'Embedded ICC profile: ' + name)
    require(len(names) == 12 and names == {p.name for p in profiles.glob('*.icc')},
            'Unexpected Siril profile inventory')
    with ZipFile(ASSETS / 'siril/notices.zip') as archive:
        require(archive.read('base-files/usr/share/common-licenses/CC-BY-SA-3.0').strip(),
                'Missing Elle Stone licence')
    print('Siril artwork and 12 standalone ICC profiles verified')


def supplement_notice(name):
    if name == 'siril/notices.zip':
        return 'notices/siril-notices.zip'
    return 'notices/' + name if name.startswith('licenses/') else name


SUPPLEMENT_FILES = {
    'README.md': 'tools/supplement.md',
    'THIRD_PARTY.md': 'THIRD_PARTY.md',
    'notices/build-sources.json': 'native/siril/build-sources.json',
    'notices/dependencies.json': 'native/siril/dependencies.json',
}


def check_notices():
    static_notices.check()
    check_siril_assets()
    material = (ROOT / 'tools/materials.sha256').read_text().splitlines()
    pinned = {p: h for h, p in (line.split('  ', 1) for line in material)}
    require(len(pinned) == len(material), 'Duplicate supplement record')
    for name, path in SUPPLEMENT_FILES.items():
        require(native_inventory.digest(ROOT / path) == pinned.get(name), 'Stale supplement: ' + name)
    require('notices/native-sources.tsv' in pinned, 'Missing native licence inventory')
    for row in (ROOT / 'tools/notice-files.sha256').read_text().splitlines():
        digest, path = row.split('  ', 1)
        require(sha256((ASSETS / path).read_bytes()).hexdigest() == digest, 'Notice changed: ' + path)
        name = supplement_notice(path)
        require(pinned.get(name) == digest, 'Stale supplement notice: ' + path)
    with (ASSETS / 'notices/android-sources.tsv').open() as stream:
        sources = list(csv.DictReader(stream, delimiter='\t'))
    require([(r['coordinate'], r['source'], r['url']) for r in sources] == list(coordinates()),
            'Android source coordinates do not match the runtime')
    require(all(re.fullmatch('[0-9a-f]{64}', r['sha256']) for r in sources), 'Android source hashes')


def check_inventory():
    native_inventory.check()
    check_notices()
    check_practice()
    require((ROOT / 'NOTICE.md').read_bytes() == (ASSETS / 'notices/NOTICE.md').read_bytes(),
            'Project and APK notices differ')
    ledger = json.loads((ASSETS / 'notices/runtime-sources.json').read_text())
    for row in (ROOT / 'tools/catalogue-outputs.sha256').read_text().splitlines():
        h, name = row.split('  ', 1)
        require(sha256((ASSETS / name).read_bytes()).hexdigest() == h, 'Catalogue mismatch: ' + name)
    with (ASSETS / 'notices/runtime-audit.tsv').open() as stream:
        audit = list(csv.DictReader(stream, delimiter='\t'))
    require(sorted(r['file'] for r in audit) == sorted(ledger['libraries']), 'Incomplete runtime audit')
    with ZipFile(ASSETS / 'siril/notices.zip') as archive:
        for r in audit:
            record = ledger['libraries'][r['file']]
            require(all(r[k] == record[k] for k in ('soname', 'package', 'source'))
                    and r['library_sha256'] == record['sha256'], r['file'])
            require(all(n in archive.namelist() for n in r['notices_zip_entries'].split(',')), r['package'])
    with (ASSETS / 'notices/android-runtime.tsv').open() as stream:
        android = list(csv.DictReader(stream, delimiter='\t'))
    with ZipFile(ASSETS / 'notices/android-notices.zip') as archive:
        require(len({r['coordinate'] for r in android}) == len(android) == 59, 'Android dependency count')
        for r in android:
            prefix = r['coordinate'].replace(':', '/') + '/'
            require(any(n.startswith(prefix) and n.endswith('.pom') for n in archive.namelist()), prefix)
    pairs = [line.split() for line in (ASSETS / 'siril/sonames').read_text().splitlines()]
    names = dict(pairs)
    require(len(names) == len(pairs) and set(names) == set(ledger['libraries']), 'Runtime inventory mismatch')
    expected = set(names) | {'libstratum.so', 'libskyengine.so'}
    require(expected == {p.name for p in LIBS.glob('*.so')}, 'Unexpected or missing native libraries')
    deps = ROOT / 'native/siril/dependencies.json'
    records = json.loads(deps.read_text())
    require(set(names.values()) == set(records['libs']) and len(set(names.values())) == len(names),
            'Siril manifest and SONAME list differ')
    require(not any(VIDEO.match(n) for n in names.values()), 'Unexpected video runtime')
    require(not any(s.split('@')[0] in {'ffmpeg', 'ffms2', 'x264', 'x265'} for s in ledger['debian']),
            'Unexpected video sources')
    with ZipFile(ASSETS / 'siril/notices.zip') as notices:
        require(notices.read('dependencies.json') == deps.read_bytes(), 'Siril dependency records differ')
    pins = {n: h for line in (ROOT/'native/glibc/SHA256SUMS').read_text().splitlines() for h, n in [line.split()]}
    with ZipFile(ASSETS / 'siril/notices.zip') as archive:
        for item in ('Dockerfile','build.sh','toolchain.tsv','SHA256SUMS'):
            require(archive.read('stratum-glibc/' + item) == (ROOT/'native/glibc'/item).read_bytes(), item)
    for name, row in ledger['libraries'].items():
        require(row['soname'] == names[name], name)
        owner = records['libs'][names[name]][1]
        if owner == 'libc6':
            require(pins[row['soname']] == row['sha256'], name)
            require(row['package'] == 'stratum-glibc' and row['source'] == 'glibc@2.44+stratum1' and len(ledger['termux']) >= 2, name)
        else:
            package = records['packages'][owner]
            source = package.get('Source', owner)
            version = source.partition(' (')[2].removesuffix(')') or package['Version']
            key = source.split()[0] + '@' + version
            require(row['package'] == owner and row['source'] == key and ledger['debian'].get(key), name)
        require(sha256((LIBS / name).read_bytes()).hexdigest() == row['sha256'], 'Library hash mismatch: ' + name)
    print(f'Runtime sources mapped: {len(names)} libraries, {len(ledger["debian"])} Debian sources plus locally built glibc')


def check_apk(path):
    tools = Path(os.environ['ANDROID_HOME']) / 'build-tools/35.0.0'
    signing = subprocess.check_output([tools/'apksigner', 'verify', '--print-certs', path], text=True)
    cert = (ROOT/'tools/release-cert.sha256').read_text().strip()
    require(re.findall(r'Signer #\d+ certificate SHA-256 digest: (\w+)', signing) == [cert], 'Wrong certificate')
    metadata = subprocess.check_output([tools/'aapt', 'dump', 'badging', path], text=True)
    config = (ROOT/'app/build.gradle').read_text()
    version = re.search(r"versionName '([^']+)'", config)[1]
    code = re.search(r'versionCode (\d+)', config)[1]
    require(metadata.startswith(f"package: name='sky.stratum' versionCode='{code}' versionName='{version}'")
            and 'application-debuggable' not in metadata, 'Unexpected application identity or debug build')
    with ZipFile(path) as apk:
        expected = {f'lib/{ABI}/{lib.name}' for lib in LIBS.glob('*.so')}
        expected.add(f'lib/{ABI}/libandroidx.graphics.path.so')
        actual = [name for name in apk.namelist() if name.startswith('lib/') and not name.endswith('/')]
        require(sorted(actual) == sorted(expected), 'Unexpected or missing APK libraries')
        with ZipFile(ASSETS / 'notices/android-notices.zip') as notices:
            file, = [n for n in notices.namelist() if n.endswith('/arm64.sha256')]
            h, library = notices.read(file).decode().split()
            require(sha256(apk.read(f'lib/{ABI}/{library}')).hexdigest() == h, library)
        for lib in LIBS.glob('*.so'):
            require(apk.read(f'lib/{ABI}/{lib.name}') == lib.read_bytes(), lib.name)
        for item in ASSETS.rglob('*'):
            if item.is_file() and not item.name.startswith('.'):
                require(apk.read('assets/' + item.relative_to(ASSETS).as_posix()) == item.read_bytes(), item.name)
    print(f'APK {version} ({code}) signed by {cert}. Native files and assets match.')


def check_supplement(path):
    manifest = (ROOT / 'tools/materials.sha256').read_bytes()
    entries = {}
    for line in manifest.decode().splitlines():
        digest, name = line.split('  ', 1)
        require(name not in entries and '..' not in Path(name).parts and not Path(name).is_absolute(), name)
        entries[name] = digest
    with ZipFile(path) as archive:
        require(archive.read('materials/SHA256SUMS.txt') == manifest, 'Supplement manifest differs')
        expected = ['materials/' + n for n in entries] + ['materials/SHA256SUMS.txt']
        require(sorted(archive.namelist()) == sorted(expected), 'Supplement file set differs')
        for name, digest in entries.items():
            actual = sha256()
            with archive.open('materials/' + name) as stream:
                for block in iter(lambda: stream.read(1024 * 1024), b''):
                    actual.update(block)
            require(actual.hexdigest() == digest and digest not in RETIRED, name)
        for line in (ROOT / 'tools/notice-files.sha256').read_text().splitlines():
            digest, name = line.split('  ', 1)
            name = supplement_notice(name)
            require(entries.get(name) == digest, 'Supplement notice mismatch: ' + name)
    print('Verified supplement files against source manifest:', len(entries))


def check_source(path):
    """Compare ZIP contents to Git's exported bytes, including checkout EOL rules."""
    require(not subprocess.check_output(['git', 'status', '--porcelain'], cwd=ROOT),
            'Verify a source release in a clean, committed checkout')
    commit = subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT).strip()
    with ZipFile(path) as archive:
        require(archive.comment == commit, 'Expected git archive from this commit')
        members = [m.filename for m in archive.infolist() if not m.is_dir()]
        remaining = set(members)
        require(len(members) == len(remaining), 'Duplicate source entry')
        cmd = ['git', 'archive', '--format=tar', '--prefix=STRATUM/', commit.decode()]
        with subprocess.Popen(cmd, cwd=ROOT, stdout=subprocess.PIPE) as proc:
            with tarfile.open(fileobj=proc.stdout, mode='r|') as stream:
                for item in stream:
                    if item.isdir():
                        continue
                    require(item.isfile() and item.name in remaining, 'Unexpected source: ' + item.name)
                    require(archive.read(item.name) == stream.extractfile(item).read(),
                            'Source archive differs: ' + item.name)
                    remaining.remove(item.name)
        require(proc.returncode == 0 and not remaining, 'Source archive file set differs')
    print('Source archive matches checkout:', len(members), 'files')


def check_paths(path):
    with ZipFile(path) as archive:
        for name in archive.namelist():
            parts = Path(name).parts
            require(not Path(name).is_absolute() and '..' not in parts, name)
            require(not set(parts).intersection({'.git', 'cometels.json.gz', 'local.properties', '.env', 'key.properties',
                                                'keystore.properties', 'signing.properties'}), name)
            require(not name.lower().endswith(('.p12', '.jks', '.keystore', '.password', '.pass', '.pfx',
                                          '.pem', '.key', '.p8')), name)
            data = archive.read(name)
            require(sha256(data).hexdigest() not in RETIRED, 'Retired asset: ' + name)
            require(not any(token in data for token in (os.fsencode(str(Path.home()) + "/"), b'/private/' + b'tmp/stratum-',
                                                         b'/private/' + b'var/folders/')), 'Local path: ' + name)
    print('Checked signing filenames and local paths:', path.name)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--elf', action='store_true', help='Verify Siril ELF linkage with readelf')
    parser.add_argument('--apk', type=Path)
    parser.add_argument('--source', type=Path)
    parser.add_argument('--supplement', type=Path)
    args = parser.parse_args()
    check_inventory()
    if args.elf:
        check_elf()
    if args.apk:
        check_apk(args.apk)
        check_paths(args.apk)
    if args.source:
        check_paths(args.source)
        check_source(args.source)
    if args.supplement:
        check_supplement(args.supplement)
