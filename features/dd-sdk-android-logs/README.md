# Datadog Logs SDK for Android

See the dedicated [Datadog Android Log Collection documentation][1] to learn how to forward logs from your Android or Android TV application to Datadog.

Use `LogLevel` to choose a Datadog severity and configure the remote threshold:

```kotlin
import com.datadog.android.log.LogLevel
import com.datadog.android.log.Logger

val logger = Logger.Builder()
    .setRemoteLogThreshold(LogLevel.NOTICE)
    .build()

logger.notice("A significant event")
logger.log(LogLevel.WARN, "A potential problem")
```

Levels are ordered from least to most severe: Trace, Debug, Info, Notice, Warn, Error, Critical, Emergency.
Notice is sent to Datadog as `notice`. For optional Logcat forwarding, Notice uses Info priority and Emergency uses Assert priority.
The remote threshold does not affect Logcat forwarding.

The `log(Int, ...)` and `setRemoteLogThreshold(Int)` overloads are deprecated. They continue to accept Android priorities without renumbering them.
Use `LogLevel.fromAndroidPriority(priority)` when adapting an Android logging integration. Android has no Notice priority.
Timber's `DatadogTree` translates Android priorities automatically and accepts a `LogLevel` threshold.

If your log event mapper uses an exhaustive `when` expression on `LogEvent.Status`, add a `NOTICE` case when upgrading.

[1]: https://docs.datadoghq.com/logs/log_collection/android/?tab=kotlin
