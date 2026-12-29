# Video Tab — Module Map, Audit Guide, and Removal Guide

This document exists so that any developer or AI agent can understand, audit,
fix, omit, or delete Esei's Video tab without reading the whole codebase.
It describes the feature as built in December 2026 on top of Esei
(v1.11.2 base; upstream BitChord v1.12 merged 26 Dec 2026, so the
merged tree is versionName 1.12 / versionCode 49 — checked against
main `e26e2b28`).

## What the Video tab is

- Bottom bar: Home · Explore · **Video** · Library · Search. Radio
  ("Mixed for you") moved to a prominent card at the top of Explore.
- Video tab is a native watch experience for any kind of video, not a
  browser in the app. No comments, subscribe buttons, channel pages,
  Shorts, or avatars — those were deliberately stripped. Cards and
  search rows and Up-next rows carry the channel on one line and
  "1.2M views • 3 days ago" small under it where the source states
  it (Bani, 26 Dec 2026) — stats on their own line, so a long
  channel name cannot truncate the age away; missing data shows
  only what is available, no blank gap.
- Same design language as the rest of Esei. Wide 16:9 thumbnails inside
  the Video tab only.
- **Settings toggle:** Video tab is **off by default** — fresh
  installs and updates alike — until the user turns it on in
  Settings (Appearance) or through the one-time guide (rule 9).
  Off = classic Esei (Radio tab back, music-first). This is
  runtime omission; no code removal needed to hide the feature.

## Product rules (do not break these in fixes)

1. **Watching from the Video tab never auto-saves/auto-downloads.**
   Auto-save (50% listening) applies to the music side only. Manual
   download is audio-only everywhere. Watching writes no video bytes.
2. **Intent decides auto-save:** browsing the Video tab while a song
   plays keeps auto-save counting. Deliberately watching (watch page or
   PiP) pauses it. "Listen only" or closing PiP resumes it.
3. **Presentation follows place:** music side uses the classic
   BitChord-style player; Video tab uses the watch-page style. Same
   track, place decides the look. "Listen only" converts to music
   style everywhere and starts auto-save conversion.
4. **Audio is the default mode.** No Audio/Video pill on the player.
   Per-song switch lives in the song menu ("Watch video / Audio only"
   presentation row, plus "Play video version / Play audio version"
   recording swap).
5. **Feed shelves, in order:** Most searched → Listen again →
   From your subscriptions (mixed round-robin by per-channel rank,
   signed-in only; not strict cross-channel newest-first — the model
   has no per-video dates to sort by, so a channel's newest ranks
   first within its own row only) →
   Manipuri songs → Hindi songs → English songs.
   Hindi/English defaults are fill-only: they show while personal
   shelves are thin and drop away as personal shelves grow. Manipuri
   default stays longest and always comes before Hindi/English.
   Titles carry no "New": channel shelves are rank order, not a
   proven newest-first across channels.
   Loading is progressive + cached (Bani, 29 Dec 2026): cached
   public/subscriptions shelves stand instantly from a disk cache
   (`VideoFeedCache`, cacheDir, atomic write, strict validation).
   History-derived shelves (most searched / listen again) are
   never persisted and are discarded from older cache files;
   they derive only from current local records on every launch,
   so cleared/removed history cannot resurface on the first
   frame, after a failed refresh, or across restarts. Manipuri
   is fetched first (before the other 45 channels compete for
   the uploads gate; with no cached Manipuri shelf it publishes
   progressively as channels land), and
   subscriptions/Hindi/English/extras swap their cached shelf
   only once complete — a failed source keeps its shelf, so
   quiet refresh never blanks the screen. Pull-refresh retains
   the visible public/same-identity subscriptions shelves as
   its base (visible wins over older disk state; history
   shelves are re-derived locally, never retained), so a
   failed refresh with good cards on screen finishes with
   those cards standing even if the cache file is absent.
   Display dedupe is separate from cache metadata: shelves
   are persisted without deduping across kinds, so a public
   card hidden behind a Recent/subscriptions copy remains in
   its own shelf when that copy clears or leaves. The cache
   snapshot is taken from the fill-filtered base, so once
   personal shelves are thick the dropped Hindi/English fill
   shelves leave the cache too instead of flashing on every
   cold start. The
   subscriptions shelf is
   identity-guarded in the cache: only a SHA-256 hash of the
   caching identity is stored, and the shelf stands only for that
   exact identity — never a previous listener's after a switch or
   sign-out. A successful authoritative-empty subscriptions
   answer always rewrites or clears the cache file, even when
   the replacement feed is empty or personal-only, so the old
   snapshot cannot return. Only a feed with nothing at all (no
   retained/cached shelves, no local, every network source
   empty) is the connection error.
