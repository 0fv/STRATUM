"""Repack the unmodified 0.97 build inputs without the website, demo or catalogues."""
import gzip
import hashlib
from pathlib import Path
import sys
import tarfile

PREFIX = "astrometry.net-0.97/"
SOURCES = {"include", "solver", "util", "libkd", "qfits-an", "gsl-an"}
DOCS = {"LICENSE", "COPYING", "AUTHORS", "README", "README.md", "README.Astrometry.net"}


def allowed(name):
    if not name.startswith(PREFIX) or any(part in {"", ".", ".."} for part in name.split("/")):
        return False
    relative = Path(name[len(PREFIX):])
    if len(relative.parts) == 1:
        return relative.name in DOCS
    return relative.parts[0] in SOURCES and (
        relative.suffix in {".c", ".h", ".inc", ".ph"} or relative.name in DOCS)


def pack(source, target):
    digest = hashlib.sha256(source.read_bytes()).hexdigest()
    if digest != "75a36bb0d0be827c86bedac6bcbf78f110dc19229bab1604eea403d3a0368896":
        raise ValueError("Expected the original Astrometry.net 0.97 tarball")
    with tarfile.open(source) as src, target.open("xb") as raw, \
            gzip.GzipFile(filename="", fileobj=raw, mode="wb", mtime=0) as gz, \
            tarfile.open(fileobj=gz, mode="w", format=tarfile.USTAR_FORMAT) as dst:
        for item in sorted(src.getmembers(), key=lambda f: f.name):
            if item.isfile() and allowed(item.name):
                entry = tarfile.TarInfo(item.name)
                entry.size = item.size
                dst.addfile(entry, src.extractfile(item))


if __name__ == "__main__":
    pack(Path(sys.argv[1]), Path(sys.argv[2]))
