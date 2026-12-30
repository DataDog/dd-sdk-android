# JNI bindings in datadog-ndk.cpp use the class and method names directly.
-keep class com.datadog.android.ndk.internal.NdkCrashReportsFeature {
    native <methods>;
}
