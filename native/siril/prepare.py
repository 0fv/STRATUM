"""Prepare an ARM64 build tree in an empty working directory using pinned dependencies."""
from io import BytesIO
from pathlib import Path
import hashlib, json, os, shutil, subprocess, tarfile, zipfile

here = Path(__file__).resolve().parent
manifest = here / "dependencies.json"
records = json.loads(manifest.read_text())
src = Path(os.environ["SIRIL_SOURCE"])
assets = Path(os.environ["STRATUM"]) / "app/src/main/assets/siril"
assets.mkdir(parents=True,exist_ok=True)
for name in ["deb","needed","runtime","sysroot"]:
    Path(name).mkdir(exist_ok=True)
if manifest != Path("dependencies.json").resolve():
    shutil.copyfile(manifest,"dependencies.json")

def get(meta, target):
    url = meta["Filename"]
    candidates = [url] if url.startswith("https://") else [
        "https://deb.debian.org/debian/"+url,
        "https://snapshot.debian.org/archive/debian/20261217T060000Z/"+url]
    def good():
        return target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest()==meta["SHA256"]
    for candidate in candidates:
        if good():break
        subprocess.run(["curl","--retry","2","-fsSL",candidate,"-o",target])
    if not good(): raise ValueError(str(target))
    return subprocess.check_output(["/usr/bin/tar","-xOf",target,"data.tar.xz"])

def extract(data, destination):
    subprocess.run(["/usr/bin/tar","-xJf","-","-C",destination],input=data,check=True)

with zipfile.ZipFile("notices.zip","w",compression=zipfile.ZIP_DEFLATED) as notices:
    notices.write(manifest,manifest.name)
    for f in [src/"LICENSE.md",src/"AUTHORS",*(src/"3rdparty_licenses").glob("*.txt")]:
        notices.write(f,"siril/"+f.name)
    for pkg,meta in (records["packages"]|records["licenses"]).items():
        data=get(meta,Path("deb")/Path(meta["Filename"]).name)
        if pkg in records["headers"]:extract(data,"sysroot")
        with tarfile.open(fileobj=BytesIO(data),mode="r:xz") as ar:
            for name,(member,owner) in records["libs"].items():
                if owner==pkg:
                    (Path("needed")/name).write_bytes(ar.extractfile("./"+member).read())
            copyrights=[x for x in ar if (x.name.endswith("/copyright") or "/common-licenses/" in x.name) and x.isfile()]
            if not copyrights:print("shared notices",pkg,flush=True)
            for x in copyrights:
                notices.writestr(pkg+"/"+x.name.removeprefix("./"),ar.extractfile(x).read())
    # Supply locally built GNU ELF files. Never silently fall back to binary packages.
    glibc = Path(os.environ["STRATUM_GLIBC"])
    for name, (_, owner) in records["libs"].items():
        if owner == "libc6":
            shutil.copyfile(glibc/name, Path("runtime")/name)
    for name in ("SHA256SUMS", "toolchain.tsv", "build.sh", "Dockerfile"):
        notices.write(here.parent/"glibc"/name, "stratum-glibc/"+name)
shutil.copyfile("notices.zip",assets/"notices.zip")
print("ready",len(records["packages"]))