6. **Default shelves are channel-seeded, official channels only**
   (Bani, 25–26 Dec 2026; search-seeded defaults rejected — unofficial
   and spam uploads). Each shelf merges its channels' uploads
   round-robin by per-channel rank, up to 20 cards. Filters, applied
   per channel before ranking: stated length over 1 minute and at
   most 10 minutes; missing duration drops (Shorts/compilation guard
   cannot be verified without it); no last-month window (uploads
   carry no date in the model). Manipuri alone also takes up to 2
   extras from a plain-YouTube "Manipur Song" search under its
   channel cards, deduped against them (dedupe-next); Hindi/English
   are channel-only, no search. Uploads are read from plain
   youtube.com (guest WEB browse of each channel's `VLUU…` uploads
   playlist), never YT Music: guest Music browse of that playlist
   answers an empty shell, which left the channel-only shelves
   missing signed-out (Bani's phone, 35c55862). Implement first, list told,
   add/remove later — the told list (65 channels, every id
   verified before landing; H360 PICTURES from Bani's supplied
   link). The list is also GitHub-hosted so it can change
   without an app update: `channels.json` at the repo root,
   exactly three shelf keys (`manipuri`, `hindi`, `english`),
   each a list of `{"name": …, "id": "UC…"}` entries — to
   add/remove a channel, edit that file on main (verify the
   id against the channel first; never guess one). The app
   fetches it raw at most daily, caches the last good list
   on device, and never blocks feed loading on it; the same
   65 compiled into `VideoFeed` are the bundled fallback for
   first launch/offline. Remote overrides only after strict
   validation (known shelf keys only, `UC…` id shape, name
   and size/count caps, no duplicate ids); a bad file is
   ignored whole and the previous list stands:

   Manipuri (20):
   - MAMI TAIBANG — `UCVzMjM4S_VyeUm2XqVvhGpQ`
   - SANDON RECORDS — `UCCOvRxshdh4YxUIwr8bjZEA`
   - Laishram Pictures — `UCGsoLLKeuaLegVfIsCxN_4g`
   - The BR Entertainment — `UCHjBmLoPsVECWk2M2fKzvBg`
   - YOUNG FILM PRODUCTION — `UCeqeLHhKI-23HzVGom4nAjA`
   - Sirius Films — `UCeP7LzT_PM6aei0yv-shh2w`
   - Epom Studios — `UC8CrSfF0Mo12swboUt4s-PQ`
   - Epom Media — `UCnP_0WRETLkxfZhepPTQbBw`
   - MFDC-Mobile Film Distribution Center — `UCSkJZcU5TP_tXDVrruAZy_Q`
   - THOUNA — `UC8YoUNQa5Vb1hbwHouJjsww`
   - GBDA Production House — `UCGIdc7YbUZawWFty2ElfUKQ`
   - Lanchenbi Leima — `UCDPZsr_9lTT7A5XmLavA1Aw`
   - KOHENSOME COLLECTION — `UCFMn7O4Ur_JZMepslngswAw`
   - Pushparani Huidrom — `UCuTbukc2DD90JLItnaSqVHA`
   - AJ Maisnam — `UC_9Xswmy4DVul27gYyGkK2g`
   - KHUMAN SALAI FILM PRODUCTION — `UC7q75Y60fsq4IsceCDtasQA`
   - LIKLAM FILM PRODUCTION — `UC2fJdqYAIhfQOi0IMctLDKg`
   - KR FILMS PRODUCTION — `UCAidrfS4wsWgDV_msVe_D7g`
   - Arbin Soibam — `UCXB84azuy16CWqJroyTztfA`
   - H360 PICTURES — `UCZnc7GjdVWPMFNmEDNu4MpA`

   Hindi (19):
   - T-Series — `UCq-Fj5jknLsUf-MWSy4_brA`
   - Zee Music Company — `UCFFbwnve3yF62-tVXkTyHqg`
   - Sony Music India — `UC56gTxNs4f9xZ7Pa2i5xNzg`
   - Saregama Music — `UC_A7K2dXFsTMAciGmnNxy-Q`
   - Tips Official — `UCJrDMFOdv1I2k8n9oK_V21w`
   - Ishtar Music — `UCWi_65E_L8tQZ34C6wVAlpQ`
   - YRF — `UCbTLwN10NoCU4WDzLf1JMOA`
   - Dharma Productions — `UCKQKIY2YlI4L5QVg7hhfjrQ`
   - Warner Music India — `UC507uEmHkM4ZRoEYswIqMFQ`
   - Universal Music India — `UCye6Oz0mg46S362LwARGVcA`
   - Times Music — `UCo07fumrTn1w4AxcU4j_uDw`
   - Speed Records — `UCOsyDsO5tIt-VZ1iwjdQmew`
   - White Hill Music — `UCxQRUQmsAHA5GMAI4nddx_w`
   - Desi Music Factory — `UCLtNvbkqea8wN_kGtfgx_Mw`
   - Shemaroo Filmi Gaane — `UCP6uH_XlsxrXwZQ4DlqbqPg`
   - Ultra Bollywood — `UCmL1WlDI8UkXDXCXcBQN9CA`
   - Goldmines Gaane Sune Ansune — `UCtW7qWjpCZ8zps-Cf2NF26w`
   - Rajshri — `UCEKWXRsfUHkan-D_ljU8Asw`
   - Eros Universe — `UCX52tYZiEh_mHoFja3Veciw`

   English (26):
   - Taylor Swift — `UCqECaJ8Gagnn7YCbPEzWH6g`
   - Ed Sheeran — `UC0C-w0YjGpqDXGB8IHb662A`
   - Billie Eilish — `UCiGm_E4ZwYSHV3bcW1pnSeQ`
   - Ariana Grande — `UC9CoOnJkIBMdeijd9qYoT_g`
   - The Weeknd — `UC0WP5P-ufpRfjbNrmOWwLBQ`
   - Dua Lipa — `UC-J-KZfRV8c13fOCkhXdLiQ`
   - Bruno Mars — `UCoUM-UJ7rirJYP8CQ0EIaHA`
   - Justin Bieber — `UCIwFjwMjI0y7PDBVEO9-bkQ`
   - EminemMusic — `UCfM3zsQsOnfWNUppiycmBuw`
   - Adele — `UCsRM0YB_dabtEPGPTKo-gcw`
   - Coldplay — `UCDPM_n1atn2ijUwHd0NNRQw`
   - ImagineDragons — `UCT9zcQNlyht7fRlcjmflRSA`
   - Maroon 5 — `UCBVjMGOIkavEAhyqpxJ73Dw`
   - Shawn Mendes — `UCAvCL8hyXjSUHKEGuUPr1BA`
   - Selena Gomez — `UCPNxhDvTcytIdvwXWAm43cA`
   - Camila Cabello — `UCio_FVgKVgqcHrRiXDpnqbw`
   - Post Malone — `UCeLHszkByNZtPKcaVXOCOQQ`
   - Drake — `UCByOQJjav0CUDwxCk-jVNRQ`
   - Rihanna — `UCcgqSM4YEo5vVQpqwN-MaNw`
   - Beyoncé — `UCuHzBCaKmtaLcRAOoazhCPA`
   - Lady Gaga — `UCNL1ZadSjHpjm4q9j2sVtOA`
   - Katy Perry — `UCYvmuw-JtVrTZQ-7Y4kd63Q`
   - OneRepublic — `UCi4EDAgjULwwNBHOg1aaCig`
   - Charlie Puth — `UCwppdrjsBPAZg5_cUwQjfMQ`
   - Alan Walker — `UCJrOtniJ0-NWz37R30urifQ`
   - Marshmello — `UCEdvpU2pFRCVqU6yIPyTpMQ`
7. **Watch page:** pinned player, title, Listen only, like / download
   (audio) / playlist / share, Up next with YouTube-style autoplay even
   if music AutoPlay is off. Picture continues after leaving the watch
   page; mini-player tap returns to the watch page; global Audio/Video
   setting is never flipped by watching. Back from watch page shows
   PiP-style mini window, not the Now Playing pill.
8. **Video tab = full YouTube, everything else = YouTube Music.**
   Search inside the Video tab asks plain youtube.com (WEB client,
   anonymous — nothing recorded in account or local search history),
   never the YT Music Videos filter, which buries non-music uploads.
   The watch page's channel-tap shelf does the same (Bani, 26 Dec
   2026): plain youtube.com search for the channel's name, kept to
   that channel's own uploads, so non-music uploads stand and rows
   state views/age where the source does.
   Main Search/Home/Library/Explore stay YT Music. Video search rows
   keep the tab's guards: stated duration over a minute (missing
   duration drops — the Shorts guard cannot be verified without it),
   no live/upcoming streams, dedupe, Video origin (no auto-save).
