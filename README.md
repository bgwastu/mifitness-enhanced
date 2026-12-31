# Mi Fitness Enhanced

Xposed module for Mi Fitness (`com.xiaomi.wearable`). Adds Google Maps navigation, alarm/timer sync, and telemetry blocking with no companion app.

<p>
  <img src="docs/band-nav.gif" height="300" alt="Watch navigation running in dark and light mode" />
  &nbsp;&nbsp;
  <img src="docs/app.png" height="240" alt="App status dark and light preview" />
</p>

## Features

- Live Google Maps navigation with vector map, turn arrow, countdown, ETA, traffic colors, and single buzz alerts.
- Follows GPS heading when moving, route-up when stopped. Auto-opens and closes with the trip.
- Bundles and auto-installs the `Maps` quick app through Mi Fitness.
- Syncs firing alarms and timers from any clock app (toggleable).
- Blocks Xiaomi OneTrack/ad telemetry and drops silent notifications.

## Install

Needs root and a `libxposed` API 102 framework (e.g. Vector).

1. Download `mifitness-enhanced.apk` from [Releases](https://github.com/bgwastu/mifitness-enhanced/releases) or [Actions](https://github.com/bgwastu/mifitness-enhanced/actions).
2. Enable it with scope `com.xiaomi.wearable` and `com.google.android.apps.maps`.
3. Restart Mi Fitness. `Maps` installs when your wearable connects.

## Tested on

- Pixel 10a (Android 17), Vector 2.2 (`libxposed` API 102)
- Mi Fitness `3.60.0i`, Xiaomi Smart Band 10

## License

[MIT](LICENSE)
