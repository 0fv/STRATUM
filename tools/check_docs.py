"""Check repository-relative Markdown links against version-controlled paths."""
import posixpath
import re
import subprocess
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit

ROOT = Path(__file__).resolve().parents[1]


def check():
    raw = subprocess.check_output(["git", "ls-files", "-z"], cwd=ROOT)
    files = set(raw.decode("utf-8").split("\0")) - {""}
    directories = {p.as_posix() for name in files for p in Path(name).parents}
    docs = {name: (ROOT / name).read_text(encoding="utf-8")
            for name in files if name.endswith(".md")}
    errors = []
    count = 0
    for name, text in sorted(docs.items()):
        fenced = False
        for number, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith(("```", "~~~")):
                fenced = not fenced
            if fenced:
                continue
            for href in re.findall(r"\]\(([^)\s]+)\)", line):
                url = urlsplit(href)
                if url.scheme or url.netloc:
                    continue
                count += 1
                target = posixpath.normpath(posixpath.join(
                    posixpath.dirname(name), unquote(url.path))) if url.path else name
                if target not in files and target not in directories:
                    errors.append(f"{name}:{number}: untracked or missing target {href}")
                elif url.fragment and target in docs:
                    headings = re.findall(r"^#{1,6} (.+)$", docs[target], re.M)
                    anchors = {re.sub(r"[^\w -]", "", h.lower()).replace(" ", "-")
                               for h in headings}
                    if unquote(url.fragment) not in anchors:
                        errors.append(f"{name}:{number}: missing heading {href}")
    print(f"Checked {count} local links in {len(docs)} Markdown files")
    for error in errors:
        print(error, file=sys.stderr)
    return int(bool(errors))


if __name__ == "__main__":
    sys.exit(check())
