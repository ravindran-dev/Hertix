<div align="center">
  <img src="public/hertix-symbol.png" alt="Hertix" width="96" />
  <h1>Hertix</h1>
  <p><strong>Music · discovery · playback</strong></p>
  <p>A local-first music player and media library for Windows and Android.</p>
</div>

Hertix discovers music, manages authorized media downloads and conversion, and keeps local files on your device. Windows uses React, TypeScript, Tauri and Rust. Android is a separate native Kotlin/Jetpack Compose application with Media3 playback. An optional Hertix account enables cloud library sync; local playback and downloads work without it.

## Platforms

| Platform | Application | Build requirements | Distribution |
| --- | --- | --- | --- |
| Android 8+ | Kotlin, Jetpack Compose, Media3 | JDK 17, Android SDK 36 | Development APK; production signing required |
| Windows x64 | React 19, TypeScript, Tauri 2, Rust | Node.js 22.16+, Rust/MSVC, C++ Build Tools, Windows SDK, WebView2 | NSIS installer or portable package |
| Linux (Terminal) | Python 3 (`curses`), `mpv`, `yt-dlp`, `ffmpeg` | Python 3.10+ (stdlib), `mpv`, `yt-dlp`, `ffmpeg` | Direct download (`hertix-tui.py` + `hertix_tui/`) |
| iOS | No target in this repository | — | — |

## Features

### Download and organize

- Analyze individual videos and playlists using yt-dlp metadata.
- Save MP3 audio or video with quality selection, conversion and optional metadata/artwork.
- Track real download progress, processing, export, completion and failure states.
- Pause, resume, cancel and retry downloads; inspect history and errors.
- Package playlist outputs as ZIP archives and choose local output locations.
- Keep preferences and task history locally, with recovery of interrupted work.

Queue policies, storage mechanisms and platform integration differ between Android and Windows; see the [architecture](docs/architecture.md).

### Windows desktop

- A light, music-app style window: frameless with Windows minimize/maximize/close buttons, an inset sidebar (Search, Home, Explore, Downloads, History, Library views and your playlists), a toolbar with “Find in …” search and sort, and a square-artwork album grid.
- A floating frosted playback bar (shuffle, previous, play/pause, next, repeat, now-playing display with seek, lyrics, up next and volume) and a right-hand panel for lyrics or the queue.
- Synchronized lyrics are looked up online (LRCLIB, matched like the Android app) when no adjacent `.lrc` exists, cached for offline playback, with on-device transcription as a fallback.
- Keyboard: `Ctrl+1`–`Ctrl+5` pages, `Ctrl+F` search, `Ctrl+L` lyrics, `Space` play/pause, `Ctrl+←/→` previous/next, `Ctrl+,` settings.

### Native Android music

- Play completed audio downloads or browse existing phone music through Android's audio index.
- Search and organize tracks, playlists, favorites and recent listening history.
- Use a persistent mini-player, full player, seek and media-volume sliders, queue, shuffle/repeat, playback speed, local lyrics and sleep timer.
- Continue playback through the service-owned Media3 engine while navigating the app.
- Access capability-aware audio effects; unsupported features are explained or disabled.
- Navigate through Home, Downloads, Library and Settings with animated glass surfaces, native blur on Android 12+, adaptive text and system-safe spacing.

### Terminal TUI (Linux)

<div align="center">
  <img src="docs/images/hertix-tui.jpg" alt="Hertix Terminal TUI" width="900" />
</div>

- Full-screen terminal dashboard (`hertix-tui.py` + `hertix_tui/`) with **Home**, **Downloads**, **Library**, **Queue**, and **Settings** tabs.
- Live audio visualizer, album artwork preview, waveform-style progress bar, shuffle/repeat/speed controls, and local library indexing (`All Songs`, `Favorites`, `Recently Played`, `Albums`, `Artists`, `Folders`).
- The YouTube search popup (`y`) updates as you type and previews the highlighted video. Press `m` for preview audio, `Enter` for full playback, or `d` to download a video. Kitty displays colour video. Other terminals display a moving text preview.
- Open playlist search directly with `Y`, or paste a playlist URL with `u`. Open a result, use `Space` to toggle tracks (`A` selects all, `N` clears all), then press `Enter` to review and confirm the install. Audio installs add the selected tracks to the Hertix library and create a named playlist by default.
- Keyboard-first navigation: `Tab` switch tabs, `Space` play/pause, `n`/`p` next/prev, `>`/`<` seek, `j`/`k` move, `/` search, `a` add folder/file, `t` theme, `?` help, `q` quit. The mouse wheel scrolls lists.
- Synced lyrics from LRCLIB (can be turned off in Settings), crossfade, and media keys / `playerctl -p hertix` through MPRIS (needs `python-gobject`).
- Library backup and restore in the Android app's format: `hertix backup [file]`, `hertix restore <file>`. Songs are matched by title, artist and length; audio files are not included.
- Cloud: sync from cloud adds songs, favourites and playlists to this PC; cloud backup only creates rows that do not exist yet, so it never overwrites or deletes phone data. Single songs can be uploaded from the `o` menu.

