"""Offline audit of the runtime/ source supplement. Optional --cache checks original debs."""
import argparse
from collections import defaultdict
import io
import json
import lzma
from pathlib import Path
import re
import subprocess
import tarfile
from zipfile import ZipFile

from check_release import ASSETS, LIBS, ROOT, check_inventory, require
from runtime_sources import digest

KEYS = {
    'archive.gpg': '8dbd0029697f8c9b009eeb9a153c6536b62ca031fa0a5b4cec74e8d718fccef6',
    'archive12.gpg': '59dbde1397f8edc4e4aa24829ba36f9583ea5b4480091c34b89dad9e56360a19',
    'tx-termux-autobuilds.gpg': '21c385d5a30107453bd60582d64e2f6e5f5ce11e340ac05e57f943f9c0235420',
}


def signed(folder, release, keys, indexes):
    args = ['gpgv']
    for key in keys:
        require(digest(folder / key) == KEYS[key], key)
        args.extend(['--keyring', str(folder / key)])
    subprocess.run(args + [folder / release], check=True)
    text = (folder / release).read_text()
    for filename, name in indexes.items():
        path = folder / filename
        require(re.search(r'(?m)^ ' + digest(path) + r' +' + str(path.stat().st_size) + r' ' + re.escape(name) + '$', text), name)


def field(block, key, default=None):
    found = re.search('(?m)^' + key + ': (.+)$', block)
    return found[1] if found else default


def paragraphs(path):
    with lzma.open(path, 'rt', errors='replace') as stream:
        lines = []
        for line in stream:
            if line.strip():
                lines.append(line)
            elif lines:
                yield ''.join(lines)
                lines.clear()
        if lines:
            yield ''.join(lines)


def checks(block):
    entries = re.search(r'(?m)^Checksums-Sha256: *\n((?: [^\n]+\n)+)', block)[1]
    return {name: (int(size), h) for h, size, name in (row.split() for row in entries.splitlines())}


def sources(path, ledger):
    wanted = set(ledger['debian'])
    for block in paragraphs(path / 'debian-index/Sources.xz'):
        key = field(block, 'Package') + '@' + field(block, 'Version')
        if key not in wanted:
            continue
        directory = field(block, 'Directory')
        files = checks(block)
        expected = {directory + '/' + name: v for name, v in files.items()}
        actual = {item['path']: (item['size'], item['sha256']) for item in ledger['debian'][key]}
        require(expected == actual, key)
        for name, (size, h) in expected.items():
            f = path / name
            require(f.stat().st_size == size and digest(f) == h, name)
        dsc, = [name for name in files if name.endswith('.dsc')]
        control = (path / directory / dsc).read_text(errors='replace')
        require(field(control, 'Source') + '@' + field(control, 'Version') == key, dsc)
        del files[dsc]
        require(checks(control) == files, dsc)
        wanted.remove(key)
    require(not wanted, str(wanted))
    recipe, libc = ledger['termux']
    for item in (recipe, libc):
        require(digest(path / item['path']) == item['sha256'], item['path'])
    with tarfile.open(path / recipe['path']) as tar:
        script, = [m for m in tar if m.name.endswith('/gpkg/glibc/build.sh')]
        text = tar.extractfile(script).read().decode()
        require('TERMUX_PKG_VERSION=2.44\n' in text and
                'TERMUX_PKG_SHA256=' + libc['sha256'] in text, script.name)


def packages(path, records):
    pending = dict(records['packages'] | records['licenses'])
    for block in paragraphs(path / 'Packages.xz'):
        pkg = field(block, 'Package')
        if pkg in pending and field(block, 'Version') == pending[pkg]['Version']:
            meta = pending.pop(pkg)
            for k in ('Filename', 'SHA256', 'Source'):
                require(field(block, k) == meta.get(k), pkg + ' ' + k)
    require(not pending, str(list(pending)))


def inspect(records, ledger, cache):
    grouped = defaultdict(list)
    report = ['file\tsoname\tsource\tpackage\tpackage_sha256\tmember\tnotices_zip_entries\tlibrary_sha256']
    with ZipFile(ASSETS / 'siril/notices.zip') as z:
        for filename, entry in ledger['libraries'].items():
            name, owner = entry['soname'], entry['package']
            if owner == 'stratum-glibc':
                member = name
                meta = {'SHA256': digest(ROOT / 'native/glibc/SHA256SUMS')}
                notices = ['stratum-glibc/SHA256SUMS', 'stratum-glibc/build.sh',
                           'base-files/usr/share/common-licenses/LGPL-2.1']
                deb = None
            else:
                member = records['libs'][name][0]
                meta = records['packages'][owner]
                provider = 'gcc-17-base' if entry['source'].startswith('gcc-17@') else owner
                notices = [n for n in z.namelist() if n.startswith(provider + '/') and n.endswith('/copyright')]
                deb = 'deb/' + Path(meta['Filename']).name
            require(notices and all(z.read(n).strip() for n in notices), owner)
            if deb:
                grouped[deb].append((filename, member, meta['SHA256']))
            report.append('\t'.join((filename, name, entry['source'], owner, meta['SHA256'],
                                     member, ','.join(notices), entry['sha256'])))
    if cache:
        for deb, items in grouped.items():
            file = cache / deb
            require(digest(file) == items[0][2], deb)
            data = subprocess.check_output(['tar', '-xOf', file, 'data.tar.xz'])
            with tarfile.open(fileobj=io.BytesIO(data), mode='r:xz') as tar:
                for filename, member, _ in items:
                    require(tar.extractfile('./' + member).read() == (LIBS / filename).read_bytes(), filename)
        print('Original packages compared byte for byte:', len(grouped))
    return '\n'.join(report) + '\n'


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('runtime', type=Path)
    parser.add_argument('--cache', type=Path, help='Build directory containing deb/')
    parser.add_argument('--write-report', action='store_true')
    args = parser.parse_args()
    path = args.runtime.resolve()
    check_inventory()
    records = json.loads((ROOT / 'native/siril/dependencies.json').read_text())
    ledger = json.loads((ASSETS / 'notices/runtime-sources.json').read_text())
    signed(path, 'debian-index/InRelease', ['archive.gpg', 'archive12.gpg'],
           {'Packages.xz': 'main/binary-arm64/Packages.xz', 'debian-index/Sources.xz': 'main/source/Sources.xz'})
    packages(path, records)
    ledger['debian'].update(json.loads((ROOT / 'native/siril/build-sources.json').read_text()))
    for name in records['headers']:
        p = records['packages'][name]
        source = p.get('Source', name)
        version = source.partition(' (')[2].removesuffix(')') or p['Version']
        require(source.split()[0] + '@' + version in ledger['debian'], name)
    sources(path, ledger)
    text = inspect(records, ledger, args.cache)
    report = ASSETS / 'notices/runtime-audit.tsv'
    if args.write_report:
        require(args.cache, 'Writing a report requires --cache')
        report.write_text(text)
    require(report.read_text() == text, 'Runtime report is stale')
    print('Verified indexes, source descriptors, notices and', len(text.splitlines()) - 1, 'runtime records')


if __name__ == '__main__':
    main()
