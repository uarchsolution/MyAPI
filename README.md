# MyAPI

Local HTTP API bridge for Termux on Android.

**Package:** `com.myapi.bridge`  
**Server:** `127.0.0.1:8765` only  
**Auth:** Header `X-MyAPI-Token: <token>` (shown in app)

## Features

- Battery, device, storage, memory, sensors, WiFi info
- Clipboard get/set (via short transparent activity)
- Camera info + silent photo to `/sdcard/Download/`
- Foreground service + optional boot start
- No SMS, contacts, call log, phone or location permissions

## Download

See [Releases](https://github.com/uarchsolution/MyAPI/releases) for `MyAPI-v1.0.apk`.

## Termux client

See the `myapi` Python script in the release notes / conversation.

## Build

GitHub Actions builds a debug-signed APK on every push to `main` and attaches it to the `v1.0` release.
