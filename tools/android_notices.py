"""Collect pinned Android runtime POM licences and embedded notices from Gradle's report."""
from hashlib import sha256
from io import BytesIO
from pathlib import Path
import sys
from xml.etree import ElementTree
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

out = Path('app/src/main/assets/notices')
files, rows = {}, {}


def collect(archive, prefix):
    for name in archive.namelist():
        if name.endswith('.jar'):
            with ZipFile(BytesIO(archive.read(name))) as nested:
                collect(nested, prefix + name + '/')
        elif name.startswith('META-INF/') and not name.endswith('/') and any(
                word in Path(name).name.upper() for word in ('LICENSE', 'NOTICE', 'COPYRIGHT')):
            files[prefix + name] = archive.read(name)


def licenses(folder, prefix):
    pom, = folder.glob('*/*.pom')
    files[prefix + pom.name] = pom.read_bytes()
    root = ElementTree.parse(pom)
    names = [e.text for e in root.findall('./{*}licenses/{*}license/{*}name')]
    if not names:
        parent = root.find('./{*}parent')
        if parent is None:
            raise ValueError(pom.name)
        group, module, version = (parent.findtext('{*}' + k) for k in ('groupId', 'artifactId', 'version'))
        return licenses(folder.parents[2] / group / module / version, prefix)
    return names


for line in sorted(set(Path(sys.argv[1]).read_text().splitlines())):
    if not line.startswith('artifact\t'):
        continue
    _, coordinate, path = line.split('\t')
    artifact = Path(path)
    prefix = coordinate.replace(':', '/') + '/'
    names = licenses(artifact.parents[1], prefix)
    if len(names) != 1 or 'Apache' not in names[0] or '2.0' not in names[0]:
        raise ValueError((coordinate, names))
    with ZipFile(artifact) as archive:
        collect(archive, prefix)
        for name in archive.namelist():
            if name.startswith('jni/arm64-v8a/') and name.endswith('.so'):
                files[prefix + 'arm64.sha256'] = (sha256(archive.read(name)).hexdigest() +
                                                  '  ' + Path(name).name + '\n').encode()
    if coordinate in rows:
        raise ValueError(coordinate)
    rows[coordinate] = '\t'.join((coordinate, artifact.name, sha256(artifact.read_bytes()).hexdigest(), names[0]))
if len(rows) != 59:
    raise ValueError('Unexpected dependency count, review changes before updating')
with ZipFile(out / 'android-notices.zip', 'w') as target:
    for name, data in sorted(files.items()):
        target.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)
(out / 'android-runtime.tsv').write_text('coordinate\tartifact\tsha256\tPOM license\n' +
                                         ''.join(rows[k] + '\n' for k in sorted(rows)))
print('Android artifacts:', len(rows), 'POMs and notice files:', len(files))
