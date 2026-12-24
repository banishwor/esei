#!/usr/bin/env bash
# Mock-log tests for classify-verdict.sh (Lucy's PR #16 flag: runner
# failures must not be misread as decoder failures). No device, no CI
# dispatch needed:  tools/watch-fixture/test-classify-verdict.sh
set -uo pipefail
cd "$(dirname "$0")"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT
failures=0

check() {
    # check <name> <expected> <device-state> <exit-status> <log-body>
    local name="$1" expected="$2" state="$3" status="$4" body="$5"
    printf '%s\n' "$body" >"$TMP/instrument.txt"
    local got
    got="$(./classify-verdict.sh "$TMP/instrument.txt" "$state" "$status")"
    if [ "$got" = "$expected" ]; then
        echo "ok   $name -> $got"
    else
        echo "FAIL $name -> $got (expected $expected)"
        failures=$((failures + 1))
    fi
}

check "pass" pass device 0 \
    "Time: 4.2

OK (1 test)"

check "actual fixture assertion" fixture-fail device 0 \
    "FAILURES!!!
Tests run: 1,  Failures: 1
java.lang.AssertionError: watch-fixture-assert: no first frame within 30s (error=null, decoder=nullxnull)
INSTRUMENTATION_CODE: -1"

check "decoder size assertion" fixture-fail device 0 \
    "FAILURES!!!
java.lang.AssertionError: watch-fixture-assert: decoder width expected:<320> but was:<640>"

check "fixture verdict survives later guest death" fixture-fail gone 1 \
    "FAILURES!!!
java.lang.AssertionError: watch-fixture-assert: no first frame within 30s (error=null, decoder=nullxnull)
error: device not found"

check "runner startup failure" runner-fail device 0 \
    "INSTRUMENTATION_FAILED: Unable to find instrumentation info for: ComponentInfo{com.dev.bitchord.test/androidx.test.runner.AndroidJUnitRunner}
INSTRUMENTATION_CODE: 0"

check "generic assertion is not a fixture verdict" runner-fail device 0 \
    "FAILURES!!!
java.lang.AssertionError: fixture copied empty"

check "runner timeout, device alive" runner-timeout device 124 \
    ""

check "lost guest, no verdict" guest-died gone 1 \
    "error: device not found"

check "lost guest, empty output" guest-died gone 1 \
    ""

check "device offline in output" guest-died device 1 \
    "adb: device offline"

if [ "$failures" -ne 0 ]; then
    echo "$failures classify-verdict test(s) failed"
    exit 1
fi
echo "all classify-verdict tests passed"
