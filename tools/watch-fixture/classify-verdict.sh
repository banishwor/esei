#!/usr/bin/env bash
# Classify a watch-fixture instrumentation run from its `am instrument`
# output. Usage:
#   classify-verdict.sh <instrument-output-file> [device-state] [exit-status]
# Prints exactly one category:
#   pass         OK (1 test) — first frame rendered
#   fixture-fail the test ran and its explicit first-frame/decoder
#                assertion failed (watch-fixture-assert: marker from
#                WatchFixtureProofTest). This is the ONLY category that
#                says anything about surface/decode.
#   guest-died   emulator/device lost with no fixture verdict
#   runner-fail  instrumentation runner could not start / crashed, or
#                the test failed some other way — no frame was
#                necessarily attempted, so this proves nothing about
#                decode (Lucy's flag on PR #16: generic FAILURES /
#                AssertionError / INSTRUMENTATION_FAILED must not be
#                read as a fixture failure)
#   runner-timeout instrument_status 124 (timeout) with the device
#                still alive and no verdict — its own category
set -uo pipefail

OUT_FILE="${1:?usage: classify-verdict.sh <instrument-output-file> [device-state] [exit-status]}"
DEVICE_STATE="${2:-device}"
INSTRUMENT_STATUS="${3:-0}"

if [ ! -f "$OUT_FILE" ]; then
    # No output at all: guest loss if the device is gone too,
    # otherwise the runner never produced a verdict.
    if [ "$DEVICE_STATE" != "device" ]; then
        echo "guest-died"
    else
        echo "runner-fail"
    fi
    exit 0
fi

if grep -q "OK (1 test)" "$OUT_FILE"; then
    echo "pass"
elif grep -q "watch-fixture-assert:" "$OUT_FILE"; then
    # Explicit first-frame/decoder assertion from the test itself.
    # Checked before guest loss: the verdict exists even if the guest
    # died afterwards.
    echo "fixture-fail"
elif [ "$DEVICE_STATE" != "device" ] \
        || grep -qiE "device not found|device offline|connection refused" "$OUT_FILE"; then
    echo "guest-died"
elif [ "$INSTRUMENT_STATUS" = "124" ]; then
    echo "runner-timeout"
else
    # INSTRUMENTATION_FAILED (e.g. Unable to find instrumentation
    # info), generic FAILURES/AssertionError from setup or other
    # asserts or runner crash with the device still alive:
    # harness/runner problem, not a decode verdict.
    echo "runner-fail"
fi
