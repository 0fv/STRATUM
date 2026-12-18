"""Export one parentless, local-only review bundle. Never fetch or push."""
import argparse
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile

from check_release import ROOT, check_inventory, check_paths
from siril_tables import SOURCE, DATA, check, verify

BRANCH = 'codex/source-review'


def git(folder, *args):
    # A detached maintenance process can recreate .git files during cleanup.
    return subprocess.check_output(['git', '-C', folder, '-c', 'maintenance.auto=false',
                                    '-c', 'gc.auto=0', *args], text=True).strip()


def inspect_tree(tree):
    verify(tree / SOURCE, tree / DATA)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('bundle', type=Path)
    args = parser.parse_args()
    target = args.bundle.resolve()
    check(not target.exists(), 'Choose an unused output filename')
    check(not git(ROOT, 'status', '--porcelain'), 'Commit the audited snapshot before exporting')
    check_inventory()
    with TemporaryDirectory() as tmp:
        base = Path(tmp)
        archive, tree = base/'snapshot.zip', base/'clean'
        git(ROOT, 'archive', '--format=zip', '-o', str(archive), 'HEAD')
        check_paths(archive)
        with ZipFile(archive) as src:
            src.extractall(tree)
            for member in src.infolist():
                if not member.is_dir() and member.external_attr >> 16 & 0o111:
                    (tree/member.filename).chmod(0o755)
        inspect_tree(tree)
        git(tree, 'init', '--template=', '-q', '-b', BRANCH)
        git(tree, 'add', '-f', '--', '.')
        git(tree, '-c', 'user.name=STRATUM', '-c', 'user.email=source@stratum.invalid',
            'commit', '--no-gpg-sign', '-q', '-m',
            'Isolated STRATUM source review with independently generated annotation tables')
        check(git(tree, 'rev-list', '--count', '--all') == '1', 'Unexpected history')
        check(not git(tree, 'remote'), 'Unexpected remote')
        subprocess.run(['python3', 'tools/check_docs.py'], cwd=tree, check=True)
        git(tree, 'bundle', 'create', str(target), 'HEAD', 'refs/heads/' + BRANCH)
        print('Standalone review root:', git(tree, 'rev-parse', 'HEAD'))


if __name__ == '__main__':
    main()
