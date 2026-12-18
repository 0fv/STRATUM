"""Rebuild the seven pinned layers and SGP4 from the local catalogues/ supplement."""
from hashlib import sha256
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from check_release import ASSETS, ROOT, require


def verify(base, manifest):
    expected = {}
    for row in (ROOT / 'tools' / manifest).read_text().splitlines():
        h, name = row.split('  ', 1)
        require(sha256((base / name).read_bytes()).hexdigest() == h, 'Catalogue mismatch: ' + name)
        expected[name] = h
    return expected


def rebuild(base):
    inputs = verify(base, 'catalogue-inputs.sha256')
    require(set(inputs) == {p.relative_to(base).as_posix() for p in base.rglob('*') if p.is_file()},
            'Unexpected catalogue inputs')
    with TemporaryDirectory() as folder:
        work = Path(folder)
        assets = work / ASSETS.relative_to(ROOT)
        assets.mkdir(parents=True)
        (work / 'native').mkdir()
        for script, arg in [('guide_catalog.py', base / 'athyg/data'), ('orbits.py', base),
                            ('catalog.py', base / 'kstars/data'), ('sky_layers.py', base / 'athyg/data')]:
            subprocess.run([sys.executable, ROOT / script, arg], cwd=work, check=True)
        for name in verify(assets, 'catalogue-outputs.sha256'):
            require((assets / name).read_bytes() == (ASSETS / name).read_bytes(), name)
        require((work / 'native/satellite.cpp').read_bytes() == (ROOT / 'native/satellite.cpp').read_bytes(),
                'Satellite source differs')
    print('Verified catalogue inputs, seven regenerated assets and satellite.cpp')


if __name__ == '__main__':
    rebuild(Path(sys.argv[1]).resolve())
