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
