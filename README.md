# icam 6.0.0

A standalone Android camera app inspired by the iPhone 18 Pro Camera layout. The interface uses original vector shapes and does not include the reference screenshots, Apple assets, or Apple camera processing. Package `app.icam.camera`. Requires Android 8.0 or newer and a camera.

## Download

Download the signed **`icam.apk`** from **Assets** on the [icam 6.0.0 release page](https://github.com/SilentC0bra/icam/releases/tag/v6.0.0). Use this APK, not a source archive or `icam-unsigned.apk`. If you already have icam, install the update without uninstalling first.

The release page has the release notes and the source archive for this exact version. To build this exact source, use the `v6.0.0` tag.

## What's new in 6.0.0

- In upright 16:9, the Photo zoom bar now sits at the same height above the shutter as the Portrait zoom bar. Other aspect ratios are unchanged.
- The expanded zoom dial labels every supported whole step from 1× to 10×. The thin horizontal divider in Photo is gone, and the compact zoom presets are unchanged.
- In Liquid Glass, the zoom bar, mode picker and side buttons use a soft live blur with thin reflective edges. The mode picker and zoom arc settle with a light spring. The preview briefly softens when switching modes, and the zoom bar fades in and out.

## Open source

icam's original source code is open source under the [MIT License](LICENSE). Third-party components, including the Gradle Wrapper and Android libraries, keep their own licenses. The bundled MediaPipe portrait model has a separate [Apache 2.0 license](app/src/main/assets/portrait/LICENSE-Apache-2.0.txt) and [attribution notice](app/src/main/assets/portrait/NOTICE.txt).

## Camera behavior

- Photo mode uses the highest compatible CameraX capture resolution in Native framing, with slow high-resolution streams allowed. The default Original setting keeps the camera's full output dimensions and JPEG bytes; the JPEG encoder is set to quality 100. You can also choose 4:3, square, or 16:9 framing; these may crop the native stream. Optional styles apply a new JPEG encoding without resizing. If a style cannot fit in memory at full size, the app saves the original and tells you. Live filter preview requires Android 12 or newer; the saved style also works on older devices.
- Hold the Photo shutter to capture a burst. The counter tracks saved photos. Release to stop requesting more frames (an in-flight exposure may still finish), or keep holding until the 20-photo limit. Speed depends on the camera and selected settings. A regular tap still takes one photo or follows the timer.
- Each burst appears as one cover with a count in icam’s Recent captures. Open the cover; swipe or use the navigation buttons. Select any photos you want to retain, then confirm Keep selected to delete the others, or choose Keep all. To remove a whole group, open its review and confirm Delete burst; other captures are left alone. Select exactly two photos to compare them at the same zoom and position without changing either photo. Burst originals stay inside icam rather than appearing as separate photos in the system gallery. Share individual burst photos from the review screen; export anything important before uninstalling.
- In Video, choose a supported resolution in the quality controls. Selecting 60 fps goes straight to native 60 when the active camera and configuration negotiate it. Otherwise, choose the available camera rate or make a separate 60 fps file by repeating the captured frames. The 60 fps copy does not make movement smoother. The original saves first and stays intact, including if the copy fails. A working encoder at the selected size and free storage are required. Recording can run without audio when microphone permission is declined.
- Photo and Video both offer **16:9 landscape · Phone upright** in Aspect. The app shows a wide crop with the phone upright and writes a landscape image or video, without stretching the scene. Framing keeps the shutter, zoom and mode controls outside the viewfinder. Pro RAW, Documents and Panorama keep their own fixed framing.
- In 4:3, the Photo and Portrait zoom presets are at the same height. The expanded zoom dial and readout sit together above the shutter.
- Tap to focus. In Photo or Portrait, hold to lock focus and metered exposure on supported cameras, then tap the preview or the AE/AF LOCK badge to unlock. Drag the adjacent sun for exposure compensation. The zoom pill fits the available buttons. Tap a preset to jump to it. Briefly hold or drag horizontally from anywhere in the pill to open the curved dial at the current zoom, even from another preset. Slide left to zoom in or right to zoom out. The zoom stays where you lift your finger. The range depends on the lens and mode. To disable vibration at zoom marks, open the dot menu, choose Zoom and uncheck Zoom mark vibration. The bottom mode strip follows horizontal drags and settles on the chosen mode. The dot menu holds timer, exposure, grid, aspect and styles. Turn on Level in the dot menu for a horizon indicator that works with or without the grid. It requires a motion sensor and hides when the phone is nearly flat.
- Portrait runs a bundled person model and shows the captured photo with an Off to 100% background blur adjustment before saving. It keeps the original image dimensions. If it cannot separate a person and the background, it offers to save with blur off. On cameras that expose the public bokeh extension, the mode also offers the phone's fixed-strength effect.
- In DOCS, photograph a page and drag the four handles onto its corners. Add the corrected page, then either add more (up to 12) or choose Export PDF and pick where to save. Perspective correction and PDF creation run on-device without Internet.
- Pro offers ISO, shutter speed, white balance, focus and RAW + JPEG according to the camera's capabilities. Turn on Peaking to mark high-contrast edges while using manual focus. The marks are preview-only. Save and load one Pro preset per camera. Night requires the public low-light extension. Panorama combines overlapping images taken while turning the phone upright.
- Settings changes in-app text and controls to English, French or Arabic (with right-to-left layout) and selects Black, White, Gray or Liquid Glass. It also holds zoom vibration, grid, horizon level and the option to remember the last mode and aspect. Press and hold the launcher icon for Video, Portrait or Documents if your launcher supports shortcuts.
- Ordinary photos and videos save to `DCIM/icam` and `Movies/icam`; the recent-captures viewer can also share them and delete one selected icam photo after confirmation. Android 8 and 9 need storage permission to save directly to the system gallery; otherwise files stay in the app and can be shared from its viewer. For photos, the share menu can send a separate JPEG without location or other source metadata. It preserves the pixel data and orientation and does not include the original RAW file. The app has no Internet permission.
- No Apple-only features or processing: Siri, Live Photos, iPhone Night Mode, Apple imaging or variable aperture. There is no promise of stock Android Camera quality parity: Android phones may reserve full megapixel modes, HDR stacking, and proprietary processing for the manufacturer's camera app.

## Build and sign on your own PC

1. Open this folder in Android Studio. Install Android SDK 36, Build Tools 35.0.0 and use JDK 17. Wait for Gradle sync.
2. Choose **Build > Generate Signed Bundle / APK > APK**. Select the `app` module and use your existing keystore if you are building an update. Create a fresh key only for a separate install that will not update the distributed icam APK. Store the passwords locally. Do not send or commit the keystore or its passwords. Keep a secure backup in a location you control. For future versions, select this same keystore/alias and keep the same package name.
3. Select the `release` variant and finish. Rename the generated APK `icam.apk`, then use the signed file to install. An unsigned APK will not install.

The official instructions are at https://developer.android.com/studio/publish/app-signing. The command-line build is `./gradlew :app:assembleRelease` (Windows: `gradlew.bat :app:assembleRelease`). For an already-built unsigned release APK, use `apksigner` and your own local Android Build Tools, or regenerate and sign from the project in Android Studio. Example with Android Build Tools on PATH:

```sh
zipalign -P 16 -f 4 app/build/outputs/apk/release/app-release-unsigned.apk icam-aligned.apk
apksigner sign --ks /path/to/your/icam-keystore.jks --ks-key-alias icam --out icam.apk icam-aligned.apk
apksigner verify --verbose --print-certs icam.apk
```

The signing command prompts for passwords in your terminal. Do not put them in a command or build file.

## Signing updates

The root `icam-unsigned.apk` is a historical signing input, not an installer or a current release build. An update to the distributed APK must keep its package name and use the same signing certificate, recorded in `icam-release-certificate.sha256`. Never commit a signing key or password. The release-signing workflow does not run in this public repository.
