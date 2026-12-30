# Mi Fitness Enhanced

Live Google Maps, alarm/timer sync, and telemetry blocking for Xiaomi wearables while keeping official Mi Fitness (`com.xiaomi.wearable`). No companion bridge app.

## Features

- **Live Google Maps:** vector map, turn arrow, live distance countdown, traffic-colored duration and ETA, and turn vibrations. Auto-opens on trip start and closes when the trip ends.
- **Route-up when still:** map stays aligned to your route below `2.2 m/s`; only the arrow follows your phone compass.
- **Auto-installed watch app:** `Maps` quick app installs and updates directly through Mi Fitness with no manual upload.
- **Alarm & timer sync:** rings the watch for firing alarms and expired timers from any clock app (toggleable in app).
- **Privacy & cleanup:** blocks Xiaomi OneTrack/ad telemetry and drops silent notifications.

## Install

Requires root and a `libxposed` API 102 framework (e.g. Vector).

1. Download `mifitness-enhanced.apk` from [Releases](https://github.com/bgwastu/mifitness-enhanced/releases) (or the latest [Actions](https://github.com/bgwastu/mifitness-enhanced/actions) artifact).
2. Enable it in your Xposed manager with scope `com.xiaomi.wearable` and `com.google.android.apps.maps`.
3. Restart Mi Fitness. The `Maps` watch app installs automatically once your wearable connects.

## Tested setup

| Component | Version |
| --- | --- |
| Phone / OS | Pixel 10a, Android 17 |
| Framework | Vector 2.2 (`libxposed` API 102) |
| Mi Fitness | `3.60.0i` |
| Wearable | Xiaomi Smart Band 10 (adaptive layout for other Vela heights) |

## License

[MIT](LICENSE)
