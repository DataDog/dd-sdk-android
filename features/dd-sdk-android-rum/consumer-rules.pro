# Kept for our internal telemetry
-keepnames class com.datadog.android.rum.internal.monitor.DatadogRumMonitor
-keepnames class com.datadog.android.rum.internal.domain.scope.RumRawEvent
-keepnames class * extends com.datadog.android.rum.internal.domain.scope.RumRawEvent
-keepnames class com.datadog.android.rum.internal.anr.ANRException

# R8 compiling against older SDKs cannot resolve these API 37.2 memory budget types.
# The SDK registers the process over-budget listener only on API 37.2 and above.
-dontwarn android.app.MemoryBudgetManager
-dontwarn android.app.MemoryBudgetManager$OnOverBudgetListener
