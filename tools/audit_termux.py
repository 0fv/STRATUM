"""Compare archived glibc recipes, exercise patches, optionally verify an independent local build."""
import argparse
import json
from pathlib import Path
import subprocess
import tarfile
import tempfile

from check_release import ASSETS, ROOT, require
from runtime_sources import digest

EVIDENCE = {
    'termux-pacman.tgz': 'bd0b6885222ad27702acbb9109dc0f0e944d8f9f1a847e58166051a598f9c72d',
    'termux.tgz': '8d6463bfd7de2ab370135a696d389d41c0f70fb0ebb320f01a29be12c161b3ce',
    'builder.tgz': 'e0f173a1bcbf6e73e9fbc543a1cb8297056bea518018350d5cbca06b17a926ce',
    'run.json': '8cbe820596a44dd0a78afd4a7f16d054af98dad9d1ed89bf9f984eac9b815791',
}
MIRROR = '954c6b200aa001088fcc420550b9304dd81229b8'


def recipe(path):
    with tarfile.open(path) as src:
        return {m.name.split('/gpkg/glibc/')[1]: src.extractfile(m).read()
                for m in src if m.isfile() and '/gpkg/glibc/' in m.name}


def apply_patches(source, files):
    # Only unpack regular source files in a private directory. Do not run build scripts.
    prefix = b'/data/data/com.termux/files/usr'
    patches = sorted(n for n in files if n.endswith(('.patch', '.patch64')))
    with tempfile.TemporaryDirectory() as tmp, tarfile.open(source) as archive:
        for member in archive:
            if member.isfile() and member.name.startswith('glibc-2.44/') and '..' not in Path(member.name).parts:
                target = Path(tmp) / member.name
                target.parent.mkdir(parents=True, exist_ok=True)
                target.write_bytes(archive.extractfile(member).read())
        for name in patches:
            patch = files[name].replace(b'@TERMUX_PREFIX_CLASSICAL@', prefix)
            patch = patch.replace(b'@TERMUX_PREFIX@', prefix + b'/glibc')
            subprocess.run(['patch', '-f', '-s', '-p1'], input=patch, check=True,
                           cwd=Path(tmp) / 'glibc-2.44')
    print('Applied glibc patches to a disposable tree:', len(patches))


def check(runtime, build=None, patch=False):
    evidence = runtime / 'evidence'
    for name, expected in EVIDENCE.items():
        require(digest(evidence / name) == expected, name)
    run = json.loads((evidence / 'run.json').read_text())
    require(run['head_sha'] == MIRROR and any(
        j['name'] == 'build (aarch64)' and j['head_sha'] == MIRROR and j['conclusion'] == 'success'
        for j in run['jobs']), 'ARM64 job mismatch')
    notices = ASSETS / 'notices'
    snapshot, libc = json.loads((notices / 'runtime-sources.json').read_text())['termux']
    for item in (snapshot, libc):
        require(digest(runtime / item['path']) == item['sha256'], item['path'])
    files = recipe(runtime / snapshot['path'])
    require(len(files) == 54 and files == recipe(evidence / 'termux-pacman.tgz') ==
            recipe(evidence / 'termux.tgz'), 'Different glibc recipes')
    with tarfile.open(evidence / 'termux.tgz') as src:
        require(src.extractfile(f'glibc-packages-{MIRROR}/LICENSE.md').read() ==
                (notices / 'Termux-glibc-packages-MIT.txt').read_bytes(), 'Recipe licence changed')
    print('Identical glibc recipe files across three snapshots:', len(files))
    if patch:
        apply_patches(runtime / libc['path'], files)
    if build:
        for line in (ROOT / 'native/glibc/SHA256SUMS').read_text().splitlines():
            checksum, name = line.split()
            require(digest(build / name) == checksum, name)
        print('Verified five locally built libraries and toolchain versions')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('runtime', type=Path)
    parser.add_argument('--build', type=Path)
    parser.add_argument('--patch', action='store_true')
    args = parser.parse_args()
    check(args.runtime, args.build, args.patch)
