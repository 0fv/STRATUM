#!/bin/sh
# Run from a checkout with JDK 17, Android SDK 35 and CMake.
set -eu
cd "$(dirname "$0")/.."
jobs=${JOBS:-2}

# Run only local tests, even when the developer has a live INDI setup.
unset STRATUM_LIVE STRATUM_EKOS STRATUM_INDEX
cmake -S native -B native/host -DCMAKE_BUILD_TYPE=Release -DCMAKE_POLICY_VERSION_MINIMUM=3.5
cmake --build native/host --target stratum --parallel "$jobs"

# Supply the Rice compression test with a matched pair of synthetic FITS files.
if [ ! -s native/host/control.fits ] || [ ! -s native/host/compressed.fits.fz ]; then
    cc native/test-fz.c -I native/host/cfitsio-cfitsio-4.5.0 -I native/host/libfits \
        native/host/libfits/libcfitsio.a -lz -lm -pthread -o native/host/ricecheck
    tmp=$(mktemp -d native/host/rice.XXXXXXXX)
    native/host/ricecheck "$tmp/control.fits" "$tmp/compressed.fits.fz"
    mv "$tmp/control.fits" "$tmp/compressed.fits.fz" native/host/
    rmdir "$tmp"
fi

"${GRADLE:-./gradlew}" --no-daemon --max-workers="$jobs" "$@" :app:assembleDebug :app:testDebugUnitTest
test -s app/build/outputs/apk/debug/app-debug.apk
python3 - <<'PY'
from pathlib import Path
import xml.etree.ElementTree as ET

suites = [ET.parse(p).getroot() for p in Path("app/build/test-results/testDebugUnitTest").glob("TEST-*.xml")]
total = sum(int(s.get("tests")) for s in suites)
skipped = sum(int(s.get("skipped", 0)) for s in suites)
print(f"Host tests: {total - skipped} executed, {skipped} skipped")
if total == skipped:
    raise SystemExit("No host tests ran")
PY
