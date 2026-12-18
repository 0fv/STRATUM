#!/bin/sh
set -eu
K=${INDI_BIN:-/Applications/kstars.app/Contents/MacOS}
export PATH="$K:$PATH"
export STRATUM_LIVE="${STRATUM_LIVE:-17624}"
export GSCDAT="${GSCDAT:-$HOME/Library/Application Support/kstars/GSC}"
export GSCBIN="$GSCDAT/bin"
SIM_HOME="$(mktemp -d)"
HOME="$SIM_HOME" indiserver -m 512 -p "$STRATUM_LIVE" indi_simulator_ccd indi_simulator_telescope indi_simulator_focus indi_simulator_wheel indi_simulator_guide &
PID=$!
trap 'kill "$PID" 2>/dev/null || true' EXIT
sleep 2
kill -0 "$PID"
"${GRADLE:-./gradlew}" assembleDebug testDebugUnitTest --console=plain
