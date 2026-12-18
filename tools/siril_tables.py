"""Check or replace only the eight Siril tables. No fetching of the legacy files."""
import argparse
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import tarfile
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

from annotation_data import ROOT, check, generate

SOURCE = Path('native/siril/siril-1.4.5.tar.gz')
DATA = Path('app/src/main/assets/siril/data.zip')
PREFIX = 'siril-1.4.5/data/'
CAT = 'usr/share/siril/catalogue/'
CREDITS = ('Siril-annotations.txt', 'CC-BY-SA-4.0.txt')
NOTICES = ROOT/'app/src/main/assets/notices'
LEGACY = {name: h for h, name in (line.split() for line in
          (ROOT / 'tools/siril-tables.sha256').read_text().splitlines())}


def verify(source, data, expected=None):
    tables = generate() if expected is None else expected
    check(tables.keys() == LEGACY.keys(), 'Unexpected Siril table set')
    with tarfile.open(source) as src, ZipFile(data) as apk:
        for names, prefix in ((src.getnames(), PREFIX), (apk.namelist(), CAT)):
            check(sorted(n for n in names if n.lower().endswith('.csv')) ==
                  sorted(prefix + n for n in tables), 'Unexpected or duplicate CSV')
        for name in CREDITS:
            check(src.getnames().count(PREFIX + name) == 1 and
                  src.extractfile(PREFIX + name).read() == (NOTICES / name).read_bytes(), name)
        for name, raw in tables.items():
            check(sha256(raw).hexdigest() not in LEGACY.values(), 'Retired CSV: ' + name)
            check(src.extractfile(PREFIX + name).read() == raw == apk.read(CAT + name), name)
    return tables


def replace():
    tables = generate()
    with TemporaryDirectory(dir=ROOT) as tmp:
        new_source = Path(tmp) / SOURCE.name
        new_data = Path(tmp) / DATA.name
        with tarfile.open(ROOT/SOURCE) as src, tarfile.open(new_source, 'x:gz') as out:
            for item in src:
                if item.name in {PREFIX + name for name in CREDITS}:
                    continue
                if item.name.startswith(PREFIX) and item.name.endswith('.csv'):
                    raw = tables[item.name[len(PREFIX):]]
                    old = src.extractfile(item).read()
                    check(old == raw or sha256(old).hexdigest() == LEGACY[Path(item.name).name],
                          'Review changed input: ' + item.name)
                    item.size, item.mode, item.mtime = len(raw), 0o644, 1797552000
                    item.pax_headers.pop('mtime', None)
                    out.addfile(item, BytesIO(raw))
                else:
                    out.addfile(item, src.extractfile(item) if item.isfile() else None)
            for name in CREDITS:
                raw = (NOTICES / name).read_bytes()
                item = tarfile.TarInfo(PREFIX + name)
                item.size, item.mtime = len(raw), 1797552000
                out.addfile(item, BytesIO(raw))
        with ZipFile(ROOT/DATA) as src, ZipFile(new_data, 'x') as out:
            for item in src.infolist():
                name = item.filename
                raw = src.read(item)
                if name.startswith(CAT):
                    key = name[len(CAT):]
                    check(raw == tables[key] or sha256(raw).hexdigest() == LEGACY[key], name)
                    out.writestr(ZipInfo(name, (2026, 12, 18, 0, 0, 0)), tables[key], compress_type=ZIP_DEFLATED)
                else:
                    out.writestr(item, raw)
        verify(new_source, new_data, tables)
        new_source.replace(ROOT/SOURCE)
        new_data.replace(ROOT/DATA)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--reference', type=Path, help='Optional directory of pinned HEASARC reference files')
    parser.add_argument('--write', action='store_true', help='Replace the packaged CSV files only')
    args = parser.parse_args()
    if args.write:
        replace()
    for name, raw in verify(ROOT/SOURCE, ROOT/DATA, generate(args.reference)).items():
        print(name, len(raw.splitlines()) - 1, sha256(raw).hexdigest())
