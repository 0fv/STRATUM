"""Preflight a local source supplement, assemble it on request, or verify a release directory."""
import argparse
import os
from contextlib import nullcontext
from hashlib import sha256
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZIP_DEFLATED, ZipFile

from check_release import (ROOT, ASSETS, RETIRED, SUPPLEMENT_FILES, supplement_notice, check_apk, check_elf, check_inventory,
                           check_paths, check_source, check_supplement, require)
from native_inventory import version

PREFIX = 'STRATUM-' + version()
SUPPLEMENT = PREFIX + '-third-party-local.zip'
SOURCE = PREFIX + '-source-local.zip'
APK = PREFIX + '-arm64-local.apk'
MANIFEST = ROOT / 'tools/materials.sha256'


def entries(file):
    result = {}
    for row in file.read_text().splitlines():
        digest, name = row.split('  ', 1)
        require(name and name not in result and not Path(name).is_absolute()
                and '..' not in Path(name).parts and '\\' not in name, name)
        result[name] = digest
    return result


def replacements():
    mapping = {name: ROOT / path for name, path in SUPPLEMENT_FILES.items()}
    for name in entries(ROOT / 'tools/notice-files.sha256'):
        mapping[supplement_notice(name)] = ASSETS / name
    return mapping


def transfer(src, dst=None):
    h = sha256()
    for chunk in iter(lambda: src.read(1024 * 1024), b''):
        h.update(chunk)
        if dst is not None:
            dst.write(chunk)
    return h.hexdigest()


def assemble(base, destination=None):
    """Only copy entries pinned by the new checkout. Never extract or execute the input."""
    records = entries(MANIFEST)
    local = replacements()
    require(local.keys() <= records.keys(), 'Missing replacement in materials.sha256')
    with ZipFile(base) as old, (ZipFile(destination, 'x', compression=ZIP_DEFLATED,
                                      compresslevel=1) if destination else nullcontext()) as out:
        require(len(old.namelist()) == len(set(old.namelist())), 'Duplicate ZIP entry')
        for name, digest in records.items():
            member = 'materials/' + name
            src = local[name].open('rb') if name in local else old.open(member)
            with src, (out.open(member, 'w') if out else nullcontext()) as dst:
                require(transfer(src, dst) == digest and digest not in RETIRED, 'Review input: ' + name)
        if out:
            out.writestr('materials/SHA256SUMS.txt', MANIFEST.read_bytes())
    print('Verified input files:', len(records), 'from checkout:', len(local))


def verify(directory):
    listing = entries(directory / 'SHA256SUMS.txt')
    for name in (APK, SOURCE, SUPPLEMENT, 'THIRD_PARTY.md'):
        require(name in listing, 'Missing release file: ' + name)
    for name, digest in listing.items():
        path = directory / name
        require(Path(name).name == name and path.is_file() and not path.is_symlink(), name)
        with path.open('rb') as src:
            require(transfer(src) == digest, 'Release checksum mismatch: ' + name)
    require((directory / 'THIRD_PARTY.md').read_bytes() == (ROOT / 'THIRD_PARTY.md').read_bytes(),
            'Release guide differs')
    check_paths(directory / SOURCE)
    check_source(directory / SOURCE)
    check_supplement(directory / SUPPLEMENT)
    check_paths(directory / APK)
    check_apk(directory / APK)
    print('Verified local release set:', PREFIX)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument('--base', type=Path, help='Check inputs without writing an archive')
    group.add_argument('--verify', type=Path, help='Directory of signed APK and matching release assets')
    parser.add_argument('--write-to', type=Path, help='With --base only, create a new supplement here')
    args = parser.parse_args()
    check_inventory()
    check_elf()
    if args.verify:
        require(not args.write_to, 'Use --write-to with --base only')
        verify(args.verify)
    elif args.write_to:
        args.write_to.mkdir(parents=True, exist_ok=True)
        destination = args.write_to / SUPPLEMENT
        require(not destination.exists(), 'Refusing to overwrite ' + str(destination))
        with TemporaryDirectory(dir=args.write_to) as tmp:
            archive = Path(tmp) / SUPPLEMENT
            assemble(args.base, archive)
            check_supplement(archive)
            os.link(archive, destination)
    else:
        assemble(args.base)
