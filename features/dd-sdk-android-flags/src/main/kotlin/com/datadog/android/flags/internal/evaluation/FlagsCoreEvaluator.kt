/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.FlagValueConverter
import com.datadog.android.flags.internal.PrecomputedFlagResolution
import com.datadog.android.flags.internal.model.lookupKey
import com.datadog.android.flags.internal.serialization.PortableContext
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.EvaluationError
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Failure
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Precomputed
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.google.gson.JsonObject

/**
 * Evaluates a portable precomputed configuration that the application provides, like the browser SDK's
 * `DatadogCoreProvider`.
 *
 * It only evaluates: it does no I/O or fetching, and it sends no exposures, evaluation events, logs or telemetry.
 * It does not evaluate rules. Like the browser, it checks that a configuration acknowledges the experimentation
 * opt-out policy of the context, and it never reports a configuration as stale.
 *
 * Thread safety: all methods are thread-safe. [onEvent] runs on the thread that calls [setConfiguration], while the
 * evaluator holds its lock, so events arrive in installation order. It must be fast, and it must not wait for
 * another thread that uses this evaluator.
 *
 * @param codec decodes the portable configuration.
 * @param experimentationOptOutMode how the context's `dd_experimentation_opt_out_at` member is used. Like the browser's
 * option, it defaults to [ExperimentationOptOutMode.DISABLED].
 * @param onEvent receives the events that a configuration installation causes.
 */
