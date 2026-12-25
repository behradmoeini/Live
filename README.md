# Live

A private app for Android TV and phones: free live channels, played from the broadcasters' own streams.
The source and the built APKs stay in this repository.

## Layout

| File | Role |
| --- | --- |
| `app/src/main/assets/channels.json` | The channels: name, colour, stream addresses (the first, then spares) |
| `BrowseActivity.kt` | Rows of channels: favourites, last watched, then the groups. Hold OK (or press long) for a favourite |
| `PlayerActivity.kt` | The player (Media3): Up/Down or a swipe changes the channel, Left opens the list; spare streams, retries, sleep timer, picture-in-picture |
| `SettingsActivity.kt` | Settings: check for updates, what's new, pictures on/off, clear recently watched |
| `Thumbs.kt` | A recent picture of each channel, one frame of its own stream |
| `Updater.kt` | Self-update from this repository's releases, and "What's new" once after an update |
| `Ui.kt` | The look, shared with Hengam and Watch |

Only channels their broadcaster offers free of charge belong in `channels.json`. Check every quality of a
new address, not only the first playlist: many old addresses still answer but have no video behind them.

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
