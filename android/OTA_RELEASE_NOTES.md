Hertix 1.0.32

New
- Generated YouTube Music mixes now open as a selectable track list, with 50 songs loaded from the matching seed song's radio queue.
- Select individual songs or use Select all before downloading from a playlist preview.

Fixed
- Generated mixes no longer fall through to yt-dlp's unviewable playlist error.

Your library, playlists, favorites and play history are kept.

Hertix 1.0.31

New
- Redesigned YouTube search results with crisp widescreen video thumbnails, duration badges, views, song/video/playlist labels, and filter chips (All, Songs, Videos, Playlists).
- Video preview page with live audio playback: tap any video or song in search (or inside a playlist) to preview it with video and audio before downloading. Includes play/pause, mute/unmute, seek bar, format (MP3/MP4) and quality selection.
- YouTube Music-style playlist preview: tap any playlist to see its artwork, track count, total duration, and full numbered track list before downloading. Preview any track, queue individual songs, or multi-select tracks.
- Instant parallel download queueing: queue multiple songs back-to-back while searching without waiting for previous downloads or leaving the search screen, with a live queue banner and per-song progress badges.

Fixed
- Fixed Back navigation from About after visiting App Updates.
- Removed the single-download lock that prevented adding another song while one was preparing.

Your library, playlists, favorites and play history are kept.

Hertix 1.0.30

- New Hertix logo: an H made of two music notes. It is on the app icon, startup screen, Home header, widgets, notifications, Quick Settings tile and recap cards.

Your library, playlists, favorites and play history are kept.

Hertix 1.0.29

New
- New lyrics page: the line being sung is highlighted and stays in view, with playback controls below. Tap a line to play from it, or scroll freely and tap "Current line" to return.
- Choose one lyrics language and it stays for every song: Original, Tanglish, Tamil, Hindi, Telugu, Malayalam or Kannada.
- Translate lyrics to English, Tamil, Hindi, Telugu or Kannada on your phone. The first use of a language downloads about 30 MB.
- Notifications for new songs by the artists you play most, with a Download button, and for new Hertix versions.
- A weekly summary of your listening, play milestones, a reminder of favourites you have not played lately, and an alert when a download fails. Choose which ones you get in Settings > Appearance & notifications.

Fixed
- Highlighted lines now follow the song's exact position instead of running behind.
- Closing the player returns to the same place in your playlist, not to the first song.
- Lyrics appear sooner, without waiting for the slowest catalogue, and "Other version" steps through each different copy.
- The Download button on the App Updates page is no longer hidden behind the player, and links shared to Hertix open where you can download them.
- Light theme: menus, icons, status bar, player and startup screen are readable.

Lyrics saved in English letters stay in English letters. This update is about 15 MB larger because of translation.

Hertix 1.0.28

- Much better Tamil lyrics: song names are now read correctly from upload-style titles such as "Song Lyrical (Tamil) | Cast" or "Full_Video_Song_128k", so time-synced lyrics are found for far more songs.
- Matches are no longer rejected because a catalogue holds several copies of a song or a track credits many artists.
- Instrumentals no longer pick up the vocal version's words, and lyrics with broken timing are skipped in favour of timed ones.
- Lyrics out of time? Hold the line being sung to sync to it, or tap "Other version". A copy as long as your file is preferred.

Hertix 1.0.27

New
- Your 2026 recap: a card on Home that updates until 31 December, plus a December celebration when you open the app. It reads the play history already on your phone.
- Analytics page with All time, Week, Month and Year views, and an animated recap you can download or share as an image. Listening time is counted from this update on.
- Drag songs into your own order inside playlists.
- 10-band equalizer with saved presets (Android 9 and newer), skip silence and ReplayGain.
- Duplicate and cleanup finder, and an MP3 song info editor.
- Smart playlists, Android Auto and Bluetooth browsing, voice "play" requests and app shortcuts.
- Share playlists as a QR code or link, share a few lyric lines, and adjust lyric timing.
- Quick Settings tile, optional copied-link detection (off by default) and partial Tamil language support.

Fixed
- Home-screen widget buttons no longer crash the app.
- Crossfade no longer restarts the incoming song.
- Queue order, drag reordering and jumping to a queued song work with shuffle on.
- One rejected sync change no longer blocks the changes queued behind it.
- An unreadable download history is kept aside instead of being overwritten.

Your library, playlists, favorites and play history are kept.

Hertix 1.0.25

- Add adaptive HERTIX home-screen music widget (compact and expanded layouts) with artwork, track/artist info, play/pause/previous/next controls, and cold-start playback recovery.
- Improve lock-screen media controls and Media3 playback notification with dedicated "playback" channel (ID 8), HERTIX notification icon, music MediaMetadata, and fallback artwork.
- Deep-link widget, notification, and lock-screen taps directly to the HERTIX player screen.

Hertix 1.0.24

- Add true equal-power audio crossfade (1–12s, off by default) in Playback settings with dual-deck Media3 overlap and pause/resume/skip/shuffle/repeat handling.
- Preserve native Media3 gapless playback when crossfade is off.
- Add automatic recovery of interrupted and queued downloads after app restart or device reboot via JobScheduler + BOOT_COMPLETED receiver, with partial-file validation and paused/cancelled job exclusion.

Hertix 1.0.23

- Search exact-video, regional catalog and transliterated title sources together, keeping responsive results and prioritizing synchronized lyrics.
- Add additional regional timed lyric catalogs and timed video-caption fallback when a catalog has no match.
- Refresh the music client version from its service page so exact-video lyric requests remain compatible as that service changes.
- Cancel an old track’s lyric lookup cleanly when playback changes, so results cannot overwrite the current lyric state.
- Keep each playlist track linked to its exact video so source-based lyrics lookup works for individual songs.
- Search lyrics catalogs with native-script and Latin transliterations for Tamil and other Indian languages.
- Prefer time-synchronized lyrics when available and avoid false line highlighting for plain lyrics.
- Replace saved plain lyrics with synchronized lyrics when a better match is found.
- Prevent a crash when older saved tracks are opened or rescanned after adding optional lyric source metadata.
- Keep older library records and backups compatible with the new lyric source field.

Hertix 1.0.22

- Regional lyrics search now tries original-script and Tanglish queries and checks several closely matched YouTube Music sources.
- Download playlists directly from YouTube search results.
- Playlist retries skip completed tracks and retry failed tracks only. Older jobs recover completed tracks from saved files.
- Show the Hertix symbol when song artwork is unavailable.
- Make contextual popups and update notices more translucent so the page behind them remains visible.
