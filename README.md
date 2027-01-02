# MovieDB

**English** | [简体中文](README.zh-CN.md)

MovieDB turns movies and TV shows on local and cloud drives into a searchable library with playback history and resume support. Choose your folders and MovieDB matches titles and episodes, fetches artwork, cast and summaries from TMDB, and brings together ratings from multiple sources. Windows and macOS include a desktop app and web UI. Android phones and tablets can build a library and play videos independently.

**[What's new in v0.21.0](CHANGELOG.md#v0210)** · Swipe through personalized picks on your device, press and hold to speed up playback on Android, add several folders at once and fit the desktop app into narrower split-screen layouts.

> The user interface is in Simplified Chinese.

![Home page with the “Latest additions” carousel](docs/images/home-dark.webp)

## Features

- **Library** — resume playback, browse recent additions and unwatched titles, filter by genre, decade, rating and language, and organize favorites and collections.
- **Discover** — filter daily, weekly, popular, top-rated and currently airing TV charts by genre and region. Browse winners of five TV awards by year and preview shows and cast even before adding them to your library. For You (为你推荐) is off by default. Once enabled, swipe right to like or left to dislike and undo a swipe if needed. Your choices stay on this device. Turn off recommendations to clear them.
- **Rich detail pages** — TMDB artwork, title logos, cast, overview; ratings from IMDb, Douban, Rotten Tomatoes, Metacritic, Letterboxd and Trakt; file details (4K, HDR10 / Dolby Vision, codecs, audio channels) read by ffprobe; season and episode browser; save posters and stills at full size.
- **Built-in drive layer** — direct support for Quark, UC, Aliyun Drive, Baidu Netdisk and 115 (QR login), 123 Cloud and WebDAV (password), OneDrive and Google Drive (web authorization) and local folders, plus AList / OpenList passthrough; credentials renew automatically, and existing AList / OpenList storages can be imported in one step. Read-only listing and playback, never uploads or deletes.
- **Automatic import and review** — new folders import clear matches by default. Open the AI Import Assistant in the upper left to see progress, check for missing episodes or correct a title. Turn off automatic import for any folder you prefer to review manually.
- **Link editor** — check every file against TMDB episodes, fix numbering with a visual filename-rule editor, handle per-folder seasons, continuous numbering and multiple versions of the same episode.
- **Local playback** — opens MovieDB `/stream` URLs in the bundled mpv by default, or in MPC-HC, IINA, VLC or the system default app, with redirect, single-connection and ranged multi-part proxying. AList / OpenList, Quark and UC default to bounded background read-ahead shared across player requests; external subtitles (.srt, .ass and the like) in the same folder or a subtitle subfolder are loaded automatically; mpv, MPC-HC and IINA record progress and resume where you left off.
- **Desktop app** — Windows installer or portable zip, macOS `.dmg` for Apple silicon and Intel; bundles Python, all dependencies, ffprobe and the mpv player, and runs in its own native window (the system WebView2 / WKWebView — no bundled browser engine).
- **Guided setup** — select multiple folders and start browsing as soon as the first title is ready. A three-page tour introduces navigation and controls on your device.
- **Optional cloud service** — sign in for accelerated TMDB access and rate-limited AI matching. Plus supports up to 10 devices, automatic corrections, shared ratings and artwork selection. Personal API keys take priority. Local playback stays free.
- **Optional remote access** — reach the library through a Cloudflare Tunnel, with a read-only snapshot on Cloudflare Workers when your computer is offline.

| | |
|---|---|
| ![Movie detail page](docs/images/movie.webp) | ![Series detail page with episodes](docs/images/series.webp) |
| Movie details, ratings and file quality | Seasons, episodes and resume |
| ![Library grid with filters](docs/images/library.webp) | ![Discovered files ready to link](docs/images/discovery.webp) |
| Browse and filter the library | Smart discovery groups new files |
| ![Link editor with filename rules](docs/images/association.webp) | ![Settings page](docs/images/settings.webp) |
| Fix seasons and episodes with filename rules | Configure and check each service |

## Requirements

- **A local folder or a supported cloud-drive account** — add it directly during setup; no AList installation is required. See [drive credentials](docs/en/adding-media.md#drives-and-credentials).
- Posters and details come from TMDB. The installers ship with a built-in API key, so you don't need your own (you can still set one in Settings).
- Optional: an **MDBList** API key for extra ratings, an **AI** API key for smarter recognition, and a **video player** if you run from source (the installers bundle mpv; otherwise MPC-HC on Windows, IINA on macOS).

## Install

Download the latest version from [Releases](https://github.com/YUGOOD515/movie-db/releases).

### Android

During playback, press and hold to switch to 2×, or 3× if you’re already watching at 2×. Release to return to your previous speed.

Requires Android 9 or newer. Download `MovieDB-<version>-Android-arm64-v8a.apk` (most phones and tablets) or `MovieDB-<version>-Android-x86_64.apk` (x86_64 devices and emulators) and open it on your device to install. Install updates over the existing app using the matching ABI. If an older test build has a conflicting signature, keep it installed to avoid losing its data. See [Android notes](android/README.md).

### Windows

Run `MovieDB-Setup-<version>.exe`. It installs for the current user into `%LOCALAPPDATA%\Programs\MovieDB` without administrator rights. Start **MovieDB** from the Start menu or desktop; it opens in its own window using the Microsoft Edge WebView2 built into Windows (systems without it fall back to the browser). Closing the window keeps MovieDB running in the background so scans and sync carry on; the tray icon offers Open MovieDB, Settings, Open data folder, View log, Restart and Quit. Launching it again brings the existing window to the front.

Prefer no installer? Use `MovieDB-<version>-portable.zip`: unzip and run `MovieDB.cmd`. The portable version keeps its data next to the program, so you can carry the whole folder around.

### macOS

Download `MovieDB-<version>-macOS-arm64.dmg` (Apple silicon) or `-x86_64.dmg` (Intel); macOS 11 or later. Open the `.dmg` and drag MovieDB into **Applications**. MovieDB opens in its own window and stays in the Dock: closing the window keeps it running, clicking the Dock icon reopens it and ⌘Q quits. The MovieDB menu has Settings (⌘,), Open data folder, View log and Restart; the Go menu has Back / Forward (⌘[ / ⌘]).

The app is not signed with an Apple Developer ID, so the first launch is blocked. Open **System Settings → Privacy & Security** and click **Open Anyway** (needed once), or run:

```sh
xattr -dr com.apple.quarantine /Applications/MovieDB.app
```

### Updating

Install the new version over the old one. Your library and settings live in a separate data folder and are kept. Uninstalling removes the program only, unless you choose to delete the data as well.

## Getting started

The MovieDB desktop app serves `http://127.0.0.1:5000` locally (if another program already uses port 5000 — on macOS usually the AirPlay Receiver — it moves to the first free port in 5050–5059 and remembers it) and shows it in its window (prefer the browser? Set *Interface* (界面打开方式) under **Settings → Connection → This computer** to the system browser, or `MOVIEDB_UI=browser`).

1. **Choose how to sign in.** Use WeChat, a phone number or an eight-character pairing code. Choose **Skip sign-in** (暂不登录) to use your local configuration.
2. **Connect a source.** Add a local folder or cloud drive, or import existing mounts from AList / OpenList.
3. **Check metadata.** MovieDB tests TMDB in the background and prompts you if the connection fails. On desktop, open **Metadata** (影视资料) from the folder picker to test an optional MDBList ratings key separately.
4. **Choose folders.** On desktop, select folder names and use the arrows to browse deeper. Selecting a folder includes all its subfolders. Start importing now or add folders later in **Settings → Sources & drives** (设置 → 片源与网盘).

Scanning and importing continue during the tour. To review uncertain matches, open the **AI Import Assistant** (AI 导入助手) in the upper left or go to **Settings → Sources & drives → Manual linking** (手动关联) to check individual episodes. See [Adding media](docs/en/adding-media.md).

## Configuration

**Settings** (设置) includes Cloud Service, Sources & drives, Connection, Data providers, AI and Wipe data. Test services in their respective tabs and expand **Advanced** for less common options. Saved passwords and keys stay hidden. Leave those fields blank to keep the current values.

Settings are stored in a `.env` file in the data folder and take effect immediately, except the port (`MOVIEDB_PORT`), which needs a restart (use **Restart MovieDB** in the settings page or tray menu). The full list of variables is in [Configuration](docs/en/configuration.md).

### Where your data lives

The library (`library.db`), local state (`local.db` — discovery, jobs, drive configuration and rating caches), settings (`.env`), posters, thumbnails, the IMDb data and logs are all kept in the **data folder**. Use **Open data folder** in the tray / menu bar to find it.

| How you run MovieDB | Data folder |
|---|---|
| Windows installer | `%LOCALAPPDATA%\MovieDB` |
| macOS | `~/Library/Application Support/MovieDB` |
| Windows portable zip | the `app\` folder inside the unzipped directory |
| From source | the repository root |

Set the `MOVIEDB_DATA_DIR` environment variable to use another location. **Settings → Wipe data** can wipe local data and return to the first-run walkthrough.

### Players

| Player | Platform | Watch progress |
|---|---|---|
| Bundled mpv | Windows, macOS 15 or later (default) | Recorded and resumed |
| MPC-HC | Windows | Recorded and resumed; enable the web interface in MPC-HC *Options → Web Interface* |
| IINA | macOS | Recorded and resumed |
| Your own mpv | All | Recorded and resumed |
| VLC, system default app | All | Opens only, no progress |

Leave the player empty to use the bundled mpv, or the first player installed when there is none.

## Run from source

Requires Python 3.13+ and [uv](https://docs.astral.sh/uv/).

```sh
uv sync
uv run --with pystray --with pywebview python desktop.py   # native window + tray
uv run python desktop.py                  # console only, Ctrl+C to quit
uv run --with pytest python -m pytest -q  # tests
```

On macOS, install the tools with `brew install uv ffmpeg` and a player such as `brew install --cask iina`. Building installers, the project layout and other developer notes are in [Development](docs/en/development.md).

## Documentation

- [Adding media](docs/en/adding-media.md) — smart discovery, AI recognition, the link editor, deleting titles
- [Configuration](docs/en/configuration.md) — settings, environment variables, players, rate limits
- [Remote access](docs/en/remote-access.md) — Cloudflare Tunnel and the read-only cloud snapshot
- [Development](docs/en/development.md) — running from source, tests, offline test API, building installers
- [Changelog](CHANGELOG.md) (Chinese)

## Community

For questions, feedback, or discussion, join the QQ group **1139558221** (Chinese) or open an [Issue](https://github.com/YUGOOD515/movie-db/issues):

<img src="docs/images/qq-group.webp" alt="MovieDB QQ group QR code (1139558221)" width="220">

## License

MovieDB's own code is licensed under the **GNU Affero General Public License v3.0 or later** (full text in [LICENSE](LICENSE)); third-party attribution is listed in [NOTICE](NOTICE). Bundled third-party code and assets keep their original licenses (for example the libraries in `static/vendor/`, the LGPL build of ffprobe and the GPLv2+ mpv in the installers). Movie data and images come from [TMDB](https://www.themoviedb.org); this product uses the TMDB API but is not endorsed or certified by TMDB.
