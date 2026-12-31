# Code Provenance and Licensing

This document records code provenance for planning purposes and is not legal advice or a license grant.

This repository (`doudar/grupetto`) is a fork of [`selalipop/grupetto`](https://github.com/selalipop/grupetto). Neither repository currently declares a repository-wide license.

Because code from `selalipop/grupetto` was published without a license file, all rights in inherited files remain reserved by their upstream author(s) unless and until an explicit license grant is provided. Post-fork modifications to inherited files are derivative works; they do not change the upstream rights status of those files.

## Directory Provenance Matrix

| Path | Origin | Current License Status | Notes |
|---|---|---|---|
| `app/src/main/java/org/afferfree/`, `app/src/main/aidl/org/afferfree/` | Post-fork (`doudar/grupetto`, Anthony Doud) | **MIT** (`app/src/main/assets/licenses/AfferFree.txt`, Copyright (c) 2026 Anthony Doud) | Direct Peloton Bike/Bike+/Tread/Row hardware reader and protocol layer. |
| `app/src/main/java/com/spop/poverlay/ble/` | Post-fork (`doudar/grupetto`; Anthony Doud, Jim Basilio, madooroy, tjbbjt) | Unlicensed. License to be granted by copyright holder(s). | Outbound BLE GATT server (FTMS, CPS, HRS, `7A4C` watch protocol). |
| `app/src/main/java/com/spop/poverlay/dircon/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | DirCon TCP/mDNS trainer server. |
| `app/src/main/java/com/spop/poverlay/control/` | Post-fork (`doudar/grupetto`; madooroy, Anthony Doud, Marc Roy) | Unlicensed. License to be granted by copyright holder(s). | ERG, Sim, and Manual resistance control (`BikeControl`, `PowerModel`, `CadenceHistory`). |
| `app/src/main/java/com/spop/poverlay/calibration/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Pedal/power calibration, flywheel thermal compensation, and calibration UI panels. |
| `app/src/main/java/com/spop/poverlay/sensor/` (post-fork files: `{afferfree,discovery,heartrate,metrics,power,tread,v1legacy}/`, `TreadData.java`, `BikeCoreData.kt`, `BikeServiceBinding.kt`, `CadenceWatchdog.kt`, `CallbackClient.kt`, `SensorSelection.kt`, `SensorDiscoveryPolicy.kt`, `BikeConnectionHistory.kt`, `BikeServiceDiagnostics.kt`, `CadenceDisplayAveraging.kt`, `interfaces/{EquipmentSensorInterface,AfferFreeSensorInterface,AuroraTelemetry,EmulatedSensorInterface,EquipmentFrames,PelotonTreadSensorInterface}.kt`, `v1new/{V1BikeService,V1NewCombinedSensor}.kt`, `v2/{BikePlusCombinedSensor,BikeResistanceWriter}.kt`) | Post-fork (`doudar/grupetto`; Anthony Doud, Jim Basilio, tjbbjt) | Unlicensed. License to be granted by copyright holder(s). | Post-fork sensor adapters, service discovery, BLE HR/power, Tread (incl. wire-compatibility `TreadData.java`), MetricsService, V1/V2 combined readers. |
| `app/src/main/java/com/onepeloton/workoutservices/library/core/dto/metrics/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Mirrors a Peloton service parcel layout for interoperability. Not affiliated with or endorsed by Peloton. The package name reflects wire compatibility only. |
| `app/src/main/java/com/spop/poverlay/sensor/` (9 previously inherited/mixed files listed below) | Reimplemented from behavioral specifications | Post-fork / independent reimplementation | License to be granted by post-fork copyright holder(s). |
| `app/src/main/java/com/spop/poverlay/util/` (5 previously inherited core utilities listed below + post-fork `DeviceSerial.kt`) | Reimplemented from behavioral specifications (`DeviceSerial.kt` is post-fork) | Post-fork / independent reimplementation | License to be granted by post-fork copyright holder(s). |
| `app/src/main/java/com/spop/poverlay/antplus/`, `app/libs/android_antlib_4-16-0.aar` | Post-fork wrapper + Garmin/Dynastream ANT+ Android SDK binary | **Proprietary SDK terms** for `android_antlib_4-16-0.aar` (see ANT+ SDK license); wrapper unlicensed | Kept isolated in `antplus/`. |
| `app/src/main/java/com/spop/poverlay/` post-fork app helpers (`BootReceiver.kt`, `OutboundTransportService.kt`, `TrainerControls.kt`, `Appearance.kt`, `HeartRateZone*.kt`, `SerialNameUpgradeNotice.kt`, `OverlayItem*.kt`, `StatusChip*`) | Post-fork (`doudar/grupetto`) | Unlicensed. License to be granted by copyright holder(s). | Post-fork startup, headless transport, trainer controls, and status UI. |
| `app/src/main/java/com/spop/poverlay/{overlay,ui,releases}/`, `util/{LifecycleEnabledService.kt,LineChart.kt,WindowManagerLayoutParamUtil.kt,livechart/}`, and inherited root app files (`MainActivity.kt`, `GrupettoApplication.kt`, `Configuration*.kt`) | Inherited from `selalipop/grupetto` (with post-fork additions) | **All rights reserved** (upstream unlicensed) | Grupetto overlay, charts, and settings UI shell. |

## Specification-Based Reimplementation of Previously Inherited/Mixed Core & Sensor Files

On 2026-12-30, the 14 files below in `sensor/` (9 files) and `util/` (5 files) — originally inherited from `selalipop/grupetto` (several of which, notably `PelotonBikePlusSensorInterface.kt`, `PelotonBikeSensorInterfaceV1New.kt`, and `v1new/Binder.kt`, had already become mostly post-fork code) — were reimplemented via a two-stage specification/implementation process:
1. A specification writer documented the external API contracts, constants, mathematical formulas, and binary Binder Parcel wire layout required for interoperability with existing post-fork code and Peloton hardware.
2. An isolated implementation session with no access to repository files or git history wrote fresh Kotlin implementations from that behavioral specification.

Interoperability caveats:
- Public APIs, constants, and Peloton wire layouts were preserved for source and binary compatibility with post-fork code, so some declarations, enum constants, and short one-line expressions are necessarily identical.
- `BikeData.kt`'s 56-field positional Binder Parcel layout mirrors Peloton's Affernet service wire format strictly for interoperability and is not affiliated with or endorsed by Peloton.
- `calculateSpeedFromPelotonV1Power` implements the published empirical virtual-speed piecewise cubic from PeloMon Part Ib (`https://ihaque.org/posts/2020/12/25/pelomon-part-ib-computing-speed/`).

Reimplemented `sensor/` files (9):
- `app/src/main/java/com/spop/poverlay/sensor/BikeData.kt` (replaces `sensor/BikeData.java`)
- `app/src/main/java/com/spop/poverlay/sensor/DeadSensorDetector.kt`
- `app/src/main/java/com/spop/poverlay/sensor/interfaces/DeadSensorInterface.kt`
- `app/src/main/java/com/spop/poverlay/sensor/interfaces/DummySensorInterface.kt`
- `app/src/main/java/com/spop/poverlay/sensor/interfaces/PelotonBikePlusSensorInterface.kt` (mixed upstream/post-fork)
- `app/src/main/java/com/spop/poverlay/sensor/interfaces/PelotonBikeSensorInterfaceV1New.kt` (mixed upstream/post-fork)
- `app/src/main/java/com/spop/poverlay/sensor/interfaces/SensorInterface.kt`
- `app/src/main/java/com/spop/poverlay/sensor/v1new/Binder.kt` (mixed upstream/post-fork)
- `app/src/main/java/com/spop/poverlay/sensor/v2/Binder.kt`

Reimplemented `util/` files (5):
- `app/src/main/java/com/spop/poverlay/util/Chunk.kt`
- `app/src/main/java/com/spop/poverlay/util/FlowUtil.kt`
- `app/src/main/java/com/spop/poverlay/util/KalmanFilter.kt`
- `app/src/main/java/com/spop/poverlay/util/KalmanSmoothFactor.kt`
- `app/src/main/java/com/spop/poverlay/util/Peloton.kt`
