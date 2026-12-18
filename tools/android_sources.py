#!/usr/bin/env python3
"""Fetch Google Maven/Maven Central sources, or check the offline copies."""
import argparse
import csv
import hashlib
import re
import subprocess
import tarfile
import tempfile
import zipfile
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

NOTICES = Path(__file__).resolve().parents[1] / 'app/src/main/assets/notices'
LOCK = NOTICES / 'android-sources.tsv'


def coordinates():
    with (NOTICES / 'android-runtime.tsv').open() as stream:
        for row in csv.DictReader(stream, delimiter='\t'):
            coord = row['coordinate']
            if not re.fullmatch(r'[\w.-]+:[\w.-]+:[\w.-]+', coord) or '..' in coord:
                raise ValueError(coord)
            group, module, version = coord.split(':')
            base = ('https://dl.google.com/dl/android/maven2' if group.startswith('androidx.')
                    else 'https://repo.maven.apache.org/maven2')
            name = f'{module}-{version}-sources.jar'
            yield coord, name, f"{base}/{group.replace('.', '/')}/{module}/{version}/{name}"


GRAPHICS = 'graphics-path-1.0.1-androidx.tar.gz'
REVISION = '8a05a22af450d589ef911d772a001a49dcb05b71'
TREE = f'https://android.googlesource.com/platform/frameworks/support/+archive/{REVISION}/graphics/graphics-path.tar.gz'


def graphics(folder, fetch):
    target = folder / GRAPHICS
    if fetch and not target.exists():
        subprocess.run(['curl', '-fsSL', '--proto', '=https', '--max-time', '45', TREE,
                        '-o', str(target)], check=True)
    with tarfile.open(target) as archive, zipfile.ZipFile(folder / 'graphics-path-1.0.1-sources.jar') as jar:
        # Gitiles may regenerate gzip headers. Verify all file contents independently.
        h = hashlib.sha256()
        for member in sorted(archive, key=lambda m: m.name):
            if member.isdir():
                continue
            if not member.isfile() or member.name.startswith('/') or '..' in Path(member.name).parts:
                raise ValueError(member.name)
            h.update(member.name.encode() + bytes(1) + hashlib.sha256(archive.extractfile(member).read()).digest())
        if h.hexdigest() != '82622b228bbf29547c1790b4e565316fe616a83319b3edec70bb53f0a3a3c726':
            raise ValueError(GRAPHICS)
        for name in (n for n in jar.namelist() if n.endswith('.kt')):
            if jar.read(name) != archive.extractfile('src/main/java/' + name).read():
                raise ValueError(name)
    print('Verified graphics-path native source tree and Kotlin files')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path, help='materials/android')
    parser.add_argument('--fetch', action='store_true', help='download missing archives')
    parser.add_argument('--update', action='store_true', help='refresh pins only after review')
    args = parser.parse_args()
    entries = list(coordinates())
    if len({item[1] for item in entries}) != len(entries):
        raise ValueError('Duplicate archive name')
    if args.fetch:
        args.directory.mkdir(parents=True, exist_ok=True)

    def check(entry):
        coord, name, url = entry
        target = args.directory / name
        if args.fetch and not target.exists():
            with tempfile.TemporaryDirectory(dir=args.directory) as temp:
                part = Path(temp) / name
                cmd = ['curl', '-fsSL', '--proto', '=https', '--retry', '1', '--max-time', '40']
                if subprocess.run(cmd + [url, '-o', str(part)]).returncode or not zipfile.is_zipfile(part):
                    print('Unavailable:', coord, flush=True)
                    return ''
                part.rename(target)
        with zipfile.ZipFile(target) as archive:
            if archive.testzip() or not archive.namelist():
                raise ValueError(name)
        digest = hashlib.sha256(target.read_bytes()).hexdigest()
        return f'{coord}\t{name}\t{digest}\t{url}\n'

    with ThreadPoolExecutor(5) as pool:
        rows = list(pool.map(check, entries))
    if not all(rows):
        raise SystemExit('Missing source archives')
    manifest = 'coordinate\tsource\tsha256\turl\n' + ''.join(rows)
    if args.update:
        LOCK.write_text(manifest)
    elif LOCK.read_text() != manifest:
        raise SystemExit('Android sources differ from lock')
    graphics(args.directory, args.fetch)
    print('Android source archives:', len(rows))


if __name__ == '__main__':
    main()
