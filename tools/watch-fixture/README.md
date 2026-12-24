# Watch-page local-fixture proof harness

Owed Phase 1C proof, route that does not depend on the dying CI emulator
walk. Tools/tests only — no app, auto-save or download-path changes.

## Why

The screenshot walk (`tools/ui-screenshots.sh`) dies on the CI emulator
~200ms after the watch tap, before any stream opens. First playback, first
video surface and stream resolution start together there, so the walk
cannot say which kills the guest. This harness removes resolve and network:
a rights-cleared synthetic fixture (ffmpeg `testsrc2`, 320x180 H.264 +
silence, 6s) plays through the same stack as the watch page — media3
ExoPlayer, audio track disabled, `TextureView` over the real
`MainActivity` window — and asserts `onRenderedFirstFrame` plus decoder
size, keeping a screenshot as eyeball evidence.

## Reading the result

| Fixture proof | Screenshot walk | Meaning |
|---|---|---|
| PASS | still dies | Surface/decode alone is fine; death needs resolve / first-playback concurrency. |
| FAIL / guest dies | dies | Surface/decode alone is enough; watch page not implicated. |
| PASS | PASS | Owed proof closed at emulator level; continuous playback stays phone test. |

## Run it

- CI: dispatch **Watch Fixture Proof** (`.github/workflows/watch-fixture-proof.yml`,
  `workflow_dispatch` only — build-first rule, not a PR gate).
- Local emulator/device: `tools/watch-fixture/run-proof.sh [output-dir]`
  streams logcat from before the test, so `watch-fixture:` evidence lines
  survive a guest death.
- Regenerate fixture: `tools/watch-fixture/generate-fixture.sh`
  (committed fixture sha256 `3509a886797ebfb59e484286ba95680cb65107ecbadbcbc72b0762e600bd758d`).
