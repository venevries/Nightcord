# Night Vision

An Android app that turns your phone screen into a night-vision style viewer. It brightens the live camera image; it does not use the flashlight.

**Status:** version 1.0. The APK builds and passes signature verification, and the image processing was tested on a simulated dark scene. It has not yet been tested on a real phone.

## Features

- Green, white, amber and colour views
- Sliders for amplification, brightness, contrast, exposure, shadow boost, noise reduction, grain and zoom
- Manual ISO and shutter speed on phones that support it
- Optional round goggle mask
- Snapshots
- Settings are remembered between sessions

## Requirements

- Android 7.0 or newer
- A camera

## Install

1. Copy `NightVision.apk` to your phone and open it.
2. If asked, allow your browser or file manager to install unknown apps.
3. Open **Night Vision** and tap **Allow camera**.

This APK is not from a Google-verified developer, so some phones may block or warn about it. See [Android developer verification](https://developer.android.com/developer-verification).

## Use

- Tap the picture to hide or show the controls.
- Hold the phone still in very low light.
- If the image is speckled, raise **Noise reduction**.
- If it looks washed out, lower **Amplification**.
- **Reset** restores the default slider values.

Snapshots are saved to `Pictures/NightVision` on Android 10 and newer. On older versions they go to the app's own folder, and a message shows the path.

## Privacy

The only permission is the camera. The app has no internet access, and nothing is saved unless you tap **Snapshot**.

## Limitations

- It can only amplify existing light. In total darkness the screen stays dark.
- It is not infrared or thermal imaging.
- Moving objects may leave faint trails when noise reduction is high.
- Do not rely on it for driving or other safety-critical use.

## Build from source

Tested on Ubuntu 24.04:

```sh
sudo apt-get install openjdk-21-jdk-headless aapt apksigner zipalign dalvik-exchange android-sdk-platform-23
sh build.sh
```

The result is `out/NightVision.apk`.

The source zip does not include a signing key, so the build creates a new `release.keystore`. An APK signed with a different key cannot update an installed copy; uninstall the old app first.

## Project layout

| Path | Contents |
| --- | --- |
| `AndroidManifest.xml` | App settings and permission |
| `src/.../MainActivity.java` | Screen, controls, permission and snapshots |
| `src/.../CameraController.java` | Camera and exposure |
| `src/.../NightRenderer.java` | OpenGL drawing |
| `src/.../Shaders.java` | Image enhancement |
| `res/drawable/icon.png` | App icon |
| `build.sh` | Build script |
