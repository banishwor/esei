<div align="center">

<br/>
<br/>

<img src="Logo.png" alt="Esei app icon" width="200" />

# Esei

### Esei — Manipuri for "song". Music and video, made simple.

**Esei** is a free Android music player and a fork of [BitChord](https://github.com/kushagrasinghx/BitChord) by [kushagrasinghx](https://github.com/kushagrasinghx), rebranded and maintained by **Banishwor Athokpam**. It puts Manipuri music first, then Hindi and English. You can listen, watch, download for offline, and make your own playlists — no account needed. All credit for the original app goes to its author and contributors; Esei is distributed under the same GPL-3.0 license.

<br/>

[![Latest release](https://img.shields.io/github/v/release/banishwor/esei?style=for-the-badge&labelColor=0d1117)](https://github.com/banishwor/esei/releases)
[![License](https://img.shields.io/github/license/banishwor/esei?style=for-the-badge&labelColor=0d1117)](https://github.com/banishwor/esei/blob/main/LICENSE)
[![Downloads](https://img.shields.io/github/downloads/banishwor/esei/total?style=for-the-badge&labelColor=0d1117)](https://github.com/banishwor/esei/releases)

<br/>

[**Download**](#download) · [**Screenshots**](#screenshots) · [**Features**](#features) · [**Contributing**](#contributing) · [**Disclaimer**](#disclaimer)

<br/>

</div>

> [!IMPORTANT]
> Esei is not affiliated with, endorsed by, or connected to YouTube or Google in any way. Use it at your own discretion.

---

<div align="center">

<h1><a id="screenshots"></a>Screenshots</h1>

<img src="Banner.png" alt="Esei — Home, word-synced lyrics and Downloads" width="100%" />

</div>

<h1><a id="features"></a>Features</h1>

### Why Esei instead of BitChord

Esei is a fork of BitChord (see [License](#license) below). On top of it, Esei adds:

- **A Video tab** (off by default) with a Manipuri-first video feed, plain YouTube video search, Listen only and picture-in-picture.
- **Official-channel shelves** — Manipuri first, then Hindi, then English — in the Video feed.
- **Next-song caching**, so the next song in your queue is prepared ahead.
- **Downloads that look after themselves** — auto-save when you really listen, a storage cap you choose, and an offline launch that goes straight to your downloads.
- **Playlists without an account**, kept on your phone.
- **An update checker** that looks at this repo's releases.
- The app is **rebranded as Esei** throughout.

### Manipuri first

- **Video shelves in your language order** — in the Video feed, Manipuri channels first, then Hindi, then English. The shelves come from a list of official channels built into Esei, so what you see is the real channel, not a copy. That list is checked for updates once a day, so new official channels can appear without an app update. Home keeps its YouTube Music shelves.
- **Radio** — with the Video tab on, Radio is one tap away from the Explore page. With Video off (the classic layout), Radio keeps its own tab.
- **Playlists without an account** — make, edit and keep your own playlists on your phone. Signing in is optional, only if you want your YouTube Music library and personal picks.

### Video tab (off by default)

- Video is **off when you first install Esei**, and stays off until you turn it on. A short guide offers to show you where the switch is; you can skip the offer and nothing changes.
- When it is on, the bottom bar is **Home · Explore · Video · Library · Search**.
- The Video feed shows Manipuri videos first, from those official channels, then Hindi, then English.
- **Search in Video searches plain YouTube videos**, not only music, and shows longer videos only — very short clips and live-style results are left out. Search everywhere else searches YouTube Music.
- On the watch page you can switch to **Listen only** — the video stops and only the sound keeps playing — or use **picture-in-picture (PiP)** to keep watching in a small window while you use other apps.
- Watching a video never downloads it by itself. If you want to keep a song, download it yourself; downloads are audio only.

### Downloads that look after themselves

- **Downloads kept inside Esei** — most saved songs are locked inside Esei, so other apps cannot open them, and no plain music files are left in your shared storage. A few offline saves are kept unencrypted, but only inside Esei's private app folder, where other apps cannot normally see them.
- **Auto-save at half a song** — if you really listen to half of a song, Esei saves it for offline by itself. Just skipping past, or caching the next song (below), does not count as listening. Songs longer than 15 minutes are not auto-saved.
- **A storage cap you choose** — pick 1, 2, 3, 4 or 5 GB in Settings. When the cap fills, your least-listened saves are removed first. Liked songs, saves under 7 days old, and the song playing now are always kept.
- **Next-song caching** — while a song plays, Esei quietly prepares the next song in your queue ahead of time, so it can start sooner with less waiting, even on mobile data. Only one song ahead is prepared, and there are size limits, so a very long next song may not be fully ready.
- **Offline launch** — open Esei with no connection and it goes straight to your downloaded songs.
- Downloads work on Wi-Fi and mobile data, and you can cancel a download while it is running.

### Listening

- **Search, browse and play** anything available on YouTube Music.
- **Hi-Res lossless audio** — FLAC/ALAC from a configured module source, with YouTube Music as fallback.
- **Gapless playback with true crossfade**, adjustable 0–12s.
- **Automix [Beta]** — DJ-style transitions with beat-matching and tempo-stretching.
- **Listen Together** — listen in sync with friends.
- **Background playback**, **local music library**, and **per-network audio quality** — separate quality ceilings for Wi-Fi and mobile data.
- **Playback speed** (0.5×–2.0×), **skip silence**, **sleep timer**, and **system equalizer** support.
- **Bit-perfect USB exclusive output** for a USB DAC, and **stats for nerds** — codec, bit depth and sample rate on the now-playing screen.

### Lyrics and look

- **Word-synced lyrics** — each word lights up as it is sung, from several lyrics sources.
- **Animated album canvas** and **dynamic theming** — the app colours follow the album art.
- **Frosted-glass UI** with Material 3 theming.

### Accounts and extras (all optional)

- **Sign in with your Google account** for your library and personal picks.
- **Spotify integration** — play your Spotify playlists and Liked Songs.
- **Scrobbling** to Last.fm and ListenBrainz.
- **Pluggable sources** and **proxy support** (HTTP and SOCKS5). [Proxy details](docs/PROXY.md).
- **Backup and restore** of your Esei data.
- **Update checker** — Esei checks this repo's releases and tells you when a new version is ready.

---

<div align="center">

<h1><a id="download"></a>Download</h1>

<a href="https://github.com/banishwor/esei/releases" target="_blank" rel="noopener noreferrer"><img src="https://cdn.jsdelivr.net/gh/JMcrafter26/badges@main/src/assets/supported/android/cozy.svg" alt="Download for Android" height="55"/></a>

Grab the latest signed APK from the [Releases](https://github.com/banishwor/esei/releases) page — or go straight to the [latest release](https://github.com/banishwor/esei/releases/latest). Sideloading requires enabling "Install unknown apps" for whichever app you download it with.

</div>

---

<div align="center">

<h1><a id="contributing"></a>Contributing</h1>

We welcome contributions to Esei! Please review our [Contributing Guide](CONTRIBUTING.md) and [Code of Conduct](CODE_OF_CONDUCT.md) before submitting a Pull Request.

[**Contributing Guide**](CONTRIBUTING.md) · [**Code of Conduct**](CODE_OF_CONDUCT.md) · [**Maintainers**](MAINTAINERS.md) · [**Additional Docs**](ADDITIONAL.md)

### Thanks to all contributors ❤

<a href="https://github.com/banishwor/esei/graphs/contributors">
  <img src="https://raw.githubusercontent.com/banishwor/esei/contributors/contributors.svg" />
</a>

</div>

---

<div align="center">

<h1><a id="disclaimer"></a>Disclaimer & Legal Notice</h1>

Esei is an independent, community-driven third-party player and client. It is **not** associated with Google LLC, YouTube, YouTube Music, Deezer, Telegram, or any of their parent companies.

* **No Media Hosting:** Esei does not host, upload, or store copyrighted music or video files. It operates strictly as an interface to scan local device storage or stream media directly from public, public-facing, or user-authenticated APIs.
* **Fair Use & API Usage:** This software is created solely for personal research, educational, and fair-use purposes. The user is entirely responsible for ensuring their usage aligns with their local copyright laws and YouTube Terms of Service.
* **No Ad-Blocking Guarantee:** While Esei focuses on providing a clean listening and watching experience, it does not guarantee permanent bypasses or modifications to commercial third-party platform conditions.
* **Copyleft:** Esei is free software under the GPLv3. The license does not let anyone forbid others from selling or redistributing copies, but any distribution must come with the Corresponding Source under the same license.

</div>

---

<div align="center">

<h1><a id="license"></a>License</h1>

This project is licensed under the **GNU General Public License v3.0 (GPLv3)**. See the [LICENSE](LICENSE) file for details.

Esei is built on [BitChord](https://github.com/kushagrasinghx/BitChord) by [kushagrasinghx](https://github.com/kushagrasinghx) and its contributors — thank you. Lyrics animation credit to [binimum](https://github.com/binimum/am-lyrics); lyrics providers include [lrc.red](https://lrc.red), [BiniLyrics](https://github.com/binimum), [BetterLyrics](https://github.com/better-lyrics/better-lyrics), [LyricsPlus](https://github.com/ibratabian17/YouLyPlus), [SimpMusic](https://github.com/maxrave-dev/SimpMusic), [Unison](https://unison.boidu.dev), [Megalobiz](https://www.megalobiz.com), [KuGou](https://www.kugou.com), [LRCLIB](https://lrclib.net) and [Genius](https://genius.com); USB output reference thanks to [Mornye](https://github.com/mornyeapp/Mornye).

</div>
