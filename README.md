# Live

A private app for Android TV and phones: free live channels, played from the broadcasters' own streams.
The source and the built APKs stay in this repository.

## Layout

| File | Role |
| --- | --- |
| `app/src/main/assets/channels.json` | Bundled snapshot of LiveXTV streams (used on first launch / offline) |
| `Channels.kt` | Loads streams from the LiveXTV API (`https://api.ppv.st/api/streams`), same source as livextv.pro, and caches them |
| `BrowseActivity.kt` | Rows of streams by sport: favourites, last watched, then live categories. Hold OK (or press long) for a favourite |
| `PlayerActivity.kt` | The one player for every channel: Media3 for direct streams, a WebView for LiveXTV embeds, with the same modern shell (banner, floating controls, channel list, favourites, sleep timer, retry, picture-in-picture) |
| `Embed.kt` | Embed source ordering, ad/navigation blocking and the injected WebView script that starts and keeps embed playback going |
| `SettingsActivity.kt` | Settings: check for updates, what's new, pictures on/off, clear recently watched |
| `Thumbs.kt` | A recent picture of each stream (poster image or a frame of the stream) |
| `Updater.kt` | Self-update from this repository's releases, and "What's new" once after an update |
| `Ui.kt` | The look, shared with Hengam and Watch |

The app reads its stream list from the same LiveXTV API that powers livextv.pro, so it stays in sync with the website.

## Releases

**A push to `main`** that changes the app builds, tests, signs and releases a new version (`Live.apk` under
Releases). The installed app offers it the next time it is opened.

**What's new:** rewrite `app/src/main/assets/whats-new.txt` with every update, one to five plain lines.
A release stops without it. People see it before the update and once after it.

## Secrets

- `LIVE_KEYSTORE_BASE64`, `LIVE_KEYSTORE_PASSWORD`: the signing key. Its original is in `~/.live` on the
  owner's Mac. Back it up: without it no installed copy can be updated.
- `LIVE_UPDATE_TOKEN`: a fine-grained token with read-only *Contents* access to this repository only. It is
  built into the app so that it can read the releases, so don't pass the APK on: whoever has it can read
  this repository. When the token expires, set a new one, run the build again and install that APK by hand.
