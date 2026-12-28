# Build Hex Melior yourself

Hex Melior is an unofficial fork of Hex by Anomaly (MIT). These instructions build the
Android app only. The app's own description is in `README.md`; licences are in
`LICENSE` and `THIRD_PARTY_NOTICES.md`.

## Requirements

- JDK 17 or newer (verified on JDK 21)
- Android SDK with platform 36 and build-tools 36.0.0
- Android NDK 27.2.12479018
- CMake 3.22.1 (AGP installs it into the SDK, or point CMake at a private install as below)

Point Gradle at your SDK — and, if your SDK is read-only or shared, at a CMake 3.22.1
install outside it — with an untracked `android/local.properties` (never commit it):

```properties
sdk.dir=/path/to/android-sdk
cmake.dir=/path/to/cmake/3.22.1
```

The first build downloads Gradle dependencies, CMake-fetched native sources
(`whisper.cpp` and `anomalyco/transcribe.cpp`, pinned by hash) and the bundled
Whisper Tiny model (SHA-256 checked). Thereafter the build works from the local caches.

## Debug build, tests and lint (no signing key needed)

From the repository root:

```sh
cd android
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

`assembleDebug` uses the standard automatic debug key, for development only. Install with

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell ime enable app.hexmelior/ly.anoma.hex.keyboard.HexKeyboard
adb shell ime set app.hexmelior/ly.anoma.hex.keyboard.HexKeyboard
```

Then grant the microphone permission in Android Settings and choose **Hex** as the keyboard.
The application ID is `app.hexmelior`; the Kotlin namespace stays `ly.anoma.hex`.

## Release build (your own key; never the debug key)

Create your own keystore **outside** this repository, keep it backed up, and supply it in
one of two ways:

1. Environment variables:

   ```sh
   export HEX_ANDROID_KEYSTORE_FILE=/path/outside/this/repo/upload-keystore.jks
   export HEX_ANDROID_KEYSTORE_PASSWORD='...'
   export HEX_ANDROID_KEY_ALIAS='...'
   export HEX_ANDROID_KEY_PASSWORD='...'
   ```

2. Or a properties file outside the repository — by default
   `~/.config/hex-android/keystore.properties`, or the path in
   `HEX_ANDROID_KEYSTORE_PROPERTIES` — containing `storeFile` (relative to that
   file, or absolute), `storePassword`, `keyAlias` and `keyPassword`.

```sh
cd android
./gradlew :app:assembleRelease
./gradlew :app:lint
```

If any of the four values is missing, the keystore file is not found, or either the
keystore or the properties file lies inside the repository, the release build stops
with a message saying what is wrong. There is no fallback to the debug key. The
release build is not debuggable; code shrinking is left off.

Changing the signing key means existing installs cannot update over the old signature:
uninstall first, then install the new APK (app data is not backed up).
