# R8 compiling against API 35 cannot resolve these API 36 ANR types.
# The SDK registers the ANR trigger only on API 36 and above.
-dontwarn android.os.ProfilingTrigger
-dontwarn android.os.ProfilingTrigger$Builder
