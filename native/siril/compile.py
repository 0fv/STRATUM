from pathlib import Path
import re,os,sys,subprocess,concurrent.futures,hashlib,json
upstream=Path(os.environ['SIRIL_SOURCE']).resolve()
src=Path('upstream')
if not src.exists():src.symlink_to(upstream,target_is_directory=True)
assert src.resolve()==upstream
ndk=Path(os.getenv("ANDROID_NDK_HOME","../android-ndk-r27c")).resolve()
bin=next((ndk/"toolchains/llvm/prebuilt").glob('*/bin'))
out=Path('obj');out.mkdir(exist_ok=True)
sysroot=Path('sysroot').resolve()
arch='aarch64-linux-gnu'
lib=sysroot/'usr/lib'/arch
gcc=sysroot/'usr/lib/gcc'/arch/'15'
inc=sysroot/'usr/include'
projects=src/'subprojects'
config='''#pragma once
#define SIRIL_BUILD_PLATFORM_FAMILY "linux"
#define SIRIL_BUILD_PLATFORM_ENV ""
#define CPU_ARCH "aarch64"
#define SIRIL_MAJOR_VERSION 1
#define SIRIL_MINOR_VERSION 4
#define SIRIL_MICRO_VERSION 5
#define VERSION "1.4.5"
#define PACKAGE "siril"
#define PACKAGE_NAME "siril"
#define PACKAGE_TARNAME "siril"
#define PACKAGE_VERSION VERSION
#define PACKAGE_STRING "siril 1.4.5"
#define PACKAGE_URL "https://siril.org/"
#define PACKAGE_BUGREPORT "https://gitlab.com/free-astro/siril/issues"
#define PACKAGE_SOURCE_DIR "src"
#define PACKAGE_DATA_DIR "share/siril"
#define LOCALEDIR "share/locale"
#define ENABLE_RELOCATABLE_RESOURCES 1
#define HAVE_GSL_1 0
#define HAVE_GSL_2 1
'''
config+=''.join('#define HAVE_'+s+' 1\n' for s in 'SYS_STATVFS_H SYS_VFS_H SYS_PARAM_H CV44 LIBRAW LIBTIFF LIBJPEG LIBPNG LIBHEIF LIBJXL LIBJXL_THREADS EXIV2 CXX11 LIBXISF LIBCURL LIBGIT2'.split())
(out/'config.h').write_text(config)
(out/'git-version.h').write_text('#define SIRIL_GIT_VERSION_ABBREV "stratum"\n#define SIRIL_GIT_LAST_COMMIT_YEAR "2026"\n')
(out/'config-htmesh.h').write_text('#define HAVE_DRAND48 1\n')
(out/'compat.h').write_text((projects/'kplot/compat.h.in').read_text().replace('#mesondefine HAVE_', '#define HAVE_REALLOCARRAY 1'))
for kind in ['source','header']:
    f=out/('siril_resource.'+('c' if kind=='source' else 'h'))
    if not f.exists():subprocess.run(['glib-compile-resources','--sourcedir='+str(src),'--sourcedir='+str(src/'src'),'--generate-'+kind,'--target='+str(f),'--c-name','siril_resource',str(src/'src/siril_resource.xml')],check=True)
