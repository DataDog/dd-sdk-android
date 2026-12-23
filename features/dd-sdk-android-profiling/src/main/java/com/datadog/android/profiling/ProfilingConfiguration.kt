/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.profiling

import android.os.Build
import androidx.annotation.FloatRange
import androidx.annotation.RequiresApi

/**
 * Describes configuration to be used for the Profiling feature.
 */
@ExposedCopyVisibility
data class ProfilingConfiguration internal constructor(
    internal val customEndpointUrl: String?,
    internal val applicationLaunchSampleRate: Float,
    internal val continuousSampleRate: Float,
    internal val anrTriggerEnabled: Boolean,
    internal val oomTriggerEnabled: Boolean,
    internal val heapAllocationEnabled: Boolean
) {

    /**
     * A Builder class for a [ProfilingConfiguration].
     */
    class Builder {

        private var customEndpointUrl: String? = null
        private var applicationLaunchSampleRate: Float = DEFAULT_APPLICATION_LAUNCH_SAMPLE_RATE
        private var continuousSampleRate: Float = DEFAULT_CONTINUOUS_SAMPLE_RATE
        private var anrTriggerEnabled: Boolean = DEFAULT_ANR_TRIGGER_ENABLED
        private var oomTriggerEnabled: Boolean = DEFAULT_OOM_TRIGGER_ENABLED
        private var heapAllocationEnabled: Boolean = DEFAULT_HEAP_ALLOCATION_ENABLED

        /**
         * Sets the sampling rate for Application Launch profiling. It will be applied on the next application launch.
         *
         * @param sampleRate The sample rate, expressed as a percentage between 0 and 100 (inclusive).
         * A value of 0 disables Application Launch profiling entirely. A value of 100 enables Application Launch
         * profiling for all eligible requests, subject to rate limiting enforced by [android.os.ProfilingManager],
         * see [profiling limitations doc](https://developer.android.com/topic/performance/tracing/profiling-manager/will-my-profile-always-be-collected).
         * Default value is 15%. Effective rate for the ingested profiles is also a subject to RUM session sample rate.
         */
        fun setApplicationLaunchSampleRate(@FloatRange(from = 0.0, to = 100.0) sampleRate: Float): Builder {
            this.applicationLaunchSampleRate = sampleRate
            return this
        }

        /**
         * Sets the sampling rate for Continuous Profiling.
         *
         * @param sampleRate The sample rate, expressed as a percentage between 0 and 100 (inclusive).
         * A value of 0 disables Continuous Profiling entirely. A value of 100 enables
         * Continuous Profiling for all eligible RUM sessions, subject to rate limiting enforced by
         * [android.os.ProfilingManager].
         */
        fun setContinuousSampleRate(
            @FloatRange(from = 0.0, to = 100.0) sampleRate: Float
        ): Builder {
            this.continuousSampleRate = sampleRate
            return this
        }

        /**
         * Let the Profiling feature target a custom server.
         * The provided url should be the full endpoint url.
         */
        fun useCustomEndpoint(endpoint: String): Builder {
            customEndpointUrl = endpoint
            return this
        }

        /**
         * Enables or disables collecting a profile when an ANR occurs.
         *
         * When enabled (default), a profile is collected on ANR so the SDK can report the ANR
         * event.
         *
         * @param enabled `true` to collect a profile on ANR (default), `false` to disable it.
         */
        @RequiresApi(Build.VERSION_CODES.BAKLAVA)
        fun enableAnrTrigger(enabled: Boolean): Builder {
            this.anrTriggerEnabled = enabled
            return this
        }

        /**
         * Enables or disables collecting a profile when an out of memory event occurs.
         *
         * When enabled (default), a profile is collected on OOM so the SDK can report the OOM
         * event. Only effective on Android CinnamonBun (API level 37) and above, where the
         * system OOM profiling trigger is available.
         *
         * @param enabled `true` to collect a profile on OOM (default), `false` to disable it.
         */
        fun enableOutOfMemoryTrigger(enabled: Boolean): Builder {
            this.oomTriggerEnabled = enabled
            return this
        }

        /**
         * Enables or disables collecting Java/Kotlin heap allocation profiles during continuous
         * profiling.
         *
         * When enabled (default) on API 37.2 and above, each continuous profiling active window
         * randomly selects 50/50 between Java/Kotlin heap allocation profiling and CPU
         * stack-sampling profiling. When disabled, or on devices below API 37.2, continuous
         * profiling collects CPU stack samples only.
         *
         * @param enabled `true` to enable Java/Kotlin heap allocation profiling (default),
         * `false` to disable it.
         */
        fun enableHeapAllocation(enabled: Boolean): Builder {
            this.heapAllocationEnabled = enabled
            return this
        }

        /**
         * Builds a [ProfilingConfiguration] based on the current state of this Builder.
         */
        fun build(): ProfilingConfiguration {
            return ProfilingConfiguration(
                customEndpointUrl = customEndpointUrl,
                applicationLaunchSampleRate = applicationLaunchSampleRate,
                continuousSampleRate = continuousSampleRate,
                anrTriggerEnabled = anrTriggerEnabled,
                oomTriggerEnabled = oomTriggerEnabled,
                heapAllocationEnabled = heapAllocationEnabled
            )
        }
    }

    companion object {

        private const val DEFAULT_APPLICATION_LAUNCH_SAMPLE_RATE = 15f

        /**
         * Default sampling rate for Continuous Profiling.
         */
        internal const val DEFAULT_CONTINUOUS_SAMPLE_RATE: Float = 15f

        /**
         * ANR-triggered profiling is enabled by default to preserve the existing behavior,
         * making this an opt-out capability.
         */
        internal const val DEFAULT_ANR_TRIGGER_ENABLED: Boolean = true

        /**
         * OOM-triggered profiling is enabled by default to preserve the existing behavior,
         * making this an opt-out capability.
         */
        internal const val DEFAULT_OOM_TRIGGER_ENABLED: Boolean = true

        /**
         * Heap allocation profiling is enabled by default during continuous profiling,
         * making this an opt-out capability.
         */
        internal const val DEFAULT_HEAP_ALLOCATION_ENABLED: Boolean = true

        /**
         * A default configuration for the Profiling feature.
         */
        val DEFAULT: ProfilingConfiguration = Builder().build()
    }
}
