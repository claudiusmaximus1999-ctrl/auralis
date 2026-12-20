# Auralis
Original Android audio player (Kotlin, Media3/ExoPlayer, MediaStore). No ads, no trackers.

## Get the APK
Push this folder to a GitHub repo -> Actions tab -> "Build Auralis APK" -> download artifact `Auralis-apk`.
Or locally (Android Studio / JDK 17 + Android SDK): `gradle assembleRelease` -> app/build/outputs/apk/release/app-release.apk

## Where to modify
- UI: app/src/main/res/layout/*.xml, MainActivity.kt
- Library scan: AudioScanner.kt
- Playback / background service: PlaybackService.kt
- Name & package: app/build.gradle.kts (applicationId), res/values/strings.xml
- More formats (WMA, APE...): add an FFmpeg decoder extension for Media3.

## v1.1 features
Tabs (Songs / Albums / Artists / Folders), search, album art, mini player + full Now Playing screen,
seek, shuffle, repeat, playback speed, sleep timer, system equalizer shortcut, new gradient waveform icon.

## v1.2
Launch-time permission screen, dancing visualizer bars, spinning vinyl art, colors taken from album art,
album/artist/folder cards, animated list, floating mini player with progress, Shuffle all, greeting header.
Note: visualizer bars are an animation synced to play/pause (not real audio analysis).

## v1.3
WhatsApp audio hidden by default (toggle in ⚙), multi-select (long-press), share, delete (system confirmation),
unlimited playlists ("Ajouter à la playlist"), sorting (A-Z, Z-A, oldest/newest, shortest/longest), English + French UI.

## v1.4
Search behind a button, slimmer header, slide-up panels instead of pop-ups, playlist screen (Play / Shuffle / AutoMix,
drag to reorder), Crossfade (any playback) and AutoMix for playlists: on-device analysis (no internet), silence/talking
trimming, tempo + beat matching, smart order. CI workflow publishes the APK under Releases and a build log on branch ci-logs.


## v1.5
- AutoMix analysis is faster (parallel, songs about to play jump the queue) and shows a loading bar.
- AutoMix now also matches musical key, levels volume, blends on bar lines and rides fade-outs.
- Smart order uses tempo + key + energy (greedy + 2-opt).
- Silence skipping retries safely, applies late, and can run in normal playback (Settings).
- Calmer animations everywhere (one shared motion style).
