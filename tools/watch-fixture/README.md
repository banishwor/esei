# Watch-page local-fixture proof harness

CI first-frame gate (Bani option A, 2026-12-26). Tools/tests only —
no app, auto-save or download-path changes.

## Why

Live YouTube resolve is bot-blocked from CI runner IPs
(`LOGIN_REQUIRED "Sign in to confirm that you're not a bot"`, verified
in the #61 emulator logs 2026-12-26: guest alive, no stream ever
opened), so the screenshot walk cannot assert a live first frame — it
would stay red whether the app is good or broken. The walk therefore
asserts watch-page UI only (Up next / Listen only / Back, Back returns
to the feed) and records the live outcome as evidence; this harness
carries the first-frame/decode gate with resolve and network removed,
and live resolve plus continuous playback are Bani's phone proof.
The harness plays a rights-cleared synthetic fixture (ffmpeg `testsrc2`, 320x180 H.264 +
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
| PASS | watch UI present | Emulator gate green; live resolve stays phone proof. |
| fixture-fail | any | Surface/decode regression; watch UI result does not excuse it. |
| PASS | watch UI missing | Watch-page navigation/UI regression; decode alone is fine. |

## Run it

- CI: **Watch Fixture Proof** (`.github/workflows/watch-fixture-proof.yml`)
  runs on every pull request as the first-frame gate, and on dispatch. The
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