9. **Off by default, one-time guide** (Bani, 26 Dec 2026). The tab
   starts off for fresh installs and updates alike until the user
   enables it. The guide is offered once: update users on first
   open, fresh installs after some listening (~3 songs finished
   or ~10 minutes total, offline included), always at a natural
   moment (Home, nothing pushed over it) and never mid-song.
   "Show me" starts a focus walkthrough on Home (Bani final
   design, 26 Dec 2026): everything greys out except one live
   target with an animated hand tap — profile icon, then the
   Settings row in the account sheet (signed out, the profile
   tap lands in Settings directly), then Appearance, then the
   Video tab switch (Settings auto-scrolls to it; the scroll is
   keyed on the step, never row geometry, and only counts once
   the row is visibly in place — a target settled offscreen or
   boundless falls back to a tap-anywhere caption instead of
   trapping the user). No Back or
   Skip once inside; Skip lives only on the prompt before
   "Show me" (= off, never nag again). One toggle of the real
   switch completes it — including one started already-on,
   any one toggle counts and the final state is the user's —
   then the grey lifts and the switch is free immediately
   (on lands on the Video tab). A restart mid-walkthrough
   re-enters the current step's page; it neither skips nor
   strands. Enabling (or enabling-then-disabling) manually
   before the guide cancels it permanently. There is no replay
   row (the test-only "Replay Video guide" Settings row was
   removed 29 Dec 2026): the automatic offer is the only path —
   update users on first open, new users after some listening,
   signed-in (profile → account sheet → Settings) and signed-out
   (profile → Settings) walkthrough paths both unit-tested.
   State machine lives in
   `VideoGuide` (`VideoGuideStep`, unit-tested both account
   paths) + `AppSettings.videoGuideState`; prompt/step wiring
   in `MainActivity`, focus overlay in
   `ui/components/VideoGuideFocus.kt`, row bounds in
   `SettingsSheet`/`AccountProfileSelector`. Containment
   (audit A1/A2, 27 Dec 2026): the Settings-step overlay is
   drawn by `MainActivity` above the top/tab/mini chrome
   (`SettingsScreen` only reports row bounds via
   `onGuideTargetBounds`), and back/tab/profile/mini handlers
   are gated while the walkthrough runs, so nothing outside
   the live target is tappable — split-screen included. The
   prompt waits while an overlay (account selector, sign-in,
   sheet/menu) is up, Show me clears them, and a stray
   selector/sign-in mid-walkthrough is cleared by recovery.

