#!/usr/bin/env bash
# Run the local-fixture watch-page proof on an already-booted emulator or
# device, streaming logcat to a file from before the test starts so the
# "watch-fixture:" evidence survives even if the guest dies (the PR #9
# lesson: a logcat dumped afterwards only says "waiting for device").
#
# Usage: tools/watch-fixture/run-proof.sh [output-dir]
set -uo pipefail
cd "$(dirname "$0")/../.."
OUT="${1:-watch-fixture-proof}"
mkdir -p "$OUT"

adb wait-for-device
adb logcat -c >/dev/null 2>&1 || true
timeout 600 adb logcat -v time >"$OUT/watch-fixture-logcat.txt" 2>&1 &
logcat_pid=$!
trap 'kill "$logcat_pid" >/dev/null 2>&1 || true' EXIT

./gradlew connectedDevDebugAndroidTest \
    -Pandroid.testInstrumentationRunnerArguments.class=com.music.bitchord.WatchFixtureProofTest
status=$?

sleep 2
kill "$logcat_pid" >/dev/null 2>&1 || true
trap - EXIT
echo "--- watch-fixture evidence lines ---"
grep -E "watch-fixture:" "$OUT/watch-fixture-logcat.txt" || echo "(none — guest may have died before logging)"
# Pull the still if the test got far enough to take one.
adb pull /sdcard/Android/data/com.dev.bitchord/files/Pictures/watch-fixture-proof.png \
    "$OUT/watch-fixture-proof.png" >/dev/null 2>&1 || true
exit "$status"
