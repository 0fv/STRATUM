"""Fetch or locally verify the source archives for the bundled ARM64 runtime."""
import argparse
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
from pathlib import Path
import subprocess
import tempfile
from urllib.parse import quote

ROOT = Path(__file__).resolve().parents[1]
MIRRORS = ("https://deb.debian.org/debian/",
           "https://snapshot.debian.org/archive/debian/20261217T060000Z/")


def digest(path):
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1 << 20), b''):
            h.update(chunk)
    return h.hexdigest()


def retrieve(folder, item, fetch):
    path = Path(item['path'])
    if path.is_absolute() or '..' in path.parts:
        raise ValueError(path)
    target = folder / path

    def matches(p):
        return (p.is_file() and p.stat().st_size == item['size']
                and digest(p) == item['sha256'])

    if matches(target):
        return True
    if fetch:
        target.parent.mkdir(parents=True, exist_ok=True)
        urls = item.get('urls') or [prefix + quote(str(path),safe='/+~') for prefix in MIRRORS]
        for url in urls:
            with tempfile.NamedTemporaryFile(dir=target.parent, delete=False) as tmp:
                temp = Path(tmp.name)
            try:
                result = subprocess.run(['curl','--proto','=https','-fsSL','--max-time','180',
                                         '--connect-timeout','12','--retry','1','-o',str(temp),url])
                if result.returncode == 0 and matches(temp):
                    temp.replace(target)
                    return True
            finally:
                temp.unlink(missing_ok=True)
    print('Missing or invalid:', path, flush=True)
    return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--fetch', action='store_true')
    args = parser.parse_args()
    ledger = json.loads((ROOT / 'app/src/main/assets/notices/runtime-sources.json').read_text())
    ledger['debian'].update(json.loads((ROOT / 'native/siril/build-sources.json').read_text()))
    items = [item for group in ledger['debian'].values() for item in group]
    items.extend(ledger.get('termux', []))
    with ThreadPoolExecutor(max_workers=5) as workers:
        count = sum(workers.map(lambda x: retrieve(args.directory,x,args.fetch),items))
    print(f'Checked SHA-256: {count}/{len(items)}')
    if count != len(items):
        raise SystemExit(1)


if __name__ == '__main__':
    main()
