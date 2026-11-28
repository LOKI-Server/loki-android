# Changelog

## 0.2.0

- Never treat a missing or unreadable folder as empty. If the synced folder
  cannot be read, as when an SD card is removed or fails, the sync stops before
  changing anything. Earlier versions reported every file deleted, and other
  devices deleted their copies.
- Hold back mass deletions. When every synced file, most of a folder, or 50 or
  more files disappear at once, nothing is deleted on the server until you
  choose **Bring them back** or **Delete everywhere** on the folder card. A
  notification says so after a background sync.
- **History** on each folder card opens the folder in the LOKI dashboard, for
  earlier versions, deleted files, rolling the folder back, and ZIP downloads.
- Download whole folders from **Browse files**. A cancelled or failed folder
  download removes the partial folder.

## 0.1.0

First release of LOKI Client for Android.

- Two-way **Save sync** of server folders with directories on the device, chosen
  through the system folder picker (no broad storage permission).
- Pair with a short code approved in the LOKI dashboard, or sign in with a
  password and optional two-factor code.
- Syncs as soon as anything changes while the app is open; optional
  **Live sync in background** foreground service; otherwise every 15 minutes
  while online.
- Conflicts never lose data: the server keeps every displaced version, and files
  this device never synced are stashed rather than overwriting newer saves.
- **Browse files**: browse file shares and download files with resume and
  SHA-256 verification, using the same account sign-in.
- Warns before signing in to a plain-HTTP server address.
- Requires LOKI Server 0.6.0 or newer (shared `/auth/v1` sign-in).
