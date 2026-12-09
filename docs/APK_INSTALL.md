# Android APK Installation

## Outputs

| APK | Path | Installable |
|---|---|---|
| Debug | `app/build/outputs/apk/debug/app-debug.apk` | yes (debug-signed) |
| Release, keystore configured | `app/build/outputs/apk/release/app-release.apk` | yes |
| Release, no keystore | `app/build/outputs/apk/release/app-release-unsigned.apk` | no — sign first |

Each build script writes `<apk>.sha256`. Verify manually:

```bash
powershell -Command "Get-FileHash -Algorithm SHA256 app\build\outputs\apk\debug\app-debug.apk"
```

## Requirements

* Android 7.0 (API 24) or newer; targets API 35. Universal APK (pure JVM/Kotlin, no native
  libraries), so no ABI split is needed for arm64-v8a, armeabi-v7a or x86_64.
* Landscape display; layout is responsive (tested only on the Compose layout, not on a physical controller).
* Permissions: INTERNET, ACCESS_NETWORK_STATE, ACCESS_WIFI_STATE (no runtime prompts).

## Install with adb

1. On the controller: Settings → About → tap *Build number* 7× → Developer options → enable **USB debugging**.
2. Connect USB, accept the RSA fingerprint prompt.
3. Install:

```bash
powershell -ExecutionPolicy Bypass -File scripts/install_apk.ps1 -Launch
```

or directly:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Install with Android Studio

Open the `SkyWatch360` folder, wait for Gradle sync, select the device, press **Run**.

## Release signing

Create a keystore once (keep it out of source control):

```bash
keytool -genkeypair -v -keystore skywatch-release.jks -alias skywatch -keyalg RSA -keysize 4096 -validity 9125
```

Provide it via environment variables (CI) or `local.properties` (developer machine):

```
skywatch.keystore=C:\\keys\\skywatch-release.jks
skywatch.keystorePassword=...
skywatch.keyAlias=skywatch
skywatch.keyPassword=...
```

Then run `scripts\build_release_apk.ps1`. Alternatively sign the unsigned APK:

```bash
apksigner sign --ks skywatch-release.jks --out app-release.apk app-release-unsigned.apk
```

## Troubleshooting

| Problem | Fix |
|---|---|
| `adb devices` empty | install the controller vendor's USB driver; try another cable/port; `adb kill-server` |
| `unauthorized` | revoke USB debugging authorisations on the device and reconnect |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | an APK with a different signature is installed: `adb uninstall com.skywatch360.gcs` (deletes app settings) |
| `INSTALL_FAILED_OLDER_SDK` | device below Android 7.0 |
| `INSTALL_PARSE_FAILED_NO_CERTIFICATES` | you tried the unsigned release APK |
| Vendor blocks sideloading | enable "Install unknown apps" or use the vendor's MDM/kiosk tooling |
| No telemetry on device | firewall on the PC, wrong profile, or the controller's own GCS app holds UDP 14550 — close it |
