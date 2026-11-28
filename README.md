# LOKI Client for Android

Keeps folders on an Android device — emulator saves on an AYN Thor, Retroid, or
phone — in step with a [LOKI](https://github.com/LOKI-Server/LOKI) server's
**Save sync**. Every earlier version stays on your server, so a bad save or a
clash between devices can always be undone from the LOKI dashboard.

Kotlin with Jetpack Compose (Material 3). The app talks to LOKI's documented
`/sync/v1` and read-only `/files/v1` HTTP APIs using the platform's HTTP client and JSON.

## Using it

1. In the LOKI dashboard, the owner grants **Save sync** to you.
2. Open the app, enter your server address, and choose **Pair with a code**.
   Approve the code in the dashboard under **Account → Devices → Pair a device** (or
   sign in with a password instead).
3. For each server folder, choose **Choose a folder on this device** and pick
   the local directory, for example `RetroArch/saves`.

While the app is open it syncs as soon as anything changes. It holds one
request open to the server, which answers the moment another device changes a
folder, and checks the mapped directories every few seconds for saves that
have stopped changing. Turn on **Live sync in background** (in the menu) to
keep doing that after the app closes. It runs as a foreground service with a
notification, which you can turn off from the notification. Otherwise the
app syncs every 15 minutes in the background while online (WorkManager).

## Browse shared files

Open the app's **⋮ menu → Browse files…** to browse file-server shares in a native
popup. This menu is available on the connection screen and the Save sync screen.
The popup uses your saved LOKI account automatically, including code-paired
sessions. There is no second file-access sign-in. Signing in from the popup when
not connected also connects the main app; passwords are not saved. Existing
standalone file credentials migrate when no main account is saved. Share
permissions still apply, and Save sync access is not required to browse files.

Tap a share or folder to open it. Use **Up**, **Refresh**, and **Previous / Next**
to navigate. Tap **Download** on a file and choose where to save it using Android's
system document picker; no broad storage permission is needed. **Download** on a
folder asks for a place and creates the folder there, with all its subfolders
and files. If a folder download fails or is cancelled, the partly downloaded
folder is removed. Folder downloads need LOKI Server 0.11 or newer.

Files download to app-private cache, are checked against the server's SHA-256,
then copied to the chosen destination. Cancelling or closing the popup preserves
the partial cache file; choose that file again to resume. A full response to a
resume request replaces the partial rather than appending. Downloads are separate
from sync mappings and never upload changes. **Account settings** opens the server account page. Pair, rename, and sign out
devices under **Account → Devices**. Signing out of the app signs out both
features. The server must support LOKI 0.6.0's shared `/auth/v1` login.

## How syncing works

The engine (`sync/SyncEngine.kt`) runs in three steps:

- **Scan.** Only files whose size or modification time changed are hashed
  (SHA-256). Files changed in the last 3 seconds are left for the next pass,
  since emulators write saves in bursts.
- **Pull.** The server's change feed is applied. Downloads go to the app cache,
  are checked against their hash, and only then replace the local file.
- **Push.** New content is uploaded, then committed against the version this
  device last saw.
  - When both sides changed a file this device has synced before, the device's
    edit wins. The server keeps the other version as a conflict you can restore.
  - A file this device has never synced is *stashed* instead, so a stale
    directory can never replace newer saves.

### When files go missing

A sync never mistakes a missing or unreadable folder for an empty one. If the
local folder cannot be read (for example, the SD card is out or failed), the
sync stops before changing anything.

If many synced files disappear at once, the app does not delete them on the
server or other devices. This applies when every synced file is gone, when more
than half the folder (at least five files) is gone, or when 50 or more files are
gone. The folder card shows how many are missing, and a notification says so
after a background sync. Choose:

- **Bring them back** to download them again.
- **Delete everywhere** if you removed them on purpose.

Deleted files stay in the server's history either way. **History** on a folder
card opens it in the LOKI dashboard, where you can restore single files, show
deleted files, **Roll back** the whole folder to an earlier time, or download
it as a ZIP.

Local folders are reached through the Storage Access Framework, so no broad
storage permission is needed. Account details and the per-folder index live in
app-private storage.

## Building

Requires the Android SDK (API 36) and a JDK 17 or newer.

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/`.

For a signed release APK, put a `keystore.properties` next to `settings.gradle.kts`
(it and `*.jks` are gitignored):

```properties
storeFile=loki-release.jks
storePassword=…
keyAlias=loki
keyPassword=…
```

then run `./gradlew assembleRelease`; the APK is
`app/build/outputs/apk/release/app-release.apk`. Without that file the release
build is unsigned. Keep the keystore backed up: updates install over an existing
copy only when signed with the same key. Raise `versionCode` for every release. During development, an
emulator can reach a LOKI server on the host with `adb reverse tcp:7070 tcp:7070`
and the address `http://127.0.0.1:7070`.

Run the local HTTP transfer tests and Android lint checks with:

```bash
./gradlew testDebugUnitTest lintDebug
```

The tests cover browsing, encoded Unicode paths, resume, full responses to range
requests, invalid ranges, interrupted downloads, SHA-256 failures, cancellation,
empty files, and credential errors.

## License

MIT © Aspenini. See [LICENSE](LICENSE).
