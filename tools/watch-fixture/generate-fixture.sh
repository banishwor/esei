#!/usr/bin/env bash
# Regenerate the rights-cleared local fixture for the watch-page proof
# harness. Synthetic ffmpeg testsrc2 + silence: no third-party content,
# no network, deterministic shape (320x180 H.264 baseline + AAC, 6s) —
# the same size class the screenshot walk seeds (held 240p) so the proof
# exercises the surface/decode path at walk scale.
#
# Usage: tools/watch-fixture/generate-fixture.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
OUT="app/src/androidTest/assets/watch-fixture.mp4"
mkdir -p "$(dirname "$OUT")"
ffmpeg -y -v error \
    -f lavfi -i testsrc2=size=320x180:rate=24:duration=6 \
    -f lavfi -i anullsrc=channel_layout=stereo:sample_rate=44100 \
    -t 6 -c:v libx264 -profile:v baseline -pix_fmt yuv420p -b:v 200k \
    -c:a aac -b:a 32k -movflags +faststart "$OUT"
ls -l "$OUT"
sha256sum "$OUT"
