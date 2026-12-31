# Preserve AfferFree AIDL binder interfaces, stubs, and proxies across consumer R8 builds.
-keep interface org.afferfree.client.IAfferFree { *; }
-keep class org.afferfree.client.IAfferFree$** { *; }
-keep interface org.afferfree.client.IMetricsListener { *; }
-keep class org.afferfree.client.IMetricsListener$** { *; }
