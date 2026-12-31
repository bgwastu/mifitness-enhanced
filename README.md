# Mi Fitness Enhanced

Xposed module for Mi Fitness (`com.xiaomi.wearable`). Syncs phone alarms and timers to your band, blocks telemetry, and drops silent notifications.

## Features

- Syncs firing alarms and timers from any clock app (toggleable).
- Blocks Xiaomi OneTrack and ad telemetry.
- Keeps silent notifications off your band.

Google Maps navigation moved to its own project, MapsBand. The last build with maps in it is commit `d2b9192`.

## Install

Needs root and a `libxposed` API 102 framework (e.g. Vector).

1. Download `mifitness-enhanced.apk` from [Releases](https://github.com/bgwastu/mifitness-enhanced/releases) or [Actions](https://github.com/bgwastu/mifitness-enhanced/actions).
2. Enable it with scope `com.xiaomi.wearable`.
3. Restart Mi Fitness.

## Tested on

- Pixel 10a (Android 17), Vector 2.2 (`libxposed` API 102)
- Mi Fitness `3.60.0i`, Xiaomi Smart Band 10

## License

[MIT](LICENSE)
