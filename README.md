# icam 1.0.0

A standalone Android camera app inspired by the iPhone 18 Pro Camera layout Amir shared. The interface uses original vector shapes and does not include the reference screenshots, Apple assets, or Apple camera processing. Package `app.icam.camera`. Requires Android 8.0 or newer and a camera.

## Download

When the release is published, download the signed **`icam.apk`** from **Assets** on the [latest GitHub release](https://github.com/SilentC0bra/icam/releases/latest). Use this installer, not the source archive or `icam-unsigned.apk`.

## Open source

icam's original source code is open source under the [MIT License](LICENSE). Third-party components, including the Gradle Wrapper and Android libraries, keep their own licenses.

## Camera behavior

- Photo mode uses the highest compatible CameraX capture resolution in Native framing, with slow high-resolution streams allowed. The default Original setting keeps the camera's full output dimensions and JPEG bytes; the JPEG encoder is set to quality 100. You can also choose 4:3, square, or 16:9 framing; these may crop the native stream. Optional styles apply a new JPEG encoding without resizing. If a style cannot fit in memory at full size, the app saves the original and tells you. Live filter preview requires Android 12 or newer; the saved style also works on older devices.
- Video requests UHD, FHD, HD, then SD according to public capabilities and the usable preview + recording combination. Recording can run without audio when microphone permission is declined.
- Tap to focus; hold to lock focus/exposure where supported. Drag the adjacent sun for exposure compensation. Available zoom steps and front/back switching are based on the camera hardware. The dot menu holds timer, exposure, grid, format, aspect, and styles. Portrait only appears for a lens where the Android device exposes a CameraX Bokeh extension.
- Captures save to `DCIM/icam` and `Movies/icam`; the recent-captures viewer can also share them. Android 8 and 9 need storage permission to save directly to the system gallery; otherwise files stay in the app and can be shared from its viewer. The app has no Internet permission.
- No Apple-only features or processing: Siri, Live Photos, iPhone Night Mode, Apple imaging or variable aperture. There is no promise of stock Android Camera quality parity: Android phones may reserve full megapixel modes, HDR stacking, and proprietary processing for the manufacturer's camera app.

## Build and sign on your own PC

1. Open this folder in Android Studio. Install Android SDK 36 and use JDK 17. Wait for Gradle sync.
2. Choose **Build > Generate Signed Bundle / APK > APK**. Select the `app` module and **Create new...** to make a fresh keystore for icam. Create/store the passwords locally. Do not send or commit the keystore or its passwords. Keep a secure backup in a location you control. For future versions, select this same keystore/alias and keep the same package name.
3. Select the `release` variant and finish. Rename the generated APK `icam.apk`, then use the signed file to install. An unsigned APK will not install.

The official instructions are at https://developer.android.com/studio/publish/app-signing. The command-line build is `./gradlew :app:assembleRelease` (Windows: `gradlew.bat :app:assembleRelease`). For an already-built unsigned release APK, use `apksigner` and your own local Android Build Tools, or regenerate and sign from the project in Android Studio. Example with Android Build Tools on PATH:

```sh
zipalign -P 16 -f 4 icam-unsigned.apk icam-aligned.apk
apksigner sign --ks /path/to/your/icam-keystore.jks --ks-key-alias icam --out icam.apk icam-aligned.apk
apksigner verify --verbose --print-certs icam.apk
```

The signing command prompts for passwords in your terminal. Do not put them in a command or build file.

## Private release process for this repository

The verified Android release input is `icam-unsigned.apk`. The manual `Sign icam APK` workflow accepts its SHA-256 and the pinned release certificate SHA-256. It verifies both before it makes the installable `icam.apk` available as the private run's artifact. No signing keys, passwords, tokens, or reference screenshots belong in this repository. Do not remove or replace the two encrypted signing secrets without a separate recovery plan: future Android updates must use the same release signing certificate.

The public fingerprint used by the first release is recorded in `icam-release-certificate.sha256`. Before signing an update, compare the release certificate against that fingerprint and increment `versionCode` in the Android project. A `icam` repository access token can expire without affecting the signing certificate; do not replace the signing secrets when renewing access.
