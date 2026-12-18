#!/bin/sh
# Sign an already aligned, unsigned APK. Never pass passwords on the command line.
set -eu
umask 077
if [ "$#" -ne 2 ]; then
    echo 'Usage: tools/sign_release.sh unsigned.apk new-output.apk' >&2
    exit 2
fi
input=$1
output=$2
root=$(cd "$(dirname "$0")/.." && pwd)
ks=${STRATUM_KEYSTORE:-"$HOME/.android/stratum-release/stratum.p12"}
pass=${STRATUM_PASSWORD_FILE:-"$HOME/.config/stratum/release.password"}
alias_name=${STRATUM_KEY_ALIAS:-stratum}
tools="${ANDROID_HOME:?Set ANDROID_HOME}/build-tools/35.0.0"
test -f "$input" && test -s "$input" || exit 1
if [ -e "$output" ] || [ -L "$output" ]; then
    echo 'Output already exists' >&2
    exit 1
fi
python3 - "$ks" "$pass" "$root" <<'PY'
from pathlib import Path
import sys
for arg in sys.argv[1:3]:
    p=Path(arg).resolve(strict=True)
    if not p.is_file() or p.stat().st_mode & 0o077 or Path(sys.argv[3]).resolve() in p.parents:
        raise SystemExit('Store signing files outside the checkout with mode 0600')
PY
tmp=$(mktemp -d "$(dirname "$output")/.sign.XXXXXXXX")
trap 'rm -f "$tmp/cert.der" "$tmp/app.apk" "$tmp/info"; rmdir "$tmp"' EXIT
keytool -exportcert -keystore "$ks" -storepass:file "$pass" -alias "$alias_name" -file "$tmp/cert.der"
fingerprint=$(shasum -a 256 "$tmp/cert.der" | cut -d' ' -f1)
if [ "$fingerprint" != "$(cat "$root/tools/release-cert.sha256")" ]; then
    echo 'Unrecognized release certificate' >&2
    exit 1
fi
"$tools/aapt" dump badging "$input" > "$tmp/info"
grep -q "^package: name='sky.stratum' " "$tmp/info"
if grep -q '^application-debuggable' "$tmp/info" || "$tools/apksigner" verify "$input" >/dev/null 2>&1; then
    echo 'Expected unsigned, non-debuggable Release APK' >&2
    exit 1
fi
"$tools/zipalign" -c 4 "$input"
"$tools/apksigner" sign --ks "$ks" --ks-key-alias "$alias_name" \
    --ks-pass "file:$pass" --v4-signing-enabled false \
    --out "$tmp/app.apk" "$input"
"$tools/apksigner" verify --verbose --print-certs "$tmp/app.apk" > "$tmp/info"
grep -Fx "Signer #1 certificate SHA-256 digest: $fingerprint" "$tmp/info"
ln "$tmp/app.apk" "$output"
