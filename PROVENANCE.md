# Code Provenance and Licensing

This document records code provenance for planning purposes and is not legal advice or a license grant.

This repository (`doudar/grupetto`) is a fork of [`selalipop/grupetto`](https://github.com/selalipop/grupetto). Neither repository currently declares a repository-wide license.

Because code from `selalipop/grupetto` was published without a license file, all rights in those inherited files remain reserved by their upstream author(s) unless and until an explicit license grant is provided. Post-fork modifications to inherited files are derivative works; they do not change the upstream rights status of those files.

Post-fork origin does not by itself make a directory extractable as an independently licensed module: any inherited types or utilities a module depends on must first be licensed by their copyright holder(s) or independently reimplemented.

## Directory Provenance Matrix

| Path | Origin | Current License Status | Notes |
|---|---|---|---|
| `app/src/main/java/org/afferfree/`, `app/src/main/aidl/org/afferfree/` | Post-fork (`doudar/grupetto`, Anthony Doud) | **MIT** (`app/src/main/assets/licenses/AfferFree.txt`, Copyright (c) 2026 Anthony Doud) | Ready to extract as a standalone MIT-licensed `:afferfree` library module once its remaining utility imports from `com.spop.poverlay.util` are replaced. |
| `app/src/main/java/com/spop/poverlay/ble/` | Post-fork (`doudar/grupetto`; Anthony Doud, Jim Basilio, madooroy, tjbbjt) | Unlicensed. License to be granted by copyright holder(s). | Outbound BLE GATT server (FTMS, CPS, HRS, `7A4C` watch protocol). |
| `app/src/main/java/com/spop/poverlay/dircon/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | DirCon TCP/mDNS trainer server. |
| `app/src/main/java/com/spop/poverlay/control/` | Post-fork (`doudar/grupetto`; madooroy, Anthony Doud, Marc Roy) | Unlicensed. License to be granted by copyright holder(s). | ERG, Sim, and Manual resistance control (`BikeControl`, `PowerModel`, `CadenceHistory`). |
| `app/src/main/java/com/spop/poverlay/calibration/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Pedal/power calibration, flywheel thermal compensation, and calibration UI panels. |
| `app/src/main/java/com/spop/poverlay/sensor/{afferfree,discovery,heartrate,metrics,power,tread,v1legacy}/`, `sensor/TreadData.java` | Post-fork (`doudar/grupetto`; Anthony Doud, Jim Basilio, tjbbjt) | Unlicensed. License to be granted by copyright holder(s). | Post-fork sensor adapters, service discovery, BLE HR/power, Tread (incl. wire-compatibility `TreadData.java`), MetricsService, V1 legacy. |
| `app/src/main/java/com/onepeloton/workoutservices/library/core/dto/metrics/` | Post-fork (`doudar/grupetto`; Anthony Doud) | Unlicensed. License to be granted by copyright holder(s). | Mirrors a Peloton service parcel layout for interoperability. Not affiliated with or endorsed by Peloton. The package name reflects wire compatibility only. |
| `app/src/main/java/com/spop/poverlay/sensor/` (inherited files listed below) | Inherited from `selalipop/grupetto` | **All rights reserved** (upstream unlicensed) | Candidate for upstream license grant or independent reimplementation before inclusion in a permissively licensed library module. |
| `app/src/main/java/com/spop/poverlay/util/` (inherited core utilities listed below) | Inherited from `selalipop/grupetto` (except `DeviceSerial.kt`, post-fork) | **All rights reserved** (upstream unlicensed) | Candidate for upstream license grant or independent reimplementation before inclusion in a permissively licensed library module. |
| `app/src/main/java/com/spop/poverlay/antplus/`, `app/libs/android_antlib_4-16-0.aar` | Post-fork wrapper + Garmin/Dynastream ANT+ Android SDK binary | **Proprietary SDK terms** for `android_antlib_4-16-0.aar` (redistribution terms to be confirmed; see ANT+ SDK license); wrapper unlicensed | Kept in `:app` (AGP also disallows direct local `.aar` dependencies in Android library modules). |
| `app/src/main/java/com/spop/poverlay/{overlay,ui,releases}/`, `util/{LifecycleEnabledService.kt,LineChart.kt,WindowManagerLayoutParamUtil.kt,livechart/}`, and root app files (`MainActivity.kt`, `GrupettoApplication.kt`, `Configuration*.kt`) | Inherited from `selalipop/grupetto` | **All rights reserved** (upstream unlicensed) | Stays in `:app` (Grupetto overlay, charts, and settings UI shell). |

## Inherited `selalipop/grupetto` Files Touching Core Sensor/Utility Paths

The following files in `sensor/` and `util/` existed in `selalipop/grupetto` prior to this fork:

- `sensor/BikeData.java` (mirrors a Peloton service parcel layout for interoperability; not affiliated with or endorsed by Peloton)
- `sensor/DeadSensorDetector.kt`
- `sensor/interfaces/DeadSensorInterface.kt`
- `sensor/interfaces/DummySensorInterface.kt`
- `sensor/interfaces/PelotonBikePlusSensorInterface.kt`
- `sensor/interfaces/PelotonBikeSensorInterfaceV1New.kt`
- `sensor/interfaces/SensorInterface.kt`
- `sensor/v1new/Binder.kt`
- `sensor/v2/Binder.kt`
- `util/Chunk.kt`
- `util/FlowUtil.kt`
- `util/KalmanFilter.kt`
- `util/KalmanSmoothFactor.kt`
- `util/Peloton.kt`

## Modular Extraction & Licensing Plan

1. **No root `LICENSE` claiming the whole repo:** Do not add an unqualified repository-wide `LICENSE` unless `selalipop` grants a compatible license for upstream files (an explicit root notice with path exclusions or per-module `LICENSE` files avoids misrepresenting upstream rights).
2. **Clean-room replacement of inherited core/sensor files:** The 14 inherited `selalipop/grupetto` files listed above are replaced with independent clean-room reimplementations (written from behavioral specifications without copying upstream source) as `:core-api` (7 files) and `:peloton-sensors` (7 files) are extracted, leaving zero `selalipop/grupetto`-origin files in any extracted headless library module.
3. **Per-module `LICENSE` files:** Each extracted headless library module (`:afferfree`, `:core-api`, `:peloton-sensors`, `:peloton-calibration`, `:bike-bridge`) carries its own explicit `LICENSE` file once every file inside that module is covered by its post-fork / clean-room copyright holders' license grant (for example, MIT matching `AfferFree.txt`, which is compatible with Apache 2.0 consumers such as OpenRide).
4. **Interoperability interfaces:** Peloton Binder/AIDL contracts are kept minimal and documented as wire-compatibility interfaces only.
5. **ANT+ isolation:** `antplus/` and `app/libs/android_antlib_4-16-0.aar` remain inside `:app` so downstream library consumers never inherit proprietary SDK binary terms.
