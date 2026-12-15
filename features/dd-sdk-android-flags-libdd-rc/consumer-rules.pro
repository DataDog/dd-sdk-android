# JNI looks up these methods by name.
-keepclasseswithmembernames,includedescriptorclasses class com.datadog.android.flags.libddrc.NativeBridge {
    native <methods>;
}
