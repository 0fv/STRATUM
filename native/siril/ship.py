import json,os,sys,subprocess,shutil,re,hashlib,zipfile,ast
from pathlib import Path
root=Path(os.environ['STRATUM']).resolve()
src=Path(os.environ['SIRIL_SOURCE']).resolve()
tools=root/'native/siril'
sys.path.insert(0, str(root/'tools'))
from annotation_data import generate
annotations=generate()
if {p.name:p.read_bytes() for p in (src/'data').glob('*.csv')} != annotations:
    raise ValueError('Use the STRATUM source with independent annotation tables')
lib=root/'app/src/main/jniLibs/arm64-v8a'
assets=root/'app/src/main/assets/siril'
assets.mkdir(parents=True,exist_ok=True)
elf=next((Path(os.getenv('ANDROID_NDK_HOME','../android-ndk-r27c'))/'toolchains/llvm/prebuilt').glob('*/bin/llvm-readelf'))
records=json.loads(Path('dependencies.json').read_text())
# Keep the pinned APK filenames stable when a dependency disappears.
ledger=json.loads((assets.parent/'notices/runtime-sources.json').read_text())
pinned={v['soname']:k for k,v in ledger['libraries'].items()}
if len(pinned)!=len(ledger['libraries']) or set(pinned)!=set(records['libs']):
    raise ValueError('Update the runtime source inventory for the selected libraries')
for soname,filename in pinned.items():
    if (not re.fullmatch(r'libsky(?:[0-9]{3}|ld)\.so',filename)
            or (soname=='ld-linux-aarch64.so.1') != (filename=='libskyld.so')):
        raise ValueError(filename)
names={}
def resolve(f):
    for dep in re.findall(r'NEEDED.*?\[(.*?)\]',subprocess.check_output([elf,'-d',str(f)]).decode()):
        if dep in names:continue
        if re.match(r'lib(?:ffms2|avcodec|avformat|avutil|avfilter|avdevice|swscale|swresample|postproc|x264|x265)\.so',dep):
            raise ValueError('Unexpected video dependency: '+dep)
        if dep not in records['libs']:
            raise ValueError('Missing dependency: '+dep)
        names[dep]=pinned[dep]
        resolve(Path('runtime' if records['libs'][dep][1]=='libc6' else 'needed')/dep)
resolve(Path('stratum-siril'))
if names!=pinned or 'ld-linux-aarch64.so.1' not in names:
    raise ValueError('The engine and the pinned dependency tree differ')
stale={p.name for p in lib.glob('libsky*.so')}-set(names.values())-{'libskyengine.so'}
if stale:
    raise ValueError('Stale output libraries: '+str(sorted(stale)))
for dep,filename in names.items():
    real=Path('runtime' if records['libs'][dep][1]=='libc6' else 'needed')/dep
    shutil.copyfile(real,lib/filename)
shutil.copyfile('stratum-siril',lib/'libskyengine.so')
(assets/'sonames').write_text(''.join(f'{v} {k}\n' for k,v in names.items()))
text=(src/'src/core/command_list.h').read_text()
text=re.sub(r'(?m)^\s*//.*$','',text)
text=re.sub(r'/\*.*?\*/','',text,flags=re.S)
commands=[]
for part in re.split(r'(?m)^\s*\{"',text)[1:]:
    definition=part.split('},',1)[0]
    if not re.search(r'\bTRUE\s*,\s*REQ_CMD',definition):continue
    name=definition.split('"')[0]
    args=definition.split(',',2)[2].split(', process_',1)[0]
    usage=''.join(ast.literal_eval(s) for s in re.findall(r'"(?:[^"\\]|\\.)*"',args))
    commands.append(name+'\t'+usage.replace('\n','  /  '))
(assets/'commands.tsv').write_text('\n'.join(commands)+'\n')
with zipfile.ZipFile(assets/'data.zip','w',compression=zipfile.ZIP_DEFLATED) as z:
    for name,raw in sorted(annotations.items()):
        z.writestr(zipfile.ZipInfo('usr/share/siril/catalogue/'+name,(2026,12,18,0,0,0)),raw,compress_type=zipfile.ZIP_DEFLATED)
    with zipfile.ZipFile(root/'tools/spcc/siril-spcc-304efb29.zip') as sp:
        for f in sp.namelist():
            if f.endswith('.json') and sp.read(f).lstrip().startswith(b'['):
                z.writestr('data/siril-spcc-database/'+f.split('/',1)[1],sp.read(f))
print('bundled',len(names),'libraries,',len(commands),'script entries')
print('SHA256 source-built engine',hashlib.sha256(Path('stratum-siril').read_bytes()).hexdigest())

