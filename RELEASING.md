# Releasing a new version

Pushing a version tag builds, tests and publishes the app as a GitHub release ([`.github/workflows/release.yml`](.github/workflows/release.yml)):

```sh
git tag v0.3.0
git push origin v0.3.0
```

A few minutes later, the installed apps show "Mise à jour 0.3.0" on their home screen.

## When Anime-Sama moves and the app doesn't follow

The app finds the new address on its own when the old one redirects to it, shows a "we're moving to…" page, or when the status page [anime-sama.pw](https://anime-sama.pw) lists it. If none of that works, put the new address in [`site.txt`](site.txt) and push it to `main`. Installed apps read that file when they can't find the site, so no new version is needed.

## Signing key

Android only installs an update over an app signed with the same key. The workflow signs with the key stored in these repository secrets:

| Secret | Value |
|---|---|
| `SAMATV_KEYSTORE_BASE64` | the keystore file, base64-encoded |
| `SAMATV_KEYSTORE_PASSWORD` | keystore password |
| `SAMATV_KEY_ALIAS` | key alias |
| `SAMATV_KEY_PASSWORD` | key password |

Keep a copy of that keystore. A version signed with another key won't install over the current one.

Local builds (`./gradlew assembleRelease`) are signed with the machine's Android debug key (`~/.android/debug.keystore`).