internal class FlagsCoreEvaluator(
    private val codec: PortableFlagsConfigurationCodec = PortableFlagsConfigurationCodec(),
    private val experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
    private val onEvent: (Event) -> Unit
) {
    private val lock = Any()
    private var installed: Installed? = null
    private var context: JsonObject? = null

    /**
     * Installs the portable configuration [wire] in place of the previous one.
     *
     * Like the browser, the evaluator also installs a [wire] that it cannot decode. That configuration carries the
     * decoding error, so every evaluation then returns [ErrorCode.PARSE_ERROR] with the error's message.
     *
     * When a context is set, the installation emits [Event.Error] if the configuration cannot evaluate that context.
     * Otherwise it emits [Event.Ready], if the evaluator could not evaluate the context before, then
     * [Event.ConfigurationChanged].
     */
    fun setConfiguration(wire: String) {
        val decoded = codec.decode(wire)
        val parseError = decoded.failure?.let { ConfigurationError(ErrorCode.PARSE_ERROR, parseErrorMessage(it)) }
        install(Installed(decoded.precomputed, parseError))
    }

    /**
     * Sets the evaluation context, for the OpenFeature `initialize` and `onContextChange` calls. It emits no event.
     *
     * @param context the targeting key and the attributes at the top level, like a saved precomputed context. Like the
     * browser, the core removes `dd_assignment_token` first: it is a credential, not a targeting attribute.
     * @return why the installed configuration cannot evaluate [context], or null when it can.
     */
    fun setContext(context: JsonObject): ConfigurationError? {
        val detached = PortableContext.withoutAssignmentToken(context)
        return synchronized(lock) {
            this.context = detached
            (select(installed, detached) as? Selection.Unavailable)?.error
        }
    }

    /**
     * Resolves [flagKey] as the type of [defaultValue], with the same types and results as
     * [com.datadog.android.flags.FlagsClient.resolve].
     */
    fun <T : Any> resolve(flagKey: String, defaultValue: T): ResolutionDetails<T> {
        val (current, currentContext) = synchronized(lock) { installed to context }
        val selection = currentContext?.let { select(current, it) } ?: Selection.Unavailable(NO_CONTEXT)
        return when (selection) {
            is Selection.Evaluable -> resolveFlag(selection.precomputed, flagKey, defaultValue)
            is Selection.Unavailable -> PrecomputedFlagResolution.error(
                flagKey,
                defaultValue,
                selection.error.errorCode,
                selection.error.errorMessage,
                observeFullEvaluationData = false
            )
        }
    }

    private fun install(next: Installed) {
        synchronized(lock) {
            val previous = installed
            installed = next
            val currentContext = context ?: return
            val couldEvaluate = select(previous, currentContext) is Selection.Evaluable
            when (val selection = select(next, currentContext)) {
                is Selection.Unavailable -> onEvent(Event.Error(selection.error.errorCode))
                is Selection.Evaluable -> {
                    if (!couldEvaluate) onEvent(Event.Ready)
                    onEvent(Event.ConfigurationChanged)
                }
            }
        }
    }

    /** Like the browser's `selectFlagsConfiguration`, without rules, and in the same order. */
    private fun select(configuration: Installed?, requested: JsonObject): Selection {
        val policy = PrecomputedOptOut.policy(requested, experimentationOptOutMode)
            ?: return Selection.Unavailable(INVALID_OPT_OUT)
        val precomputed = configuration?.precomputed
        val savedContext = configuration?.savedContext
        val parseError = configuration?.parseError
        val optedOut = policy is PrecomputedOptOut.Policy.OptedOut
        val evaluable = precomputed != null &&
            // A saved configuration with no context matches any context, but not an opted-out subject.
            (savedContext == null || JavaScriptContextEquality.equal(savedContext, requested)) &&
            (!optedOut || savedContext != null) &&
            PrecomputedOptOut.acknowledges(configuration.evaluationOptions, policy)
        return when {
            configuration == null -> Selection.Unavailable(NO_CONFIGURATION)
            evaluable -> Selection.Evaluable(precomputed)
            optedOut && precomputed != null -> Selection.Unavailable(OPT_OUT_MISMATCH)
            parseError != null -> Selection.Unavailable(parseError)
            precomputed == null -> Selection.Unavailable(NO_USABLE_CAPABILITY)
            else -> Selection.Unavailable(CONTEXT_MISMATCH)
        }
    }

    private fun <T : Any> resolveFlag(
        precomputed: Precomputed,
        flagKey: String,
        defaultValue: T
    ): ResolutionDetails<T> {
        val assignments = precomputed.assignments
        val consent = assignments.observeFullEvaluationData
        val key = assignments.obfuscation.lookupKey(flagKey)
        val flagError = key?.let { precomputed.flagErrors[it] }
        val evaluationError = key?.let { precomputed.evaluationErrors[it] }
        val flag = key?.let { assignments.flags[it] }
        return when {
            flagError != null ->
                PrecomputedFlagResolution.error(flagKey, defaultValue, ErrorCode.PARSE_ERROR, flagError, consent)

            evaluationError != null -> serverError(flagKey, defaultValue, evaluationError, consent)

            flag == null ->
                PrecomputedFlagResolution.error(flagKey, defaultValue, ErrorCode.FLAG_NOT_FOUND, NOT_FOUND, consent)

            else -> FlagValueConverter.convert(flag.variationValue, flag.variationType, defaultValue::class).fold(
                onSuccess = { PrecomputedFlagResolution.success(flag, it, consent, internalLogger = null) },
                onFailure = { exception ->
                    val error = PrecomputedFlagResolution.readError(
                        flagKey,
                        defaultValue,
                        flag.variationValue,
                        exception,
                        internalLogger = null
                    )
                    PrecomputedFlagResolution.error(flagKey, defaultValue, error.errorCode, error.errorMessage, consent)
                }
            )
        }
    }

    /**
     * Like the browser, a flag that the server could not evaluate returns the default value, the reason `ERROR` and the
     * server's error code, not `FLAG_NOT_FOUND`. The browser accepts only the code `GENERAL`: with another code, the
     * record is invalid, and the flag returns `PARSE_ERROR`. The codec keeps only valid records, so this is a guard.
     */
    private fun <T : Any> serverError(
        flagKey: String,
        defaultValue: T,
        error: EvaluationError,
        consent: Boolean
    ): ResolutionDetails<T> = if (error.errorCode == ErrorCode.GENERAL.name) {
        val message = error.errorMessage ?: SERVER_ERROR
        PrecomputedFlagResolution.error(flagKey, defaultValue, ErrorCode.GENERAL, message, consent)
    } else {
        PrecomputedFlagResolution.error(flagKey, defaultValue, ErrorCode.PARSE_ERROR, INVALID_SERVER_ERROR, consent)
    }

    // The first message is the browser's. For an invalid precomputed entry, the browser has a message for each check.
    private fun parseErrorMessage(failure: Failure): String = when (failure) {
        Failure.INVALID_ENVELOPE -> "Invalid flags configuration wire format"
        Failure.INVALID_PRECOMPUTED -> "Invalid precomputed flags configuration"
        Failure.UNSUPPORTED_RULES -> "Rules flags configurations are not supported"
    }

    /** An event that a configuration installation causes. */
    sealed class Event {
        /** The evaluator can now evaluate the current context, and could not before this installation. */
        data object Ready : Event()

        /** A configuration that can evaluate the current context was installed. */
        data object ConfigurationChanged : Event()

        /** The installed configuration cannot evaluate the current context, for the reason in [errorCode]. */
        data class Error(val errorCode: ErrorCode) : Event()
    }

    /** Why the evaluator cannot evaluate the current context. */
    data class ConfigurationError(val errorCode: ErrorCode, val errorMessage: String)

    /** [parseError] is the decoding error of a configuration that the evaluator could not decode. */
    private class Installed(val precomputed: Precomputed?, val parseError: ConfigurationError?) {
        // Precomputed.context returns a new copy on each read, so read it once.
        val savedContext: JsonObject? = precomputed?.context

        // The server's acknowledgement of the opt-out policy. It does not change, so read it once.
        val evaluationOptions: JsonObject? = precomputed?.let { PrecomputedOptOut.evaluationOptions(it.response) }
    }

    private sealed class Selection {
        class Evaluable(val precomputed: Precomputed) : Selection()

        class Unavailable(val error: ConfigurationError) : Selection()
    }

    private companion object {
        const val NOT_FOUND = "Flag not found"
        const val SERVER_ERROR = "The server could not evaluate the flag"
        const val INVALID_SERVER_ERROR = "Invalid precomputed flag evaluation error"
        val INVALID_OPT_OUT =
            ConfigurationError(ErrorCode.INVALID_CONTEXT, ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)
        val OPT_OUT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed configuration must match the opted-out subject and acknowledge experimentation opt-out"
        )
        val NO_CONTEXT = ConfigurationError(ErrorCode.PROVIDER_NOT_READY, "No evaluation context has been set")
        val NO_CONFIGURATION = ConfigurationError(ErrorCode.PROVIDER_NOT_READY, "No flags configuration has been set")
        val NO_USABLE_CAPABILITY =
            ConfigurationError(ErrorCode.PARSE_ERROR, "Flags configuration contains no usable capability")
        val CONTEXT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed flags configuration does not match the current context"
        )
    }
}
