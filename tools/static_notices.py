"""Derive additional component notices and catalogue provenance from shipped sources."""
import argparse
from hashlib import sha256
from pathlib import Path
import re
import tarfile
from siril_tables import verify, SOURCE, DATA, PREFIX, CAT
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / 'app/src/main/assets'
NOTICES = ASSETS / 'notices'
KSTARS = 'd7eeb80865481a82e0a88859323a5d5d2d324025'


def extract(archive, name):
    return archive.extractfile(name).read().decode('utf-8').replace('\r\n', '\n')


def header(text):
    # Keep complete consecutive leading block comments, including attribution
    # and licence terms that may occupy different comment blocks.
    match = re.match(r'(?://[^\n]*\n)*(?:\s*/\*.*?\*/)+', text, re.S)
    if not match or 'copyright' not in match[0].lower():
        raise ValueError(text[:60])
    return match[0].strip() + '\n'


def entries():
    files = {}
    catalogues = ['sha256\tsource\tinput\toutput']
    for name in ('cbounds.dat', 'modern.fab', 'modern.ini', 'chinese.fab', 'chinese.ini'):
        path = 'fixtures/constellations/' + name
        digest = sha256((ROOT / path).read_bytes()).hexdigest()
        if name == 'cbounds.dat':
            catalogues.append(f'{digest}\tKStars@{KSTARS}\tkstars/data/{name}\t{path}')
        else:
            culture, ext = name.split('.')
            original = 'info.ini' if ext == 'ini' else 'constellationship.fab'
            catalogues.append(f'{digest}\tStellarium@v24.4\tskycultures/{culture}/{original}\t{path}')
    with tarfile.open(ROOT / 'native/siril/siril-1.4.5.tar.gz') as src:
        base = 'siril-1.4.5/'
        for path in ('src/filters/da3d/LICENSE', 'src/filters/deconvolution/LICENSE',
                     'subprojects/htmesh/LICENSE', 'subprojects/librtprocess/LICENSE.txt',
                     'subprojects/healpix_cxx/COPYING'):
            files['Siril/' + path] = extract(src, base + path)
        for path in ('src/drizzle/cdrizzlebox.c', 'src/opencv/guidedfilter.cpp',
                     'src/pixelMath/tinyexpr.c', 'subprojects/librtprocess/src/demosaic/dcb.cc'):
            files['Siril/' + path] = header(extract(src, base + path))
        files['Siril/lcms2_plugin.h'] = extract(
            src, base + 'src/algos/lcms_acceleration/lcms2_plugin.h').split('#ifndef')[0]
        groups = {}
        credits = set()
        for name in sorted(src.getnames()):
            if '/kplot/' in name and name.endswith(('.c', '.h')) and not any(n in name for n in ('reallocarray', 'compat.')):
                text = header(extract(src, name))
                notice = text[text.index('/*', text.index('*/') + 2):] if text.startswith('/*\t$Id') else text
                groups.setdefault(notice, []).append(Path(name).name)
            if '/htmesh/' in name and name.endswith(('.cpp', '.h', '.c')):
                for line in extract(src, name).splitlines():
                    if 'SPDX-' in line or 'The Johns Hopkins University' in line:
                        credits.add(line.strip('/#* \t'))
        files['Siril/kplot'] = '\n'.join(', '.join(names) + '\n' + text for text, names in groups.items())
        files['Siril/HTMesh-credits'] = '\n'.join(sorted(credits)) + '\n'
    tables = verify(ROOT / SOURCE, ROOT / DATA)
    for name, raw in sorted(tables.items()):
        catalogues.append(f'{sha256(raw).hexdigest()}\tSTRATUM CC BY-SA 4.0\t{PREFIX}{name}\tsiril/data.zip!{CAT}{name}')
    for archive, prefix, paths in (
        ('libraw.tgz', 'LibRaw-0.22.3/', ['src/demosaic/dcb_demosaic.cpp', 'src/x3f/x3f_utils_patched.cpp']),
        ('astrometry.tgz', 'astrometry.net-0.97/', ['qfits-an/qfits_header.c', 'solver/pnpoly.c',
                                                   'util/qsort_reentrant.c', 'libkd/an-fls.h', 'util/cutest.c']),
    ):
        with tarfile.open(ROOT / 'native' / archive) as src:
            for path in paths:
                files[prefix + path] = header(extract(src, prefix + path).removeprefix('#ifdef USE_X3FTOOLS'))
    files['catalogues.tsv'] = '\n'.join(catalogues) + '\n'
    return {name: text.encode() for name, text in files.items()}


def check(write=False):
    expected = entries()
    path = NOTICES / 'static-notices.zip'
    if write:
        with ZipFile(path, 'w') as archive:
            for name, data in sorted(expected.items()):
                archive.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)
    with ZipFile(path) as archive:
        if sorted(archive.namelist()) != sorted(expected):
            raise ValueError('Static notice inventory changed')
        for name, data in expected.items():
            if not data.strip() or archive.read(name) != data:
                raise ValueError(name)
    print('Verified static notices and catalogue records:', len(expected))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--write', action='store_true')
    check(parser.parse_args().write)
