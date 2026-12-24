#!/usr/bin/env bash
# Run the local-fixture watch-page proof on an already-booted emulator or
# device, streaming logcat to a file from before the test starts so the
# "watch-fixture:" evidence survives even if the guest dies (the PR #9
# lesson: a logcat dumped afterwards only says "waiting for device").
#
# Usage:
#   tools/watch-fixture/run-proof.sh [output-dir] [app-apk test-apk]
#
# With both APKs (the CI route) nothing is built here: the workflow builds
# app + test APKs and stops the Gradle/Kotlin daemons BEFORE booting the
# emulator, so no build daemon holds runner memory beside the guest
# (Lucy's isolation flag on PR #12). This script then only installs,
# instruments, pulls the screenshot, and uninstalls — in that order,
# because connectedDevDebugAndroidTest uninstalls the app (and its
# external-files screenshot) before a post-run pull can reach it, which
# is why the first PASS artifact had the log line but no PNG.
# Without APKs it falls back to connectedDevDebugAndroidTest for local
# use, with that same screenshot caveat.
#
# Every run writes watch-fixture-summary.txt with one category, so a
# failure is read by kind, not as a blanket fixture failure:
#   pass / fixture-fail / install-fail / guest-died / instrument-fail /
#   build-or-connected-fail (local fallback only; CI compile fails in its
#   own step before the emulator boots and never reaches this script)
set -uo pipefail
cd "$(dirname "$0")/../.."
OUT="${1:-watch-fixture-proof}"
APP_APK="${2:-}"
TEST_APK="${3:-}"
mkdir -p "$OUT"
SUMMARY="$OUT/watch-fixture-summary.txt"

category="instrument-fail"
status=1
finish() {
    {
        echo "category=$category"
        echo "exit=$status"
        if [ -s "$OUT/watch-fixture-proof.png" ]; then
            echo "screenshot=watch-fixture-proof.png ($(stat -c%s "$OUT/watch-fixture-proof.png" 2>/dev/null || echo '?') bytes)"
        else
            echo "screenshot=missing (log line is the proof; PNG is eyeball evidence only)"
        fi
    } >"$SUMMARY"
    cat "$SUMMARY"
    exit "$status"
}

adb wait-for-device
adb logcat -c >/dev/null 2>&1 || true
timeout 600 adb logcat -v time >"$OUT/watch-fixture-logcat.txt" 2>&1 &
logcat_pid=$!
trap 'kill "$logcat_pid" >/dev/null 2>&1 || true' EXIT

if [ -n "$APP_APK" ] && [ -n "$TEST_APK" ]; then
    echo "Installing prebuilt APKs (no build in this step):"
    echo "  app:  $APP_APK"
    echo "  test: $TEST_APK"
    if ! adb install -r "$APP_APK" >"$OUT/watch-fixture-install.txt" 2>&1 \
        || ! adb install -r "$TEST_APK" >>"$OUT/watch-fixture-install.txt" 2>&1; then
        category="install-fail"
        status=1
        cat "$OUT/watch-fixture-install.txt"
        sleep 2; kill "$logcat_pid" >/dev/null 2>&1 || true; trap - EXIT
        finish
    fi

    # am instrument exits 0 even when a test fails, so the verdict is
    # parsed from its output, never from its exit code alone.
    timeout 240 adb shell am instrument -w \
        -e class com.music.bitchord.WatchFixtureProofTest \
        com.dev.bitchord.test/androidx.test.runner.AndroidJUnitRunner \
        >"$OUT/watch-fixture-instrument.txt" 2>&1
    instrument_status=$?
    cat "$OUT/watch-fixture-instrument.txt"

    # Pull the still BEFORE uninstalling: uninstall deletes the app's
    # external-files dir the screenshot lives in.
    adb pull /sdcard/Android/data/com.dev.bitchord/files/Pictures/watch-fixture-proof.png \
        "$OUT/watch-fixture-proof.png" >/dev/null 2>&1 || true
    adb uninstall com.dev.bitchord.test >/dev/null 2>&1 || true
    adb uninstall com.dev.bitchord >/dev/null 2>&1 || true

    if grep -q "OK (1 test)" "$OUT/watch-fixture-instrument.txt"; then
        category="pass"; status=0
    elif grep -qE "FAILURES|AssertionError|INSTRUMENTATION_FAILED" \
            "$OUT/watch-fixture-instrument.txt"; then
        category="fixture-fail"; status=1
    elif [ "$(adb get-state 2>/dev/null || echo gone)" != "device" ] \
            || grep -qiE "device not found|device offline|connection refused" \
            "$OUT/watch-fixture-instrument.txt"; then
        # Guest death before/without a fixture verdict proves nothing
        # about surface/decode — keep it its own category.
        category="guest-died"; status=1
    else
        category="instrument-fail"; status=1
        echo "am instrument exit=$instrument_status with no parseable verdict"
    fi
else
    ./gradlew connectedDevDebugAndroidTest \
        -Pandroid.testInstrumentationRunnerArguments.class=com.music.bitchord.WatchFixtureProofTest
    status=$?
    if [ "$status" -eq 0 ]; then
        category="pass"
    else
        category="build-or-connected-fail"
    fi
    # Best effort only: the connected task may already have uninstalled
    # the app and its screenshot (the CI route above avoids this).
    adb pull /sdcard/Android/data/com.dev.bitchord/files/Pictures/watch-fixture-proof.png \
        "$OUT/watch-fixture-proof.png" >/dev/null 2>&1 || true
fi

sleep 2
kill "$logcat_pid" >/dev/null 2>&1 || true
trap - EXIT
echo "--- watch-fixture evidence lines ---"
grep -E "watch-fixture:" "$OUT/watch-fixture-logcat.txt" || echo "(none — guest may have died before logging)"
finish