#### Themes

`auto` (default) follows the active Dmon desktop theme while the player runs, and uses the classic pink palette without Dmon. Also built in: `hertix`, `void`, `carbon`, `frost`, `aurora`, `ember`, `mono`. Add your own as `~/.config/hertix/themes/<name>.json`; any colour left out comes from `void`:

```json
{"colors": {"bg0": "#101010", "fg": "#EEEEEE", "accent": "#FFAA00"}}
```

See [player behavior and persistence](docs/MUSIC_PLAYER.md) and the [device audit](docs/MUSIC_PLAYER_AUDIT.md) for tested behavior and platform limitations.

## Get started

Clone the repository:

```sh
git clone https://github.com/ravindran-dev/Hertix.git
cd Hertix
```

### Terminal TUI (Direct Download — No Clone Needed)

Requirements: `python3`, `mpv`, `yt-dlp`, `ffmpeg` (optional: `chafa` or Kitty/Sixel terminal for cover art).

- **One-line install (no clone needed — installs `hertix` for Bash & Zsh):**

```sh
curl -fsSL https://ravindran-dev.github.io/hertix/install.sh | bash
```

Then run `hertix` in your terminal to sign in and open your songs (`hertix login` / `hertix logout` also supported).

- **Direct archive download:** [Download Hertix (`main.tar.gz`)](https://github.com/ravindran-dev/Hertix/archive/refs/heads/main.tar.gz) · [Download ZIP (`main.zip`)](https://github.com/ravindran-dev/Hertix/archive/refs/heads/main.zip)

### Android

Install JDK 17 and Android SDK platform 36. Set `ANDROID_HOME` or configure the ignored `android/local.properties` file. The first build needs network access for dependencies.

```sh
./android/gradlew -p android :app:assembleDebug
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
```

On Windows, use `android\gradlew.bat -p android :app:assembleDebug`. Debug builds use your local Android development key; preserve it to install updates without uninstalling. An APK signed with another key cannot replace the existing installation directly.

Open **Library → Phone music** to grant audio access and select existing songs. A playlist's **+** adds phone music to that playlist. Source files stay in place.

Full instructions: [Android development](android/README.md).

### Windows

Run in PowerShell on a configured Windows development machine:

```powershell
npm ci
npm run engines:install
npm run tauri dev
```

`npm run dev` starts a browser preview. Native downloads require the Tauri application. Engine provisioning downloads and verifies the Windows yt-dlp, FFmpeg, FFprobe and Deno resources.

Full instructions: [Windows development](docs/windows-development.md), [engine provisioning](docs/download-engine.md), [packaging](docs/packaging.md).

## Architecture

The applications share product identity and media workflows, while each platform owns its native runtime and persistence.

| Layer | Android | Windows |
| --- | --- | --- |
| Interface | Compose screens, adaptive layouts, motion/glass components | React pages, typed API boundary, Zustand |
| Downloads | `DownloadStore` and foreground `DownloadService` | Rust manager, bounded download/processing/archive pools |
| Playback | One service-owned ExoPlayer and MediaSession | Android player is not a desktop feature |
| Durable state | Atomic music JSON, download JSON, SharedPreferences | SQLite queue/history and compact playlist manifests |
| Files | MediaStore, SAF grants, private imports, FileProvider | Validated local paths and native filesystem operations |
| Media tools | youtubedl-android / FFmpeg integration | Provisioned standalone Windows executables |

Read the [architecture guide](docs/architecture.md) for component boundaries, data flows, recovery and extension rules.

```text
hertix-tui.py            Terminal TUI entrypoint
hertix_tui/              Terminal TUI modules (app, player, theme, lyrics, mpris, cloud sync, downloader)
android/                 Native Android app, services, tests and licensing
src/                     React interface, API boundary, store and utilities
src-tauri/               Rust desktop runtime and media pipeline
scripts/                 Windows engine provisioning and packaging
tests/                   Frontend regression tests
docs/                    Architecture, operations and verification reports
.github/workflows/       Android and Windows build validation
```

## Development checks

Frontend:

```sh
npm ci
npm run lint
npm test
npm run build
```

Terminal TUI:

```sh
python3 -B -m unittest discover -s tests/tui
```

Android:

```sh
./android/gradlew -p android :app:assembleDebug :app:testDebugUnitTest :app:lintDebug :app:assembleDebugAndroidTest
# Requires an authorized Android device or emulator:
./android/gradlew -p android :app:connectedDebugAndroidTest
```

Desktop native checks run on Windows:

```powershell
cargo fmt --manifest-path src-tauri/Cargo.toml -- --check
cargo clippy --manifest-path src-tauri/Cargo.toml --all-targets -- -D warnings
cargo test --manifest-path src-tauri/Cargo.toml
npm run tauri build
```

Instrumentation includes generated local audio and metadata fixtures; it does not download thousands of online videos. Some physical/background/network tests are opt-in and are not verified by a default test run. CI build success does not establish physical-device acceptance.

## Verification and limitations

- [Android integration audit](docs/MUSIC_PLAYER_AUDIT.md): playback, persistence, offline media, download integration and background-service checks.
- [Mobile UI and motion audit](docs/UI_COMPACT_AUDIT.md): device tests, responsive layouts, glass rendering, frame samples and remaining performance limits.
- [Windows verification](docs/verification.md): dated scheduler, media, archive and packaging results.

Android lock-screen controls, Bluetooth/headset behavior, real interruptions and OEM background restrictions still require broader physical-device acceptance. Virtualizer and loudness normalization are not implemented. Audio-effect availability varies by device. Frame samples include occasional slow frames; sustained 60fps is not certified.

YouTube availability and authentication requirements can change; an engine update may be necessary. No iOS application is included. Production Android signing and Windows code signing require publisher-controlled credentials.

## Documentation

| Topic | Guide |
| --- | --- |
| System design | [Architecture](docs/architecture.md) |
| Android build and permissions | [Android README](android/README.md) |
| Android music integration | [Music player](docs/MUSIC_PLAYER.md) |
| Download pipeline | [Download engine](docs/download-engine.md) |
| Scheduling and recovery | [Concurrency](docs/concurrency.md), [reliability](docs/reliability.md), [recovery](docs/recovery.md) |
| Distribution | [Packaging](docs/packaging.md), [Windows development](docs/windows-development.md) |
| Troubleshooting | [Troubleshooting](docs/troubleshooting.md) |

## Contributing

Keep native media work out of presentation components. Preserve track identity, playlist ordering, source files and durable state when changing UI or import flows. Include appropriate regression checks, explain platform limitations, and distinguish device verification from emulator or fixture tests. Never commit signing keys, cookies, credentials, downloaded media or local build artifacts.

## License

The Windows application and root project are [MIT licensed](LICENSE). The Android application is [GPL-3.0 licensed](android/LICENSE) because of its linked media dependencies. Preserve the [root third-party notices](THIRD_PARTY_NOTICES.md), [Android notices](android/THIRD_PARTY_NOTICES.md) and [Inter font license](android/licenses/Inter-OFL.txt) when distributing builds. The Android package must not be described as MIT-only.

Use downloaded content only with the rights or permissions required for your use.

<!-- about-the-author:start -->

<br />

<div align="center">

<img src="https://capsule-render.vercel.app/api?type=waving&color=gradient&customColorList=6,11,20&height=120&section=header&text=About%20the%20Author&fontSize=30&fontColor=ffffff&fontAlignY=65&animation=fadeIn" width="100%" alt="About the Author" />

<a href="https://github.com/ravindran-dev">
  <img src="https://avatars.githubusercontent.com/ravindran-dev?size=220" width="110" alt="Ravindran S" />
</a>

<h3>Ravindran S</h3>

<a href="https://github.com/ravindran-dev">
  <img src="https://readme-typing-svg.demolab.com?font=Fira+Code&weight=500&size=16&duration=2800&pause=900&color=7F3FF2&center=true&vCenter=true&width=520&height=32&lines=AI+%26+ML+Engineer;Linux+%26+Systems+Builder;Full-Stack+Developer;Edge+AI+%C2%B7+Wayland+%C2%B7+Rust" alt="AI & ML Engineer · Linux & Systems Builder · Full-Stack Developer" />
</a>

<p>
  <img src="https://img.shields.io/badge/B.E.%20CSE%20(AI%20%26%20ML)-Chennai%20Institute%20of%20Technology-7F3FF2?style=flat-square" alt="B.E. CSE (AI & ML), Chennai Institute of Technology" />
  <img src="https://img.shields.io/badge/Based%20in-Chennai%2C%20India-1f2937?style=flat-square" alt="Chennai, India" />
</p>

<sub>I build keyboard-first Linux desktops, small and fast edge-AI models, and full-stack products that run where people need them.</sub>

<br /><br />

<table>
  <tr>
    <td align="center" width="25%"><img src="https://raw.githubusercontent.com/Tarikul-Islam-Anik/Animated-Fluent-Emojis/master/Emojis/Animals/Penguin.png" width="36" alt="" /><br /><b>Linux &amp; Systems</b><br /><sub>Wayland desktops, Arch tooling, kernel-level security</sub></td>
    <td align="center" width="25%"><img src="https://raw.githubusercontent.com/Tarikul-Islam-Anik/Animated-Fluent-Emojis/master/Emojis/Hand%20gestures/Brain.png" width="36" alt="" /><br /><b>Edge AI &amp; ML</b><br /><sub>Sub-1 GFLOP vision models, local LLM agents</sub></td>
    <td align="center" width="25%"><img src="https://raw.githubusercontent.com/Tarikul-Islam-Anik/Animated-Fluent-Emojis/master/Emojis/Objects/Laptop.png" width="36" alt="" /><br /><b>Full-Stack</b><br /><sub>FastAPI, TypeScript and Next.js, native Kotlin</sub></td>
    <td align="center" width="25%"><img src="https://raw.githubusercontent.com/Tarikul-Islam-Anik/Animated-Fluent-Emojis/master/Emojis/Objects/Keyboard.png" width="36" alt="" /><br /><b>R NVIM</b><br /><sub>A fast, keyboard-first Neovim setup</sub></td>
  </tr>
</table>

<br />

<img src="https://skillicons.dev/icons?i=py,cpp,rust,go,ts,react,fastapi,pytorch,linux,arch,docker,aws&theme=dark" alt="Python, C++, Rust, Go, TypeScript, React, FastAPI, PyTorch, Linux, Arch, Docker, AWS" />

<br /><br />

<a href="https://ravindran-dev.github.io"><img src="https://img.shields.io/badge/Portfolio-ravindran--dev.github.io-7F3FF2?style=for-the-badge&logo=googlechrome&logoColor=white" alt="Portfolio" /></a>
<a href="https://github.com/ravindran-dev"><img src="https://img.shields.io/badge/GitHub-ravindran--dev-181717?style=for-the-badge&logo=github&logoColor=white" alt="GitHub" /></a>
<a href="https://www.linkedin.com/in/ravindran-s-982702327"><img src="https://img.shields.io/badge/LinkedIn-Ravindran%20S-0A66C2?style=for-the-badge&logo=linkedin&logoColor=white" alt="LinkedIn" /></a>
<br />
<a href="https://leetcode.com/u/ravindrans_dev/"><img src="https://img.shields.io/badge/LeetCode-ravindrans__dev-FFA116?style=for-the-badge&logo=leetcode&logoColor=111111" alt="LeetCode" /></a>
<a href="https://stackoverflow.com/users/32134462/ravindran-s"><img src="https://img.shields.io/badge/Stack%20Overflow-Ravindran%20S-F58025?style=for-the-badge&logo=stackoverflow&logoColor=white" alt="Stack Overflow" /></a>
<a href="mailto:ravindrans.dev@gmail.com"><img src="https://img.shields.io/badge/Email-ravindrans.dev%40gmail.com-EA4335?style=for-the-badge&logo=gmail&logoColor=white" alt="Email" /></a>

<br /><br />

<a href="https://github.com/ravindran-dev"><img src="https://img.shields.io/github/followers/ravindran-dev?label=Follow%20%40ravindran-dev&style=social" alt="Follow @ravindran-dev" /></a>

<sub>If this project helped you, a star on the repo means a lot.</sub>

<img src="https://capsule-render.vercel.app/api?type=waving&color=gradient&customColorList=6,11,20&height=90&section=footer" width="100%" alt="" />

</div>

<!-- about-the-author:end -->
