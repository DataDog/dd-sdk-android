# The flags module finds this class by name, and only native code calls p256Verify.
-keep class com.datadog.android.flags.internal.signing.RustVerifier {
    public static int nativeVerify(byte[], byte[], byte[], long, byte[], byte[]);
    public static boolean p256Verify(byte[], byte[], byte[]);
    public static boolean isLoaded();
    public static com.datadog.android.flags.internal.signing.RustVerifier INSTANCE;
}
