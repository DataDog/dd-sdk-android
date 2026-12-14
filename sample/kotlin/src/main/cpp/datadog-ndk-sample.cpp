#include <jni.h>
#include <pthread.h>
#include <signal.h>
#include <unistd.h>

void crash_with_sigsegv_signal() {
    // volatile prevents the compiler from optimizing away the null dereference in release builds
    volatile int *pointer = nullptr;
#pragma clang diagnostic push
#pragma ide diagnostic ignored "NullDereferences"
    int t = *pointer;
#pragma clang diagnostic pop
}

#pragma clang diagnostic push
#pragma ide diagnostic ignored "hicpp-exception-baseclass"
void crash_with_sigabrt_signal() {
    throw "Unhandled Exception";
}
#pragma clang diagnostic pop

void crash_with_sigill_signal() {
    __builtin_trap();
}

extern "C" JNIEXPORT void JNICALL
Java_com_datadog_android_sample_crash_CrashFragment_simulateNdkCrash(
        JNIEnv *env,
        jobject thiz,
        jint signal_type) {

    switch (signal_type) {
        case SIGSEGV:
            crash_with_sigsegv_signal();
            break;
        case SIGABRT:
            crash_with_sigabrt_signal();
            break;
        case SIGILL:
            crash_with_sigill_signal();
            break;
        default:
            crash_with_sigsegv_signal();
            break;
    }
}

static void ignore_sigquit_handler(int /*signum*/) {
    // Intentionally absorb SIGQUIT so ART's SignalCatcher never receives it and
    // Android falls back to debuggerd's native-only backtrace.
}

__attribute__((noinline)) static void block_main_thread_for_native_only_anr() {
    // Use sleep() (nanosleep) instead of pause() so the thread's signal mask
    // stays intact (preserving ART-blocked signals such as SIGUSR1) while
    // SIGQUIT remains unblocked and is absorbed by ignore_sigquit_handler.
    while (true) {
        sleep(60);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_datadog_android_sample_crash_CrashFragment_simulateNativeOnlyAnr(
        JNIEnv * /*env*/,
        jobject /*thiz*/) {
    struct sigaction sa = {};
    struct sigaction previous_sa = {};
    sa.sa_handler = ignore_sigquit_handler;
    sigemptyset(&sa.sa_mask);
    sa.sa_flags = SA_NODEFER;

    if (sigaction(SIGQUIT, &sa, &previous_sa) != 0) {
        return JNI_FALSE;
    }

    sigset_t unblock_set;
    sigemptyset(&unblock_set);
    sigaddset(&unblock_set, SIGQUIT);
    if (pthread_sigmask(SIG_UNBLOCK, &unblock_set, nullptr) != 0) {
        sigaction(SIGQUIT, &previous_sa, nullptr);
        return JNI_FALSE;
    }

    block_main_thread_for_native_only_anr();
    return JNI_TRUE;
}
