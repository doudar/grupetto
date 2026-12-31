# Preserve Peloton binder Parcelable wire DTOs and enum names across consumer R8 builds.
-keep class com.spop.poverlay.sensor.BikeData { *; }
-keep class com.spop.poverlay.sensor.BikeData$** { *; }
-keep class com.spop.poverlay.sensor.TreadData { *; }
-keep class com.spop.poverlay.sensor.TreadData$** { *; }
-keep enum com.spop.poverlay.control.ControlMode { *; }
-keep enum com.spop.poverlay.sensor.interfaces.DeviceType { *; }
