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

Read the category in `watch-fixture-summary.txt` first — failures are
counted by kind, and only `fixture-fail` says anything about
surface/decode:

| Category | Meaning |
|---|---|
| `pass` | First frame rendered from the local fixture. Proves basic decode/rendering on this emulator only — not the watch-page lifecycle, resolve, or continuous playback (phone proof). |
| `fixture-fail` | The test ran and its explicit first-frame/decoder assert failed (`watch-fixture-assert:` marker). The only category that is surface/decode evidence. |
| `guest-died` | Emulator died before/without a fixture verdict. Proves nothing about decode; do not read as a surface failure. |
| `install-fail` / `runner-fail` / `runner-timeout` | Harness/runner problem (runner could not start or crashed, generic test failure, or instrument timeout 124 with device alive). No frame was necessarily attempted — not a fixture verdict. |
| (workflow build step fails) | Compile failure, before the emulator ever boots. |

| Fixture proof | Screenshot walk | Meaning |
|---|---|---|
| PASS | still dies | Surface/decode alone is fine; death needs resolve / first-playback concurrency. |
| fixture-fail | dies | Surface/decode alone is enough; watch page not implicated. |
| PASS | PASS | Owed proof closed at emulator level; continuous playback stays phone test. |

## Run it

- CI: dispatch **Watch Fixture Proof** (`.github/workflows/watch-fixture-proof.yml`,
  `workflow_dispatch` only — build-first rule, not a PR gate). The
  workflow builds app + test APKs and stops the Gradle/Kotlin daemons
  before booting the emulator; the proof step only installs,
  instruments, pulls the screenshot, and uninstalls, so no build daemon
  holds runner memory beside the guest and the PNG is pulled before
  uninstall can delete it.
- Local emulator/device: `tools/watch-fixture/run-proof.sh [output-dir]
  [app-apk test-apk]` — with both APKs it takes the same prebuilt route
  as CI; without them it falls back to `connectedDevDebugAndroidTest`
  (whose uninstall may delete the screenshot before the pull). Either
  way it streams logcat from before the test, so `watch-fixture:`
  evidence lines survive a guest death.
- Regenerate fixture: `tools/watch-fixture/generate-fixture.sh`
  (committed fixture sha256 `3509a886797ebfb59e484286ba95680cb65107ecbadbcbc72b0762e600bd758d`).
