# SamaTV

A Netflix-style anime app for Android TV and phones. Personal project.

## Features

- **TV interface**: a billboard, rows of shows, series pages with seasons, VOSTFR/VF and episodes. Everything works with the remote, and with touch on a phone.
- **Player**:
  - native playback with a quality choice (Auto, 1080p, 720p…), remembered between episodes
  - resume where you stopped, and a seek bar you can drag
  - "Passer l'intro" during the opening
  - an "Épisode suivant" countdown at the credits; the next episode is prepared in advance, so it starts fast
- **Episode artwork**: a picture and a title for each episode.
- **Card menus**: hold OK on the remote (or long-tap) to resume, open the series, mark as watched or not watched, remove from "Reprendre la lecture", or add to "Ma liste".
- **Long seasons**: range buttons (1–25, 26–50…) jump straight to an episode.
- **Wi-Fi sync**: phone and TV share their history, "Ma liste" and the quality choice.
- **TV home screen**: in-progress shows appear on the TV's home screen, in the "Continue watching" row and in a SamaTV channel.
- **Updates**: the app updates itself from this repository's releases.

## Remote control (player)

| Key | Action |
|---|---|
| OK / Play-Pause | Pause / resume. When "Passer l'intro" or "Épisode suivant" is on screen, OK presses it |
| ◀ / ▶ | -10 s / +10 s. Hold for 30 s steps |
| ▲ | Show the progress bar |
| ▼ / Menu | Menu: quality, player, next/previous episode |
| Back | Close the menu or the "Épisode suivant" popup, else leave the player |

On a phone: tap to show the controls, double-tap the left or right half to seek, and use the back gesture to leave.

## Build

Requirements: JDK 17 and the Android SDK (platform 35). Android Studio bundles both.

```sh
./gradlew testDebugUnitTest   # unit tests
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

Local builds are signed with the machine's Android debug key (`~/.android/debug.keystore`). Android only installs an update over an app signed with the same key, so build on the machine whose key signed the installed app, or use the releases below.

## Install

On a phone or TV with *Developer options > USB debugging* enabled:

```sh
adb connect <tv-ip>:5555     # TV over the network; accept the prompt on the TV
adb install -r app-release.apk
```

You can also download the APK from the [releases](../../releases) and open it on the device.

## Releases and updates

Pushing a version tag builds and publishes a release with GitHub Actions ([`.github/workflows/release.yml`](.github/workflows/release.yml)):

```sh
git tag v0.2.0
git push origin v0.2.0
```

At launch, installed apps check for a newer release. They then show "Mise à jour …" on the home screen and install it in a couple of clicks. The first time, Android asks to allow SamaTV to install apps.

The workflow signs releases with the key stored in the repository secrets:

| Secret | Value |
|---|---|
| `SAMATV_KEYSTORE_BASE64` | the keystore file, base64-encoded |
| `SAMATV_KEYSTORE_PASSWORD` | keystore password |
| `SAMATV_KEY_ALIAS` | key alias |
| `SAMATV_KEY_PASSWORD` | key password |

Keep a copy of that keystore. Every version must be signed with it, or devices will refuse the update.

## Wi-Fi sync

Open the sync screen (⟳ on the home screen) on the TV and note its code. Type that code on the phone. The two apps then sync whenever both are open on the same Wi-Fi: launch, every minute, and after watching. For each episode, the most recent position wins. If the devices can't find each other automatically, add one by its IP address from the same screen.

## Project layout

| Folder | What |
|---|---|
| `data/` | catalogue client and parsers, watch history, metadata (artwork, intro times) |
| `data/sync/` | Wi-Fi sync between devices |
| `player/` | player screen and playback |
| `ui/` | home, search, series and sync screens, shared components and motion |
| `tv/` | TV home screen integration |
| `update/` | in-app updates |

## Credits

Intro and credits times: [AniSkip](https://aniskip.com). Show matching: [AniList](https://anilist.co). Episode artwork: [ani.zip](https://api.ani.zip).
