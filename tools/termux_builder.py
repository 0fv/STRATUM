"""Keep only build-package.sh inputs and upstream licensing, with original modes and links."""
import argparse
import gzip
from pathlib import Path
import tarfile
from runtime_sources import digest

REVISION = '9a752d4332d827887b54d6ec7bc5c0e2987fde13'
URL = 'https://codeload.github.com/termux/termux-packages/tar.gz/' + REVISION
SOURCE_HASH = '6f69548722d35a7c81cb2bc9ed55ddf380ef5758917ef4822f93ede21eeb9c67'
KEEP = {'build-package.sh', 'clean.sh', 'packages', 'x11-packages', 'root-packages',
        'scripts', 'ndk-patches', 'LICENSE.md', 'README.md'}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('source', type=Path, help=URL)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    if digest(args.source) != SOURCE_HASH:
        raise SystemExit('Unexpected Termux build infrastructure archive')
    with tarfile.open(args.source) as src, args.output.open('xb') as stream:
        with gzip.GzipFile(filename='', fileobj=stream, mode='wb', mtime=0) as gz:
            with tarfile.open(fileobj=gz, mode='w|') as dest:
                for m in src:
                    if len(Path(m.name).parts) > 1 and Path(m.name).parts[1] in KEEP:
                        dest.addfile(m, src.extractfile(m) if m.isfile() else None)
    print(digest(args.output))


if __name__ == '__main__':
    main()
