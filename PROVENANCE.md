# Code Provenance and Licensing

This document records code provenance for planning purposes and is not legal advice or a license grant.

This repository (`doudar/grupetto`) is a fork of [`selalipop/grupetto`](https://github.com/selalipop/grupetto). Neither repository currently declares a repository-wide license.

Because code from `selalipop/grupetto` was published without a license file, all rights in those inherited files remain reserved by their upstream author(s) unless and until an explicit license grant is provided. Post-fork modifications to inherited files are derivative works; they do not change the upstream rights status of those files.

Post-fork origin does not by itself make a directory extractable as an independently licensed module: any inherited types or utilities a module depends on must first be licensed by their copyright holder(s) or independently reimplemented.

## Directory Provenance Matrix

| Path | Origin | Current License Status | Notes |
|---|---|---|---|
| `afferfree/src/main/java/org/afferfree/`, `afferfree/src/main/aidl/org/afferfree/` | Post-fork (`doudar/grupetto`, Anthony Doud) | **MIT** (`app/src/main/assets/licenses/AfferFree.txt`, Copyright (c) 2026 Anthony Doud) | Extracted standalone MIT-licensed `:afferfree` Android library module. |
| `bike-bridge/src/main/java/com/spop/poverlay/ble/` | Post-fork (`doudar/grupetto`; Anthony Doud, Jim Basilio, madooroy, tjbbjt) | Unlicensed. License to be granted by copyright holder(s). | Extracted `:bike-bridge` outbound BLE GATT server (FTMS, CPS, HRS, `7A4C` watch protocol, `BridgeArbiter`, `BikeIdentity`). |
| `bike-bridge/src/main/java/com/spop/poverlay/dircon/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Extracted `:bike-bridge` DirCon TCP/mDNS trainer server. |
| `core-api/src/main/java/com/spop/poverlay/control/` | Post-fork (`doudar/grupetto`; madooroy, Anthony Doud, Marc Roy) | Unlicensed. License to be granted by copyright holder(s). | Extracted `:core-api` ERG, Sim, and Manual resistance control (`BikeControl`, `PowerModel`, `CadenceHistory`). |
| `peloton-calibration/src/main/java/com/spop/poverlay/calibration/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Extracted headless `:peloton-calibration` engine (calibration UI panels remain in `:app`). |
| `peloton-sensors/src/main/java/com/spop/poverlay/sensor/{afferfree,discovery,heartrate,metrics,power,tread,v1legacy}/`, `core-api/src/main/java/com/spop/poverlay/sensor/TreadData.java` | Post-fork (`doudar/grupetto`; Anthony Doud, Jim Basilio, tjbbjt) | Unlicensed. License to be granted by copyright holder(s). | Extracted headless `:peloton-sensors` adapters, discovery, BLE HR/power, Tread (incl. wire-compatibility `TreadData.java`), MetricsService, V1 legacy. |
| `peloton-sensors/src/main/java/com/onepeloton/workoutservices/library/core/dto/metrics/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Mirrors a Peloton service parcel layout for interoperability. Not affiliated with or endorsed by Peloton. The package name reflects wire compatibility only. |
| `core-api/.../sensor/`, `peloton-sensors/.../sensor/` (replaced files listed below) | Replaced by independent clean-room Kotlin reimplementations in `:core-api` and `:peloton-sensors` | Post-fork / clean-room (zero `selalipop/grupetto` lineage in extracted library modules) | License to be granted by post-fork / clean-room copyright holder(s). |
| `core-api/.../util/` (replaced core utilities listed below) | Replaced by independent clean-room Kotlin reimplementations in `:core-api` (`DeviceSerial.kt` is post-fork) | Post-fork / clean-room (zero `selalipop/grupetto` lineage in extracted library modules) | License to be granted by post-fork / clean-room copyright holder(s). |
| `app/src/main/java/com/spop/poverlay/antplus/`, `app/libs/android_antlib_4-16-0.aar` | Post-fork wrapper + Garmin/Dynastream ANT+ Android SDK binary | **Proprietary SDK terms** for `android_antlib_4-16-0.aar` (redistribution terms to be confirmed; see ANT+ SDK license); wrapper unlicensed | Kept in `:app` (AGP also disallows direct local `.aar` dependencies in Android library modules). |
| `app/src/main/java/com/spop/poverlay/{overlay,ui,releases}/`, `util/{LifecycleEnabledService.kt,LineChart.kt,WindowManagerLayoutParamUtil.kt,livechart/}`, and root app files (`MainActivity.kt`, `GrupettoApplication.kt`, `Configuration*.kt`) | Inherited from `selalipop/grupetto` | **All rights reserved** (upstream unlicensed) | Stays in `:app` (Grupetto overlay, charts, and settings UI shell). |

## Inherited `selalipop/grupetto` Files Touching Core Sensor/Utility Paths

### Clean-Room Reimplementation Process & Compatibility Notes

On 2026-12-30, all 14 inherited files belonging to `:core-api` (7) and `:peloton-sensors` (7) were replaced via a two-stage specification/implementation process:
1. A specification writer documented the external API contracts, mathematical formulas, and binary Binder Parcel wire layout required for interoperability with existing post-fork modules and Peloton hardware without copying upstream source code.
2. An isolated implementation session with no access to repository files or git history wrote fresh Kotlin implementations strictly from that behavioral specification.

Interoperability caveats:
- `BikeData.kt`'s 56-field positional Binder Parcel layout mirrors Peloton's Affernet service wire format strictly for interoperability and is not affiliated with or endorsed by Peloton.
- Public type/function names and signatures in `SensorInterface.kt` and `util/` are preserved for source compatibility with post-fork modules (`:peloton-sensors`, `:peloton-calibration`, `:bike-bridge`) and Grupetto `:app`.
- `calculateSpeedFromPelotonV1Power` implements the published empirical virtual-speed piecewise cubic from PeloMon Part Ib (`https://ihaque.org/posts/2020/12/25/pelomon-part-ib-computing-speed/`).

Replaced `:core-api` files (7):

- `core-api/.../sensor/BikeData.kt` (replaces `sensor/BikeData.java`)
- `core-api/.../sensor/interfaces/SensorInterface.kt`
- `core-api/.../util/Chunk.kt`
- `core-api/.../util/FlowUtil.kt`
- `core-api/.../util/KalmanFilter.kt`
- `core-api/.../util/KalmanSmoothFactor.kt`
- `core-api/.../util/Peloton.kt`

The 7 inherited files belonging to `:peloton-sensors` have also been replaced with independent clean-room Kotlin reimplementations (zero `selalipop/grupetto`-origin files remain in any extracted headless library module):

- `peloton-sensors/.../sensor/DeadSensorDetector.kt`
- `peloton-sensors/.../sensor/interfaces/DeadSensorInterface.kt`
- `peloton-sensors/.../sensor/interfaces/DummySensorInterface.kt`
- `peloton-sensors/.../sensor/interfaces/PelotonBikePlusSensorInterface.kt`
- `peloton-sensors/.../sensor/interfaces/PelotonBikeSensorInterfaceV1New.kt`
- `peloton-sensors/.../sensor/v1new/Binder.kt`
- `peloton-sensors/.../sensor/v2/Binder.kt`

## Modular Extraction & Licensing Plan

1. **No root `LICENSE` claiming the whole repo:** Do not add an unqualified repository-wide `LICENSE` unless `selalipop` grants a compatible license for upstream files (an explicit root notice with path exclusions or per-module `LICENSE` files avoids misrepresenting upstream rights).
2. **Clean-room replacement of inherited core/sensor files:** The 14 inherited `selalipop/grupetto` files listed above are replaced with independent clean-room reimplementations (written from behavioral specifications without copying upstream source) as `:core-api` (7 files) and `:peloton-sensors` (7 files) are extracted, leaving zero `selalipop/grupetto`-origin files in any extracted headless library module.
3. **Per-module `LICENSE` files:** Each extracted headless library module (`:afferfree`, `:core-api`, `:peloton-sensors`, `:peloton-calibration`, `:bike-bridge`) carries its own explicit `LICENSE` file once every file inside that module is covered by its post-fork / clean-room copyright holders' license grant (for example, MIT matching `AfferFree.txt`, which is compatible with Apache 2.0 consumers such as OpenRide).
4. **Interoperability interfaces:** Peloton Binder/AIDL contracts are kept minimal and documented as wire-compatibility interfaces only.
5. **ANT+ isolation:** `antplus/` and `app/libs/android_antlib_4-16-0.aar` remain inside `:app` so downstream library consumers never inherit proprietary SDK binary terms.
