# MaXMB on Android

MaXMB runs on Android phones, tablets and Android TV / TV boxes (Android 7.0 and
newer). It's the same system as on Windows: the same menus, themes, music,
photo and video players, users and trophies, built from the same source with
Tauri's Android support.

## Installing

Get the APK from **Releases** (or from the **Android** workflow's artifacts in
the Actions tab) and open it on the device (allow installing from that source
when Android asks).

On the first start MaXMB asks for **access to all files**:

- **Allowed:** the content folder is `MaXMB` at the top of the device's storage
  (`/storage/emulated/0/MaXMB`). Put your games, music, photos and videos in its
  `Games`, `Music`, `Photos` and `Videos` folders from a computer (USB) or any
  file manager, and add folders from anywhere on the storage as sources.
- **Not allowed:** the content folder is MaXMB's own app folder,
  `Android/data/com.maxibono.maxmb/files/content`. It can be allowed later in
  Android's Settings > Apps > MaXMB (MaXMB then starts again with the new folder).

## Controls

| | Touch | Controller | TV remote / keyboard |
|---|---|---|---|
| Move | Drag across the XMB (sideways: categories, up / down: items) | D-pad / left stick | Arrows |
| ✕ Enter | Tap an item | ✕ / A | OK / Enter |
| ○ Back | Android's Back (gesture or button) | ○ / B | Back / Esc |
| △ Options | Long press an item | △ / Y | T |

Controllers (DualShock 4, DualSense, Xbox and other Android controllers)
are read the same way as on Windows, through the web view's Gamepad support.
With a controller the on-screen keyboard is used for text; with touch,
Android's own keyboard.

## Games: your installed apps

The Game column shows the device's installed games: each gets a folder in
`Games` (with a `game.json` whose launch is `android-app://<package>`, and the
app's icon), like any other game, so they can be given art, a background,
music and a console in Game Settings like on Windows. Choosing one starts the
app; coming back to MaXMB brings the menus back.

**Settings > Game Settings > Android Apps** chooses what's put in:
**Games Only** (the apps Android lists as games, the default), **All Apps**
(every app that can be started: emulators, streaming apps...) or **Off**.
A game folder deleted from the game's △ menu isn't put back; an uninstalled
app's folder is taken away.

Any game folder can also start an app or open an address by hand: set its
`launch` in `game.json` to `android-app://<package name>` or to an address.

## What's different from Windows

These parts depend on Windows and aren't in the Android version:

- **Internet Browser:** opens the device's own browser (no LibreWolf).
- **Trophy pop-ups over games** and **store sign-in windows** (Epic, GOG):
  Android doesn't let an app draw over another one or open a second window.
- **FFmpeg:** not included. Music, photos and videos play with what Android's
  web view plays itself (MP3, AAC / M4A, FLAC, Ogg, Opus, WAV, MP4 / H.264,
  WebM, and HEVC on most devices); files that would need converting first
  (the Pre-Load options) can't be converted there.
- **Start at Windows Startup**, **Windowed mode and Resolution**, **Close
  System key**, **PS3 games through RPCS3**, Windows shortcuts (`.exe`,
  `.lnk`): Windows only.

## Building it yourself

Needs Node.js, Rust (with the Android targets), a JDK (17 or newer) and the
Android SDK with NDK 27:

```sh
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
export ANDROID_HOME=/path/to/Android/Sdk
export NDK_HOME=$ANDROID_HOME/ndk/27.0.12077973
npm install
npx tauri android build --apk                 # release APK (all ABIs)
npx tauri android dev                          # run on a connected device / emulator
```

The APK is in `src-tauri/gen/android/app/build/outputs/apk/`.

**Signing:** put a `keystore.properties` in `src-tauri/gen/android/app/`:

```properties
storeFile=/path/to/maxmb.jks
storePassword=...
keyAlias=...
keyPassword=...
```

Without it the release APK is signed with Android's debug key (fine for your
own devices). The GitHub workflow (`.github/workflows/android.yml`) takes the
same values from repository secrets.

The Android-specific code is in `src-tauri/src/android.rs` (Rust) and
`src-tauri/gen/android/app/src/main/java/com/maxibono/maxmb/` (`MainActivity.kt`:
storage access, full screen, Back; `MaxmbPlugin.kt`: the installed apps,
starting them, the file pickers).