## Files owned by the Video tab (delete these to remove the feature)

Core:
- `app/src/main/java/com/music/bitchord/data/VideoFeed.kt` — shelf
  assembly rules (order, caps, seeds, dedupe). Pure and unit-tested.
- `app/src/main/java/com/music/bitchord/data/VideoGuide.kt` —
  one-time guide state and thresholds (rule 9). Pure, unit-tested.
- `app/src/main/java/com/music/bitchord/data/VideoFeedCache.kt` —
  disk cache of public/subscriptions shelves, history-privacy
  and subscriptions identity guards (rule 5); hooks in
  `MainViewModel.fetchVideo`.
- `app/src/main/java/com/music/bitchord/data/VideoChannelList.kt` —
  remote `channels.json` list + bundled fallback + daily cache
  (rule 6); one hook in `MainViewModel.fetchVideo`. The repo-root
  `channels.json` itself is the editable list.
- `app/src/main/java/com/music/bitchord/data/VideoYouTubeSearch.kt` —
  plain youtube.com search for the Video tab (rule 8): videoRenderer
  parser and guards. The wire call is `Innertube.webSearch` (shared
  hook, below); everything else about the slice lives here.
- `sharedUi/src/jvmSharedMain/kotlin/com/music/bitchord/ui/screens/VideoScreen.kt`
  — Video tab feed screen.
