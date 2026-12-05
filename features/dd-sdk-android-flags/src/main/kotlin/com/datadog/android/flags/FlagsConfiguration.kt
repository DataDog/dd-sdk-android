/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:OptIn(ExperimentalFlagsApi::class)

package com.datadog.android.flags

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.selection.FlagSelection
import com.datadog.android.flags.internal.signing.ResponseSigningComponents
import com.datadog.android.flags.internal.signing.ResponseSigningConfiguration
import com.datadog.android.flags.internal.signing.ResponseSigningFactory
import com.datadog.android.flags.model.ErrorCode
import java.util.Locale

private const val DEFAULT_INITIALIZATION_TIMEOUT_MS = 5_000L

/**
 * Describes configuration to be used for the Flags feature.
 */
@ConsistentCopyVisibility
data class FlagsConfiguration internal constructor(
    internal val trackExposures: Boolean,
    internal val trackEvaluations: Boolean,
    internal val customExposureEndpoint: String?,
    internal val customEvaluationEndpoint: String?,
    internal val customFlagEndpoint: String?,
    internal val evaluationFlushIntervalMs: Long,
    internal val rumIntegrationEnabled: Boolean,
    internal val gracefulModeEnabled: Boolean,
    internal val initializationTimeoutMs: Long?,
    internal val responseSigning: ResponseSigningConfiguration,
    internal val flagSelection: FlagSelection?,
    // Set only by Builder.experimentalResponseSigning, so R8 can remove the signing stack from apps that never opt in.
    internal val responseSigningFactory: ResponseSigningFactory? = null,
    // The maximum age of served flags from their receipt, in every signing mode; null is no limit.
    internal val maxStaleAgeMs: Long? = null
) {
    /**
     * Copies this configuration and preserves the initialization timeout and the flag selection.
     *
     * This overload keeps the public JVM signature that existed before the initialization timeout was added.
     */
    fun copy(
        trackExposures: Boolean = this.trackExposures,
        trackEvaluations: Boolean = this.trackEvaluations,
        customExposureEndpoint: String? = this.customExposureEndpoint,
        customEvaluationEndpoint: String? = this.customEvaluationEndpoint,
        customFlagEndpoint: String? = this.customFlagEndpoint,
        evaluationFlushIntervalMs: Long = this.evaluationFlushIntervalMs,
        rumIntegrationEnabled: Boolean = this.rumIntegrationEnabled,
        gracefulModeEnabled: Boolean = this.gracefulModeEnabled
    ): FlagsConfiguration = FlagsConfiguration(
        trackExposures = trackExposures,
        trackEvaluations = trackEvaluations,
        customExposureEndpoint = customExposureEndpoint,
        customEvaluationEndpoint = customEvaluationEndpoint,
        customFlagEndpoint = customFlagEndpoint,
        evaluationFlushIntervalMs = evaluationFlushIntervalMs,
        rumIntegrationEnabled = rumIntegrationEnabled,
        gracefulModeEnabled = gracefulModeEnabled,
        initializationTimeoutMs = initializationTimeoutMs,
        responseSigning = responseSigning,
        flagSelection = flagSelection,
        responseSigningFactory = responseSigningFactory,
        maxStaleAgeMs = maxStaleAgeMs
    )

    /**
     * A Builder class for a [FlagsConfiguration].
     */
    @Suppress("TooManyFunctions") // Each public option has one builder method.
    class Builder internal constructor(private val internalLogger: InternalLogger) {
        private var trackExposures: Boolean = true
        private var trackEvaluations: Boolean = true
        private var customExposureEndpoint: String? = null
        private var customEvaluationEndpoint: String? = null
        private var customFlagEndpoint: String? = null
        private var evaluationFlushIntervalMs: Long = DEFAULT_EVALUATION_FLUSH_INTERVAL_MS
        private var rumIntegrationEnabled: Boolean = true
        private var gracefulModeEnabled: Boolean = true
        private var initializationTimeoutMs: Long? = DEFAULT_INITIALIZATION_TIMEOUT_MS
        private var maxStaleAgeMs: Long? = null
        private var responseSigning = ResponseSigningConfiguration()
        private var responseSigningFactory: ResponseSigningFactory? = null
        private var flagSelection: FlagSelection? = null

        /** Creates a builder with the default options. */
        constructor() : this(InternalLogger.UNBOUND)

        /**
         * Experimental. Response signing is in preview and works only on the Datadog staging site. The API can change
         * or be removed in a minor release, based on customer feedback.
         *
         * Opts into assignment response verification. Signing is off by default.
         *
         * Staging only; production is not supported yet. Signing works only when the SDK targets
         * [com.datadog.android.DatadogSite.STAGING]. The SDK pins the Datadog staging root and accepts any valid leaf
         * and intermediate chain under it, so routine certificate rotation needs no SDK update. Production support
         * comes in a later release. On any other site:
         * - [ResponseSigningMode.REQUIRED] fails closed. The client logs an error, sends no assignment request, and
         *   fails every fetch with [FlagsResponseSigningException] and
         *   [ResponseSigningFailureReason.UNSUPPORTED_SITE].
         * - [ResponseSigningMode.OBSERVE] has no effect. The client logs a warning and sends unsigned requests, so
         *   flags are not verified.
         *
         * @param mode OFF by default; OBSERVE accepts unverified data, REQUIRED uses verified memory only.
         * @return this builder.
         */
        @ExperimentalFlagsApi
        fun experimentalResponseSigning(mode: ResponseSigningMode): Builder {
            responseSigning = responseSigning.copy(mode = mode)
            responseSigningFactory = ResponseSigningComponents
            return this
        }

        /**
         * Experimental. Response signing is in preview and works only on the Datadog staging site. The API can change
         * or be removed in a minor release, based on customer feedback.
         *
         * Sets what happens to verified flags when the proof of the last verified response expires. This option has
         * an effect only with [ResponseSigningMode.REQUIRED].
         * - `false` (default): the client keeps serving the last verified flags, and its state changes to
         *   [com.datadog.android.flags.model.FlagsClientState.Stale]. A network attacker can block refreshes and keep
         *   the flags at their last verified values. The attacker cannot forge values. The guarantee is "verified
         *   once", not "fresh".
         * - `true`: the client stops serving the flags, its state changes to
         *   [com.datadog.android.flags.model.FlagsClientState.Error], and evaluations return defaults. This gives the
         *   strict guarantee.
         *
         * A new verified response returns the client to [com.datadog.android.flags.model.FlagsClientState.Ready].
         *
         * @param enabled `true` to stop serving verified flags at proof expiry.
         * @return this builder.
         */
        @ExperimentalFlagsApi
        fun expireVerifiedFlags(enabled: Boolean): Builder {
            responseSigning = responseSigning.copy(expireVerifiedFlags = enabled)
            return this
        }

        /**
         * Experimental proof of concept. Sets the code that verifies the certificate chain and the signature of a
         * signed response. This option has an effect only when response signing is on. The default is
         * [VerifierImplementation.NATIVE].
         *
         * [VerifierImplementation.RUST] also needs the optional `dd-sdk-android-flags-rust` module. Without it, every
         * signed response fails closed. The client never falls back to [VerifierImplementation.NATIVE].
         *
         * @param implementation the verifier to use.
         * @return this builder.
         */
        @ExperimentalFlagsApi
        fun verifierImplementation(implementation: VerifierImplementation): Builder {
            responseSigning = responseSigning.copy(verifierImplementation = implementation)
            return this
        }

        /**
         * Sets the maximum age of the flags that the client serves. The age counts from the time the client received
         * the flags from the server. This applies to flags in memory and to flags loaded from the local cache, in
         * every response signing mode.
         *
         * When the age reaches the limit, the client stops serving the flags, its state changes to
         * [com.datadog.android.flags.model.FlagsClientState.Error] with a [FlagsMaxStaleAgeException], and
         * evaluations return defaults until a new response arrives. This limits how long a network attacker or a
         * proxy that blocks refreshes can keep old flags in use.
         *
         * For flags in memory, the age is measured on the elapsed-time clock, so a change of the device clock does
         * not extend it. For flags loaded from the local cache, the age uses the device clock at the time of storage.
         *
         * By default, there is no limit.
         *
         * @param maxStaleAgeMs the maximum age in milliseconds. It must be greater than 0. The builder ignores a value
         * of 0 or less and logs a warning. The configuration then has no limit, as when this option is not set.
         * @return this builder.
         */
        fun maxStaleAge(maxStaleAgeMs: Long): Builder {
            this.maxStaleAgeMs = maxStaleAgeMs.takeIf { it > 0 }
            if (maxStaleAgeMs <= 0) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { INVALID_MAX_STALE_AGE_MESSAGE.format(Locale.US, maxStaleAgeMs) }
                )
            }
            return this
        }

        /**
         * Sets whether exposures should be logged to the dedicated exposures intake endpoint.
         * This is enabled by default.
         * @param enabled Whether to enable exposure logging.
         * @return this [Builder] instance for method chaining.
         */
        fun trackExposures(enabled: Boolean): Builder {
            trackExposures = enabled
            return this
        }

        /**
         * Sets whether evaluations should be logged to the dedicated evaluations intake endpoint.
         *
         * Evaluation logging captures aggregated metrics about all flag evaluations, including
         * frequency, default values, and errors. This is enabled by default.
         *
         * @param enabled Whether to enable evaluation logging (default: true).
         * @return this [Builder] instance for method chaining.
         */
        fun trackEvaluations(enabled: Boolean): Builder {
            trackEvaluations = enabled
            return this
        }

        /**
         * Sets a custom endpoint URL for sending exposure events.
         *
         * By default, exposure events are sent to the standard Datadog intake endpoint.
         * Use this method to override the endpoint URL for testing or proxy purposes.
         *
         * @param endpoint The custom endpoint URL to use for exposure event uploads.
         * @return this [Builder] instance for method chaining.
         */
        fun useCustomExposureEndpoint(endpoint: String): Builder {
            customExposureEndpoint = endpoint
            return this
        }

        /**
         * Sets a custom endpoint URL for sending evaluation events.
         *
         * By default, evaluation events are sent to the standard Datadog intake endpoint.
         * Use this method to override the endpoint URL for testing or proxy purposes.
         *
         * @param endpoint The custom endpoint URL to use for evaluation event uploads.
         * @return this [Builder] instance for method chaining.
         */
        fun useCustomEvaluationEndpoint(endpoint: String): Builder {
            customEvaluationEndpoint = endpoint
            return this
        }

        /**
         * Sets the flush interval for aggregated evaluation events.
         *
         * Evaluation events are aggregated and flushed periodically.
         * Values outside the valid range (1-60 seconds) will be coerced to the nearest bound.
         *
         * @param intervalMs The flush interval in milliseconds (default: 10,000ms = 10 seconds).
         * @return this [Builder] instance for method chaining.
         */
        fun evaluationFlushInterval(intervalMs: Long): Builder {
            evaluationFlushIntervalMs = intervalMs.coerceIn(
                MIN_EVALUATION_FLUSH_INTERVAL_MS,
                MAX_EVALUATION_FLUSH_INTERVAL_MS
            )
            return this
        }

        /**
         * Sets a custom endpoint URL for fetching precomputed flag assignments.
         * If not called, flag assignments will be fetched from Datadog's default endpoint.
         *
         * @param endpoint The full endpoint URL, e.g., https://dd-flags-proxy.example.com/flags.
         *                 If null, the default endpoint will be used.
         * @return this [Builder] instance for method chaining.
         */
        fun useCustomFlagEndpoint(endpoint: String): Builder {
            customFlagEndpoint = endpoint
            return this
        }

        /**
         * Sets the maximum time to wait for the first evaluation context to become ready.
         *
         * This timeout covers the complete initialization operation. It includes loading cached data,
         * fetching assignments, reading the response body, decoding JSON, storing assignments, and publishing
         * the ready state. It does not change the HTTP client's timeout. The assignment operation continues after
         * this timeout and can update the client to [com.datadog.android.flags.model.FlagsClientState.Ready].
         *
         * The timeout applies to the first [FlagsClient.setEvaluationContext] call that starts an assignment
         * operation. That call consumes the timeout even if dispatch fails. An invalid experimentation opt-out
         * timestamp does not consume it. Later calls, including retries, have no timer.
         * Completing the first operation cancels its timer, even if a newer context is still loading.
         *
         * When the timeout expires, the client becomes
         * [com.datadog.android.flags.model.FlagsClientState.Stale] if matching cached assignments are available.
         * Otherwise, it becomes [com.datadog.android.flags.model.FlagsClientState.Error].
         *
         * A value of zero, or any negative value, disables the initialization timeout.
         *
         * @param timeoutMs The initialization timeout in milliseconds. The default is 5,000 milliseconds.
         * @return this [Builder] instance for method chaining.
         */
        fun initializationTimeout(timeoutMs: Long): Builder = apply {
            initializationTimeoutMs = timeoutMs.takeIf { it > 0 }
        }

        /**
         * Loads only the flags that match the given tags or key patterns.
         *
         * Tags match exactly and are case-sensitive; a flag matches if it has any of the tags. Key patterns are
         * whole-key globs where only `*` is special. Leading and trailing Unicode whitespace is trimmed from every
         * value, empty values are dropped, and duplicates are removed. A null list is treated as absent.
         *
         * Each list accepts at most 31 values after duplicates are removed, and each tag and key pattern is at most
         * 200 UTF-8 bytes after trimming. A selection over a limit, or one that contains a null value or an unpaired
         * UTF-16 surrogate, is not sent, and the full flag configuration is loaded. The server may also ignore a very
         * large selection (`too_many_values`), in which case the full flag configuration is loaded. Servers that do
         * not support flag selection, or have it disabled, return the full flag configuration without a warning.
         * A server reason that the SDK does not know is reported as `unknown`. With [useCustomFlagEndpoint], the proxy
         * must forward the `DD-Flag-Selection-Ignored` response header for an ignored selection to be reported.
         *
         * When the server applies the selection, flags outside it are not loaded, so evaluating them returns the
         * default value with [ErrorCode.FLAG_NOT_FOUND].
         *
         * The selection is fixed when the feature is enabled and applies to every [FlagsClient]. Flags cached under a
         * different selection are not loaded at startup; until the next successful fetch, a client starts without
         * cached flags. Calling this method again replaces the previous selection.
         *
         * @param tags The flag tags to load, or null for none.
         * @param keyPatterns The flag key patterns to load, or null for none.
         * @return this [Builder] instance for method chaining.
         */
        fun flagSelection(tags: List<String>?, keyPatterns: List<String>?): Builder = apply {
            flagSelection = FlagSelection(tags?.toList(), keyPatterns?.toList())
        }

        /**
         * Sets whether RUM evaluation logging is enabled.
         * This adds the result of evaluating a feature flag to the view.
         * Enabled by default.
         * @param enabled whether flag evaluations are added to views in RUM.
         * @return this [Builder] instance for method chaining.
         */
        fun rumIntegrationEnabled(enabled: Boolean): Builder {
            rumIntegrationEnabled = enabled
            return this
        }

        /**
         * Configures error handling behavior in debug builds.
         *
         * Controls how the SDK responds to misuse errors like duplicate client creation or
         * accessing non-existent clients.
         *
         * This setting has no impact on release builds. Release builds will always fail "gracefully".
         *
         * - **Debug (gracefulModeEnabled == false):** Crashes immediately to catch errors early
         * - **Debug (gracefulModeEnabled == true):** Logs to Android Logcat at ERROR level
         * - **Release:** Always uses graceful mode regardless of this setting
         *
         * @param enabled Whether to enable graceful mode in debug builds (default: true)
         * @return this [Builder] instance for method chaining.
         */
        fun gracefulModeEnabled(enabled: Boolean): Builder {
            gracefulModeEnabled = enabled
            return this
        }

        /**
         * Builds a [FlagsConfiguration] based on the current state of this Builder.
         * @return a new [FlagsConfiguration] instance.
         */
        fun build(): FlagsConfiguration = FlagsConfiguration(
            trackExposures = trackExposures,
            trackEvaluations = trackEvaluations,
            customExposureEndpoint = customExposureEndpoint,
            customEvaluationEndpoint = customEvaluationEndpoint,
            customFlagEndpoint = customFlagEndpoint,
            evaluationFlushIntervalMs = evaluationFlushIntervalMs,
            rumIntegrationEnabled = rumIntegrationEnabled,
            gracefulModeEnabled = gracefulModeEnabled,
            initializationTimeoutMs = initializationTimeoutMs,
            responseSigning = responseSigning,
            flagSelection = flagSelection,
            responseSigningFactory = responseSigningFactory,
            maxStaleAgeMs = maxStaleAgeMs
        )

        internal companion object {
            internal const val INVALID_MAX_STALE_AGE_MESSAGE =
                "maxStaleAge(%d) is ignored: the value must be greater than 0. The flags have no maximum stale age."
            private const val DEFAULT_EVALUATION_FLUSH_INTERVAL_MS = 10_000L // 10 seconds
            private const val MIN_EVALUATION_FLUSH_INTERVAL_MS = 1_000L // 1 second
            private const val MAX_EVALUATION_FLUSH_INTERVAL_MS = 60_000L // 60 seconds
        }
    }

    /**
     * Companion object for [FlagsConfiguration] providing factory methods and default instances.
     */
    internal companion object {
        /**
         * The default [FlagsConfiguration] instance.
         *
         * This configuration has:
         * - Exposure tracking enabled
         * - Evaluation tracking enabled
         * - No custom endpoint URL (uses standard Datadog intake)
         * - No custom flag endpoint URL (uses standard Datadog edge assignment endpoint)
         */
        internal val default = Builder().build()
    }
}
