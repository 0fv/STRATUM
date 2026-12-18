"""Verify catalogue source evidence against Debian's archived signed Sources index."""
import argparse
import json
from pathlib import Path
import tarfile

from audit_runtime import checks, field, paragraphs, signed
from check_release import ROOT, ASSETS, require
from runtime_sources import digest
from siril_tables import LEGACY, PREFIX, SOURCE, DATA, verify
from hashlib import sha256

PACKAGES = {'siril': '1.4.5+ds-1', 'kstars': '5:3.6.2-3'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('runtime', type=Path)
    parser.add_argument('--archives', type=Path, help='Optional original .orig and .debian.tar archives')
    args = parser.parse_args()
    runtime = args.runtime.resolve()
    signed(runtime, 'debian-index/InRelease', ['archive.gpg', 'archive12.gpg'],
           {'debian-index/Sources.xz': 'main/source/Sources.xz'})
    evidence = json.loads((ROOT/'tools/catalogue-origin.json').read_text())
    pending = set(PACKAGES)
    for block in paragraphs(runtime/'debian-index/Sources.xz'):
        pkg = field(block, 'Package')
        if pkg not in pending or field(block, 'Version') != PACKAGES[pkg]:
            continue
        files = checks(block)
        for name, pin in evidence[pkg].items():
            require(files[name][1] == pin, name)
            if not args.archives:
                continue
            path = args.archives/name
            require(digest(path) == pin, name)
            with tarfile.open(path) as src:
                if '.debian.tar.' in name:
                    target = ASSETS / 'notices' / ('Siril-Debian-copyright' if pkg == 'siril'
                                                  else 'KStars-Debian-copyright')
                    require(src.extractfile('debian/copyright').read() == target.read_bytes(), name)
                elif pkg == 'kstars':
                    item, = [n for n in src.getnames() if n.endswith('/kstars/data/cbounds.dat')]
                    require(src.extractfile(item).read() ==
                            (ROOT / 'fixtures/constellations/cbounds.dat').read_bytes(), item)
                else:
                    # Historical comparison only. These bytes may never be used for a build.
                    for key, h in LEGACY.items():
                        require(sha256(src.extractfile(PREFIX + key).read()).hexdigest() == h, key)
        pending.remove(pkg)
    require(not pending, 'Missing catalogue evidence')
    verify(ROOT/SOURCE, ROOT/DATA)
    print('Verified signed source pins and local catalogues' +
          (' including both original archives and copyright records' if args.archives else ''))


if __name__ == '__main__':
    main()