- `app/src/main/java/com/music/bitchord/ui/screens/VideoWatchScreen.kt`
  — watch page.
- `app/src/main/java/com/music/bitchord/ui/screens/VideoSearchScreen.kt`
  — Video tab search.
- `app/src/main/java/com/music/bitchord/ui/screens/WatchUpNext.kt`
  — Up next list.

Tests:
- `app/src/test/java/com/music/bitchord/VideoGuideTest.kt`
- `app/src/test/java/com/music/bitchord/VideoFeedTest.kt`
- `app/src/test/java/com/music/bitchord/VideoFeedCacheTest.kt`
- `app/src/test/java/com/music/bitchord/VideoYouTubeSearchTest.kt`
- `app/src/test/java/com/music/bitchord/VideoChannelListTest.kt`
- `app/src/test/java/com/music/bitchord/VideoShelfDedupeTest.kt`
- `app/src/test/java/com/music/bitchord/download/AutoSaveOriginTest.kt`
- `app/src/test/java/com/music/bitchord/download/AutoSaveSessionTest.kt`
- `app/src/test/java/com/music/bitchord/playback/MusicOnlyConversionTest.kt`
- `app/src/test/java/com/music/bitchord/playback/PresentationMenuTest.kt`
- `app/src/test/java/com/music/bitchord/SearchHistoryCountTest.kt`

Related but **not** Video-tab-owned (keep if removing Video tab):
- `MusicVideoPlayer.kt`, `MusicVideoLayout.kt`, `AudioVideoMode.kt` —
  classic music-player video presentation; predates the tab.
- `PlaybackSpeed.kt` — general player feature.
- `ListenTogether.kt` blank-URL fix — general crash fix.
- Emulator screenshot workflow (`.github/workflows/ui-screenshots.yml`,
  `tools/ui-screenshots.sh`) — general test tooling.

## Hooks in shared files (unwire these to remove the feature)

Removing the tab cleanly means reverting the Video-related parts of:
- `MainActivity.kt` — bottom-bar tab list (Video replaces Radio),
  watch/PiP presentation routing, mini-player behaviour, guide
  prompt/walkthrough wiring (rule 9).
- `ui/MainViewModel.kt` — feed loading, shelf state, search-count
  recording, watch queue, the one `searchVideos` hook into
  `VideoYouTubeSearch` (rule 8), and the one `fetchVideo` hook
  into `VideoChannelList` + `VideoYouTubeSearch.channelUploads`
  (rule 6; the subscriptions shelf alone still reads
  `YtMusicRepository.channelUploads`, signed-in).
- `shared/.../data/innertube/Innertube.kt` — `webSearch`/`webBrowse`,
  the anonymous plain-youtube.com WEB calls beside `webNext`;
  removing the tab removes those two only, `webNext` stays.
- `playback/PlaybackService.kt` — watch-context latch, auto-save
  pause/resume hooks. **Careful:** AutoSave hooks and the stall
  watchdog also live here and must survive.
- `playback/MusicOnlyPlayback.kt` — presentation override latch.
- `download/AutoSave.kt` — origin gate (Video-tab plays excluded).
- `data/settings/AppSettings.kt` — Video tab on/off setting (off
  by default) + one-time guide state.
