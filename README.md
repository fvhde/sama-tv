# SamaTV

A Netflix-style Android TV app for watching Anime-Sama on a TV with the remote, without the site's ads.
Personal project, sideloaded onto your own TV.

## What it does

- **Home**: a hero carousel, "Reprendre" (continue watching), "Ma liste", latest episodes, new releases, classics, hidden gems and the weekly release calendar.
- **Search**: the full anime catalogue with live search.
- **Anime page**: synopsis, genres, seasons, films and OAVs, a VOSTFR/VF switch, and episodes with progress bars.
- **Player**: a native player (Media3/ExoPlayer) with a **quality chooser** (Auto / 1080p / 720p…, remembered between episodes) and a seek bar you can drag. It resumes where you stopped ("Reprise à 12:34") and counts down to the next episode at the end. Switch video host from the ▼ menu. If a host can't be played natively, the app falls back to the host's own web player.
- **Ad blocking**:
  - Requests to ad and tracking hosts are dropped: a built-in list plus the [StevenBlack hosts list](https://github.com/StevenBlack/hosts), refreshed weekly.
  - Popups are refused.
  - Click-hijacking redirects to other sites are blocked.
  - Once the video runs, everything on the page except the `<video>` is hidden.
- **Passer l'intro / Épisode suivant**: opening and credits times come from [AniSkip](https://aniskip.com), matched to the show through AniList's MyAnimeList IDs. "Passer l'intro" shows during the opening. At the credits, an "Épisode suivant" popup counts down 10 s, unless you pick "Regarder le générique". When AniSkip has no data for an episode, the button offers a +85 s jump during the first 4 minutes, and the popup appears 1:40 before the end.
- **Domain changes**: the app reads the official status page [anime-sama.pw](https://anime-sama.pw) and follows redirects between domains. It looks for the live domain again whenever requests start failing, so a move from `.to` to a new domain is picked up on its own.
- **Look**: Netflix-style billboard and rows with Crunchyroll's orange and the Lato font. Works with a TV remote and with touch.

## Phone ↔ TV sync (Wi-Fi)

"Reprendre la lecture", "Ma liste" and the preferred quality sync directly between devices on the same Wi-Fi. No account or server is involved, and nothing leaves your network.

- **Pairing, once:** open the sync screen (⟳ on the home screen) on the TV and note its code, e.g. `K7QX-M2PA`. On the phone, type it under "Associer à un autre appareil".
- **How devices find each other:** each app runs a small HTTP server (port 47630) and announces itself with mDNS (`_samatv._tcp`). Devices that answer with the same code sync both ways. For each episode, the most recent position wins.
- **When it syncs:** whenever both apps are open: at launch, every minute, ~30 s after you watch, and when you leave the player. Devices remember each other's addresses.
- **If discovery doesn't work** (some routers block mDNS): add the other device by its IP address, at the bottom of the sync screen.

## How it works

| Layer | What |
|---|---|
| UI | Kotlin, Jetpack Compose for TV (`androidx.tv:tv-material`) |
| Catalogue | OkHttp + Jsoup parsing of the public pages (home, `/catalogue`, anime page, season page) |
| Playback | A WebView loads the episode page and drives the site's own episode/player pickers. Then it opens the video host's page, muted and hidden, and picks up the stream it loads (`.m3u8` / `.mp4`). ExoPlayer plays that stream with the same cookies and Referer. If that fails, the host's page is shown and its `<video>` is controlled through injected JS |
| Storage | Watch history and "Ma liste" in SharedPreferences (stays on the TV) |

Video links are fetched by the site's own scripts inside the WebView, the same as in a browser.
The app never calls the site's link API itself.

## Remote control (player)

| Key | Action |
|---|---|
| OK / Play-Pause | Pause / resume. When "Passer l'intro" or "Épisode suivant" is on screen, OK presses it. Before the video starts, OK clicks the middle of the player |
| ◀ / ▶ | -10 s / +10 s. Hold for 30 s steps |
| ▲ | Show the progress bar |
| ▼ / Menu | Menu: quality, player, next/previous episode, reload, web player fallback |
| Next / Previous | Next / previous episode |
| Back | Dismiss the "Épisode suivant" popup, else leave the player (progress is saved) |

## Build

Requirements: JDK 17 and the Android SDK (platform 35). Android Studio bundles both.

Parser tests run against pages saved from the site: `./gradlew testDebugUnitTest`.

**With Android Studio:** open the `samatv` folder, wait for the Gradle sync, then *Build > Build APK(s)*.

**From the command line** (macOS, Homebrew):

```sh
brew install openjdk@17
brew install --cask android-commandlinetools
export JAVA_HOME="$(brew --prefix openjdk@17)/libexec/openjdk.jdk/Contents/Home"
export ANDROID_HOME="$(brew --prefix)/share/android-commandlinetools"
sdkmanager "platforms;android-35" "build-tools;35.0.0" "platform-tools"   # accept the licenses when asked
echo "sdk.dir=$ANDROID_HOME" > local.properties
gradle wrapper --gradle-version 8.11.1      # once, creates ./gradlew
./gradlew assembleRelease
```

The APK lands in `app/build/outputs/apk/release/app-release.apk`. It is signed with the debug key, which is fine for sideloading.

## Test on a phone first

The app runs on a phone too, locked to landscape. Every button and card responds to taps, and the player has touch controls:

- **Tap**: show/hide the controls bar, which has -10 s, play/pause, +10 s and Menu buttons
- **Double-tap** the left/right half: -10 s / +10 s
- **Tap while loading**: open the menu, for example to switch player
- **Back gesture**: close the menu or leave the player

To install it, enable *Developer options > USB debugging* on the phone, plug it in, then:

```sh
./gradlew installDebug          # or: adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Debug the playback WebView from Chrome on the Mac at `chrome://inspect` (debug builds only).

## Install on the TV

1. On the TV, go to *Settings > Device preferences > About* and click *Build* 7 times to enable developer mode.
2. In *Developer options*, turn on *USB debugging* / *Network debugging*.
3. Find the TV's IP address (*Settings > Network*), then from the Mac:

```sh
adb connect 192.168.1.42:5555      # accept the prompt on the TV
adb install -r app/build/outputs/apk/release/app-release.apk
```

SamaTV then shows up in the TV's app list. With Android Studio, you can also pick the TV as the run target.

Alternative without adb: put the APK on a USB stick or in Google Drive, then open it with a file manager on the TV, such as "File Commander" or "Send files to TV".

## Limitations

- The app reads the site's HTML. If Anime-Sama redesigns its pages, the parsers in `data/AnimeSamaRepository.kt` and the selectors in `player/PlayerScripts.kt` need updating.
- Each video host behaves differently. If one doesn't start, open ▼ and pick another player. The app clicks the middle of the player for hosts that wait for a click.
- No subtitle track handling. Anime-Sama's VOSTFR is burned into the video.
