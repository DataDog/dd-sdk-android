# Datadog Logs SDK for Android

See the dedicated [Datadog Android Log Collection documentation][1] to learn how to forward logs from your Android or Android TV application to Datadog.

Use `logger.notice("message")` to send a Notice log to Datadog, matching the iOS SDK.
Use `Logger.NOTICE` with `logger.log()` or `Logger.Builder.setRemoteLogThreshold()`.
Notice ranks between Info and Warn. If Logcat forwarding is enabled, Notice appears as Info in Logcat.

If your log event mapper uses an exhaustive `when` expression on `LogEvent.Status`, add a `NOTICE` case when upgrading.

[1]: https://docs.datadoghq.com/logs/log_collection/android/?tab=kotlin