- `data/settings/SearchHistory.kt` — search-term count tracking
  (forward-only; counts start from the build that added them).
- `ui/screens/SettingsSheet.kt` — Video tab toggle row, guide
  spotlight/banner.
- `ui/components/SongActionsMenu.kt` — "Watch video / Audio only" and
  "Listen only" rows.
- `sharedUi/.../ui/screens/ExploreScreen.kt` — Radio card at top
  (keep the card if Radio should stay reachable without the tab).
- `shared/.../data/model/Models.kt`, `SearchHistoryEntity.kt` —
  video flags / count fields, incl. `viewCountText`/`publishedText`
  stats carried on cards and queue songs.
- `sharedUi/.../ui/icons/BitChordIcons.kt` — Video tab icon.
- Strings: tab-owned `video_*` keys in
  `app/src/main/res/values/strings.xml` and locale files; keep locale
  parity (English-fill gaps). Not every `video_*` key is tab-owned:
  classic-player resources such as `video_mode` predate the tab
  (present at `pre-video-tab` 7011dde0, still used by the Playback
  mode control in SettingsSheet) and must be preserved — reference-
  check each key and locale before removing any of them.

## Three ways to omit/remove

1. **Runtime omit (no code change):** Settings → Video tab off.
   Classic Esei returns; history/settings are kept, turning it back
   on restores everything.
2. **Code removal:** delete owned files above, unwire hooks, restore
   Radio as a bottom tab (or keep the Explore card), and remove only
   the tab-owned strings — never a blanket `video_*` wildcard, which
   would also delete classic/shared resources such as `video_mode`
   and break the classic build this guide promises to preserve.
   Reference-check each key and locale, then verify with a compile
   in a disposable branch plus full unit tests (unit tests alone do
   not prove the classic build still links its resources). Expected
   effort: one careful slice.
3. **Hard reset:** git tag `pre-video-tab` (commit `7011dde0`) is the
   mark point before any Video tab addition: v1.11.2/code 48 plus the
   song-menu presentation fix. Reverting main to this tag removes the
   Video tab and everything built after it, including general fixes —
   prefer option 2 unless the whole era must go.

## Audit guide (for a third-party agent auditing only this layer)

Scope: owned files + hooks listed above. Check, in priority order:
1. Auto-save rules: Video-tab watching never saves; browsing keeps
   counting; Listen only / PiP close resumes; Video tab off = classic
   behaviour, pause logic inactive.
2. Download rules: manual download audio-only from every entry point;
   no video bytes written by watching/PiP; encrypted download path is
   the only route (no MediaStore/plaintext).
3. Presentation: place decides style; global Audio/Video setting never
   flipped by watching; mini-player tap returns to watch page.
4. Feed: shelf order, channel-seeded defaults (official channels only, round-robin rank, 1–10 min stated, Manipuri +≤2 deduped search extras, Hindi/English channel-only), fill-only
   Hindi/English, subscriptions signed-in only, dedupe across shelves,
   loading spinner visible while shelves load. Video search is plain
   YouTube (rule 8) with its guards; main Search stays YT Music and
   Video searches record nothing anywhere.
5. Watch page: Up next autoplay, quality switch keeps position,
   buffering spinner centred with play/pause, PiP picture fills window,
   landscape controls reachable, back behaviour.
6. Guardrails that must survive any fix: encrypted downloads, 50%
   auto-save, storage cap, offline launch, playlists without an
   account, update checker points only to banishwor/esei, Discord
   stays out of Settings, Audio default, no player pill.

Known deliberate omissions (not bugs): comments, subscribe/channel
pages, Shorts, avatars, data/Wi-Fi
guard setting. Comments and subscriptions-as-shelf were approved as
later additions; subscriptions shelf is in scope, comments are not yet.

## Process notes

- One PR per slice; CI unit tests + build green before merge; emulator
  screenshots at milestones; phone test is the real proof for feel.
- Upstream merges: Video files are fork-only and upstream does not
  touch them; conflicts concentrate in shared hook files and locales.
  Keep internal names stable; stay out of upstream-hot files where
  possible (e.g. GlassNavBar).
- Release notes are Esei-first and never name individuals.
