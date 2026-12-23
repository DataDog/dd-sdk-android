# AndroidJUnitRunner links against these shared app/test APIs after the app is optimized.
-keep class androidx.tracing.Trace { *; }
-keep class kotlin.** {
    public *;
    protected *;
}