flags=['--target=aarch64-linux-gnu','--sysroot='+str(sysroot),'-w','-fcommon','-fPIE','-fno-math-errno','-fvisibility=hidden','-ffunction-sections','-fdata-sections','-D_GNU_SOURCE','-D_FILE_OFFSET_BITS=64','-DHAVE_CONFIG_H','-DLIBRTPROCESS_STATIC','-O2','-fno-strict-aliasing']
includes=[out,src/'src',src,projects,projects/'kplot',projects/'htmesh',projects/'healpix_cxx',projects/'librtprocess/src/include',lib/'glib-2.0/include']+[inc/x for x in 'glib-2.0 gio-unix-2.0 gtk-3.0 gdk-pixbuf-2.0 pango-1.0 cairo atk-1.0 gtksourceview-4 harfbuzz freetype2 libpng16 pixman-1 opencv4 wcslib libraw'.split()]
flags+=['-ffile-prefix-map='+str(sysroot)+'=sysroot']+['-I'+str(i) for i in includes]
files=[src/'src'/name for name in re.findall(r"'([^']+\.(?:c|cpp|cc))'",(src/'src/meson.build').read_text().split('# Define the resource')[0])]
# Android supplies local catalogues and has no system Python virtualenv.
launcher=(src/'src/main-cli.c').read_text()
assert launcher.count('initialize_python_venv_in_thread();')==1
launcher=launcher.replace('initialize_python_venv_in_thread();', """
    set_online_status(FALSE);
    const gchar *assets = g_getenv("STRATUM_CATALOGUES");
    if (assets) {
        const gchar *local[6] = {"namedstars.dat","unnamedstars.dat","deepstars.dat","nomad.dat","gaia-astro.dat","."};
        for (int i=0;i<6;i++) {
            gchar *path=g_build_filename(assets,local[i],NULL);
            if (i==5 || g_file_test(path,G_FILE_TEST_IS_REGULAR)) com.pref.catalogue_paths[i]=path;
            else if (i==3 || i==4) {
                g_free(path);
                path=g_build_filename(assets,i==3 ? "USNO-NOMAD-1e8.dat" : "gaia_astrometric.dat",NULL);
                if (g_file_test(path,G_FILE_TEST_IS_REGULAR)) com.pref.catalogue_paths[i]=path;
                else g_free(path);
            } else g_free(path);
        }
    }
""")
signature="int main(int argc, char *argv[]) {"
assert launcher.count(signature)==1
launcher=launcher.replace(signature,Path(__file__).with_name("offline.h").read_text()+"\n"+signature+"""
    if (restrict_siril()) {
        perror("Siril offline filter");
        return 126;
    }
""")
(out/'main-cli.c').write_text(launcher)
files+=[out/'main-cli.c',out/'siril_resource.c']
files+=[p for p in sorted((projects/'kplot').glob('*.c')) if 'reallocarray' not in p.name]
files+=[projects/'htmesh'/f for f in re.findall(r'^\s*(\w+\.cpp)',(projects/'htmesh/CMakeLists.txt').read_text(),re.M)]+[projects/'htmesh/cc_aux.c']
files+=sorted((projects/'healpix_cxx').glob('*.cc'))
files+=sorted((projects/'librtprocess/src').glob('*/*.cc'))
def compile_unit(p):
    cxx=p.suffix!='.c'
    name='_'.join(p.relative_to(src).parts) if src in p.parents else p.name
    obj=out/(name+'.o')
    cmd=[str(bin/('clang++' if cxx else 'clang'))]+flags
    if cxx:cmd+=['-std=gnu++17','-nostdinc++','-isystem'+str(inc/'c++/15'),'-isystem'+str(inc/arch/'c++/15')]
    else:cmd+=['-std=gnu11']
    cmd+=[str(p),'-c','-o',str(obj)]
    stamp=out/(name+'.stamp')
    key=hashlib.sha256((config+' '.join(cmd)).encode()+p.read_bytes()).hexdigest()
    if obj.exists() and stamp.exists() and stamp.read_text()==key:return obj
    result=subprocess.run(cmd,stdout=subprocess.PIPE,stderr=subprocess.STDOUT)
    log=out/(name+'.log')
    log.write_bytes(result.stdout)
    if result.returncode:
        print(name, next((s[-210:] for s in result.stdout.decode(errors='replace').splitlines() if 'error:' in s),'failed'),flush=True)
        return None
    stamp.write_text(key)
    return obj
if __name__=='__main__':
    print(len(files),'source files',flush=True)
    with concurrent.futures.ThreadPoolExecutor(5) as pool:
        objects=list(pool.map(compile_unit,files))
    if None in objects:sys.exit(1)
    # Link only pinned inputs, even if the build tree contains old libraries.
    shared=[Path('needed') / n for n in sorted(json.loads(Path('dependencies.json').read_text())['libs'])]
    link=[bin/'ld.lld','-pie','--gc-sections','-z','relro','-z','now','-z','max-page-size=65536','--dynamic-linker','/lib/ld-linux-aarch64.so.1','-o','stratum-siril',lib/'Scrt1.o',lib/'crti.o',gcc/'crtbeginS.o']+objects+['--as-needed','--start-group']+shared+[gcc/'libgcc.a',lib/'libc_nonshared.a','--end-group',gcc/'crtendS.o',lib/'crtn.o']
    subprocess.run(link,check=True)
