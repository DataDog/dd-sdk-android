# Keep NdkCrashReportsFeature and its JNI methods so shrinking/obfuscation does not rename them.
# libdatadog-ndk.so exports them as Java_com_datadog_android_ndk_internal_NdkCrashReportsFeature_*.
-keepclasseswithmembernames,includedescriptorclasses class com.datadog.android.ndk.internal.NdkCrashReportsFeature {
    native <methods>;
}
