# Zuse Android app

A plain WebView wrapper (no Gradle, no AndroidX) around
https://horila.github.io/zuse-care-log/zuse-care-log.html, plus a `window.ZuseNative`
bridge for exact-alarm reminders (alarm-stream sound, so they ring on silent), notifications,
Downloads, sharing, and `WalkService`: a location foreground service that keeps a walk going
and auto-ends it at home with the app closed. `SyncJob` syncs with the sheet about every 30 min
with the app closed, by running the page's own sync in a hidden WebView. `QuickWidget` is a
home-screen Wee Wee / Poop widget for Zuse and Reggie (two rows); taps queue natively (`QuickLog`) and a one-off `SyncJob` logs
and syncs them.
Package `io.github.horila.twa`, so it installs over the old PWABuilder app.

## Build and install from h (the home server) — the normal way since 2026-12-08

    bash android/build.sh            # builds AND signs: android/out/zuse-care-log.apk
    android/install.sh               # puts it on the S22/S24 over Wireless debugging (see the script's header)

On h the script uses the data-drive SDK/JDK and sources `/mnt/storage/secrets/zuse-care-log/signing.env`
(keystore `zuse-release.keystore`, alias `my-key-alias`, password files `ks.pass` / `key.pass`, all mode 600,
copied from the laptop's PWABuilder "Zuse - Google Play package"; cert SHA-256 `7F:3F:6C:A8:...:6B:EA:4C`).
Backup: `/mnt/storage/backups/zuse-care-log/`. Never commit or print them. The laptop is no longer needed.

## Build on Windows (old way)

From Git Bash, anywhere:

    bash android/build.sh

Needs Android Studio's JBR (`C:/Program Files/Android/Android Studio/jbr`) and the SDK at
`%LOCALAPPDATA%/Android/Sdk` with `platforms/android-36` and `build-tools/35.0.0`.
Output: `android/out/zuse-care-log-unsigned-aligned.apk`.

## Sign with the real key

Set these and run the build again; it writes and verifies `android/out/zuse-care-log.apk`.
Passwords are read from the environment by apksigner, never put on the command line.

    export ZUSE_KS="$HOME/Downloads/<your keystore>"
    export ZUSE_KEY_ALIAS="<alias>"
    read -s ZUSE_KS_PASS; export ZUSE_KS_PASS
    read -s ZUSE_KEY_PASS; export ZUSE_KEY_PASS
    bash android/build.sh

It must be the same key that signed the installed app, or Android refuses the update.
If the installed app came from the Play Store, it is signed by Google's app-signing key,
not your upload key: sideloading over it will fail; upload this build to Play instead.

## Versions

Bump `--version-code` (and `--version-name`) in `build.sh` on every release you install.
Android refuses a lower versionCode than the installed one. Current: versionCode 11, "3.8"
(3.8: clear widget buttons with a thin outline, so the wallpaper shows; 3.7 only drops the microphone permission the removed Pet cam card used; phones on 3.6 work the same). `version()` in
`MainActivity.java` returns the same name; keep them together.

## Your data

WebView storage is separate from Chrome's. The new app starts empty. Before installing:
open the old app, use **Download backup (JSON)**, then restore that file in the new app.
