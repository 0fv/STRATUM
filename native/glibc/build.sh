#!/bin/bash
# Run as an unprivileged user in an empty, disposable ARM64 Linux container.
set -eo pipefail
export LC_ALL=C TZ=UTC SOURCE_DATE_EPOCH=1786733388
test "$(uname -m)" = aarch64
mkdir /tmp/stratum
cd /tmp/stratum
recipe=glibc-packages-75fa9e0c051e82221e0b957ac1967a215f6b5080
echo "dd11d739bdaceac1e8de67d9a758754912075f36f71404c0e7ef8256172da8d0  /sources/$recipe.tar.gz" | sha256sum -c -
tar -xzf "/sources/$recipe.tar.gz" "$recipe/gpkg/glibc"
TERMUX_PKG_BUILDER_DIR="$PWD/$recipe/gpkg/glibc"
source "$TERMUX_PKG_BUILDER_DIR/build.sh"
test "$TERMUX_PKG_SHA256" = 37f600f2bef3c5e8300147059568b2a2e40a7ad6ccc65ce942556d49429cc667
echo "$TERMUX_PKG_SHA256  /sources/glibc-2.44.tar.xz" | sha256sum -c -
tar -xJf /sources/glibc-2.44.tar.xz
TERMUX_PKG_SRCDIR="$PWD/glibc-2.44"
TERMUX_APP_PACKAGE=com.termux
TERMUX_BASE_DIR=/data/data/com.termux/files
TERMUX_PREFIX_CLASSICAL="$TERMUX_BASE_DIR/usr"
TERMUX_PREFIX="$TERMUX_PREFIX_CLASSICAL/glibc"
TERMUX__PREFIX__LIB_DIR="$TERMUX_PREFIX/lib"
TERMUX__PREFIX__INCLUDE_DIR="$TERMUX_PREFIX/include"
TERMUX_ARCH=aarch64
TERMUX_REAL_ARCH=aarch64
TERMUX_HOST_PLATFORM=aarch64-linux-gnu
TERMUX_PACKAGE_LIBRARY=glibc
TERMUX_PKG_FULLVERSION_FOR_PACMAN=2.44
export CFLAGS="-O2 -g0" LDFLAGS="-Wl,-z,max-page-size=65536"
cd "$TERMUX_PKG_SRCDIR"
for f in "$TERMUX_PKG_BUILDER_DIR"/*.patch; do
    sed -e "s|@TERMUX_PREFIX@|$TERMUX_PREFIX|g" \
        -e "s|@TERMUX_PREFIX_CLASSICAL@|$TERMUX_PREFIX_CLASSICAL|g" "$f" | patch --batch -p1
done
termux_step_pre_configure
mkdir ../obj
cd ../obj
termux_step_configure
make -j"$JOBS" -O
for pair in libc.so:libc.so.6 elf/ld.so:ld-linux-aarch64.so.1 math/libm.so:libm.so.6 \
    mathvec/libmvec.so:libmvec.so.1 resolv/libresolv.so:libresolv.so.2; do
    file=$(echo "$pair" | cut -d: -f1)
    name=$(echo "$pair" | cut -d: -f2)
    strip --strip-unneeded -o "/out/$name" "$file"
    readelf -d "/out/$name" | grep SONAME | grep -F "[$name]"
done
dpkg-query -W > /out/toolchain.tsv
cd /out
sha256sum *.so* toolchain.tsv > SHA256SUMS
cat SHA256SUMS
