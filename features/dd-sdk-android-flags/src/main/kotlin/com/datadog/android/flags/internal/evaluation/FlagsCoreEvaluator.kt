/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.FlagValueConverter
import com.datadog.android.flags.internal.PrecomputedFlagResolution
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.SplitFeature
import com.datadog.android.flags.internal.model.lookupKey
import com.datadog.android.flags.internal.rules.RulesAssignment
import com.datadog.android.flags.internal.rules.RulesErrorCode
import com.datadog.android.flags.internal.rules.RulesEvaluationContext
import com.datadog.android.flags.internal.rules.RulesEvaluator
import com.datadog.android.flags.internal.rules.RulesExperimentationOptOut
import com.datadog.android.flags.internal.rules.RulesHashes
import com.datadog.android.flags.internal.serialization.PortableContext
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.EvaluationError
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Precomputed
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Rules
import com.datadog.android.flags.internal.serialization.PortableFlagsConfigurationCodec
import com.datadog.android.flags.model.ErrorCode
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.internal.time.TimeProvider
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import org.json.JSONObject
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.DependencyEvaluation as SavedDependency

/**
 * Evaluates a portable configuration that the application provides, like the browser SDK's `DatadogCoreProvider`.
 *
 * As in the browser, the precomputed entry serves a context that it was computed for, and the rules entry serves
 * every other context: the rules are evaluated on the device.
 *
 * It only evaluates: it does no I/O or fetching, and it sends no exposures, evaluation events, logs or telemetry.
 * Like the browser, it checks that a precomputed entry acknowledges the experimentation opt-out policy of the context,
 * and it never reports a configuration as stale.
 *
 * Thread safety: all methods are thread-safe. [onEvent] runs on the thread that calls [setConfiguration], while the
 * evaluator holds its lock, so events arrive in installation order. It must be fast, and it must not wait for
 * another thread that uses this evaluator.
 *
 * @param codec decodes the portable configuration.
 * @param experimentationOptOutMode how the context's `dd_experimentation_opt_out_at` member is used. Like the browser's
 * option, it defaults to [ExperimentationOptOutMode.DISABLED].
 * @param timeProvider gives the device time of a rules evaluation, like the browser's `timeStampNow`.
 * @param onEvent receives the events that a configuration installation causes.
 */
@Suppress("TooManyFunctions") // Like the browser's core provider: one function for each step and kind of result.
internal class FlagsCoreEvaluator(
    private val codec: PortableFlagsConfigurationCodec = PortableFlagsConfigurationCodec(),
    private val experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
    private val timeProvider: TimeProvider = DefaultTimeProvider(),
    private val onEvent: (Event) -> Unit
) {
    private val lock = Any()
    private var installed: Installed? = null
    private var context: JsonObject? = null

    // How many installed configurations had no identity, for the browser's fallback ID.
    private var fallbackIdCount = 0

    /**
     * Installs the portable configuration [wire] in place of the previous one, and gives it an ID, as the browser's
     * `computeConfigurationId` does: the MD5 digest of [PortableFlagsConfigurationCodec.identity], in lowercase hex.
     * The identity leaves out what changes from one fetch of the same configuration to the next, so an unchanged
     * configuration keeps its ID. When the configuration has no identity, the ID is `core-configuration-<n>`, a new
     * one for each such configuration, as in the browser.
     *
     * Like the browser, the evaluator also installs a [wire] that it cannot decode. That configuration carries the
     * decoding error, so every evaluation then returns [ErrorCode.PARSE_ERROR] with the error's message.
     *
     * When a context is set, the installation emits [Event.Error] if the configuration cannot evaluate that context.
     * Otherwise it emits [Event.Ready], if the evaluator could not evaluate the context before, then
     * [Event.ConfigurationChanged].
     */
    fun setConfiguration(wire: String) {
        setConfiguration(codec.decode(wire))
    }

    /**
     * Installs [configuration], like the browser's `setConfiguration`, which takes a decoded configuration. A fetch
     * gives one, and so does [PortableFlagsConfigurationCodec.decode]. It works as [setConfiguration] does for a
     * string, with the same ID and events.
     */
    fun setConfiguration(configuration: PortableFlagsConfiguration) {
        val digest = codec.identity(configuration)?.let { RulesHashes.md5Hex(it) }
        synchronized(lock) {
            val configurationId = digest ?: "core-configuration-${++fallbackIdCount}"
            install(Installed(configuration, configurationId))
        }
    }

    /** The installed configuration, like the browser's `getConfiguration`, or null before the first one. */
    val configuration: PortableFlagsConfiguration?
        get() = synchronized(lock) { installed?.configuration }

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
     * [com.datadog.android.flags.FlagsClient.resolve]. It returns the details of [evaluate].
     */
    fun <T : Any> resolve(flagKey: String, defaultValue: T): ResolutionDetails<T> =
        evaluate(flagKey, defaultValue).details

    /**
     * Evaluates [flagKey] as the type of [defaultValue], like the browser's `resolve`, with what an OpenFeature provider
     * needs to track the evaluation. An error result has the default value and the reason `ERROR`.
     */
    fun <T : Any> evaluate(flagKey: String, defaultValue: T): Evaluation<T> {
        val (current, currentContext) = synchronized(lock) { installed to context }
        if (currentContext == null) return failure(flagKey, defaultValue, NO_CONTEXT)
        return evaluate(current, flagKey, defaultValue, currentContext)
    }

    /**
     * Evaluates [flagKey] for [context], like [evaluate] for the context of [setContext]. The browser's `resolve`
     * evaluates the context that OpenFeature passes, so an OpenFeature provider calls this function. Like the browser,
     * it removes `dd_assignment_token` from [context] first.
     */
    fun <T : Any> evaluate(flagKey: String, defaultValue: T, context: JsonObject): Evaluation<T> {
        val current = synchronized(lock) { installed }
        return evaluate(current, flagKey, defaultValue, PortableContext.withoutAssignmentToken(context))
    }

    private fun <T : Any> evaluate(
        current: Installed?,
        flagKey: String,
        defaultValue: T,
        context: JsonObject
    ): Evaluation<T> {
        val evaluation = when (val selection = select(current, context)) {
            is Selection.Precomputed -> evaluatePrecomputed(selection.precomputed, flagKey, defaultValue)
            is Selection.Rules -> evaluateRules(selection.rules, flagKey, defaultValue, context)
            is Selection.Unavailable -> failure(flagKey, defaultValue, selection.error)
        }
        return withConfigurationId(evaluation, current?.configurationId)
    }

    private fun install(next: Installed) {
        val previous = installed
        installed = next
        val currentContext = context ?: return
        val couldEvaluate = select(previous, currentContext) !is Selection.Unavailable
        when (val selection = select(next, currentContext)) {
            is Selection.Unavailable -> onEvent(Event.Error(selection.error.errorCode, selection.error.errorMessage))
            else -> {
                if (!couldEvaluate) onEvent(Event.Ready)
                onEvent(Event.ConfigurationChanged)
            }
        }
    }

    // region Selection

    /** The browser's `selectFlagsConfiguration`, step by step, in its order. */
    private fun select(configuration: Installed?, requested: JsonObject): Selection {
        // 1. The opt-out policy. An invalid `dd_experimentation_opt_out_at` is INVALID_CONTEXT before anything else.
        val policy = PrecomputedOptOut.policy(requested, experimentationOptOutMode)
            ?: return Selection.Unavailable(INVALID_OPT_OUT)
        val optedOut = policy as? PrecomputedOptOut.Policy.OptedOut
        val precomputed = configuration?.precomputed
        val savedContext = configuration?.savedContext
        // 3. The precomputed entry, when it was computed for this context. An opted-out subject needs assignments
        //    computed for that subject, so an entry without a context cannot serve it, and the entry must acknowledge
        //    the opt-out.
        val matchesContext = savedContext == null ||
            JavaScriptContextEquality.equal(savedContext, comparedContext(savedContext, requested))
        val servesPrecomputed = precomputed != null && matchesContext &&
            (optedOut == null || savedContext != null) &&
            ExperimentationOptOut.acknowledges(configuration.evaluationOptions, optedOut?.mode, optedOut?.cutoff)
        val rules = configuration?.rules
        val parseError = configuration?.parseError
        return when {
            // 2. No configuration.
            configuration == null -> Selection.Unavailable(NO_CONFIGURATION)
            servesPrecomputed -> Selection.Precomputed(precomputed)
            // 4. The rules, which serve every other context.
            rules != null -> Selection.Rules(rules)
            // 5. An opted-out subject that the precomputed entry cannot serve.
            optedOut != null && precomputed != null -> Selection.Unavailable(OPT_OUT_MISMATCH)
            // 6. The message of the first error of configurationError, rulesError and precomputedError.
            parseError != null -> Selection.Unavailable(parseError)
            // 7. A precomputed entry for another context.
            precomputed != null -> Selection.Unavailable(CONTEXT_MISMATCH)
            // 8. Nothing usable.
            else -> Selection.Unavailable(NO_USABLE_CAPABILITY)
        }
    }

    /**
     * The requested context as the browser compares it with [savedContext]. The browser saves an anonymous context
     * without `targetingKey`, but OpenFeature on Android has no unset targeting key: its provider sends an empty one.
     * So when [savedContext] has no targeting key, an empty requested one is left out of the comparison. A context
     * saved with an empty targeting key still needs one, and the rules still evaluate the empty key.
     */
    private fun comparedContext(savedContext: JsonObject, requested: JsonObject): JsonObject {
        val targetingKey = requested.get(PortableContext.TARGETING_KEY)
        val isUnset = !savedContext.has(PortableContext.TARGETING_KEY) && targetingKey is JsonPrimitive &&
            targetingKey.isString && targetingKey.asString.isEmpty()
        if (!isUnset) return requested
        // A shallow copy: the comparison only reads the members.
        return JsonObject().also { copy ->
            requested.entrySet().forEach { (key, value) ->
                if (key != PortableContext.TARGETING_KEY) copy.add(key, value)
            }
        }
    }

    // endregion

    // region Precomputed entry

    private fun <T : Any> evaluatePrecomputed(
        precomputed: Precomputed,
        flagKey: String,
        defaultValue: T
    ): Evaluation<T> {
        val assignments = precomputed.assignments
        val consent = assignments.observeFullEvaluationData
        val key = assignments.obfuscation.lookupKey(flagKey)
        val flagError = key?.let { precomputed.flagErrors[it] }
        val evaluationError = key?.let { precomputed.evaluationErrors[it] }
        val flag = key?.let { assignments.flags[it] }
        val savedDependencies = key?.let { precomputed.dependencyEvaluations[it] }.orEmpty()
        return when {
            flagError != null -> failure(flagKey, defaultValue, ErrorCode.PARSE_ERROR, flagError, consent)

            evaluationError != null ->
                when (val binding = bindDependencies(precomputed, evaluationError.dependencyEvaluations, false)) {
                    is DependencyBinding.Invalid ->
                        failure(flagKey, defaultValue, ErrorCode.PARSE_ERROR, binding.message, consent)

                    is DependencyBinding.Bound -> serverError(flagKey, defaultValue, evaluationError, consent)
                        .copy(dependencies = binding.dependencies)
                }

            flag == null -> failure(flagKey, defaultValue, ErrorCode.FLAG_NOT_FOUND, NOT_FOUND, consent)

            else -> {
                when (val binding = bindDependencies(precomputed, savedDependencies, true)) {
                    is DependencyBinding.Invalid ->
                        failure(flagKey, defaultValue, ErrorCode.PARSE_ERROR, binding.message, consent)

                    is DependencyBinding.Bound -> served(flagKey, defaultValue, flag, consent).let { result ->
                        // A type mismatch serves no value, so no prerequisite is on the served path.
                        val onServedPath = result.errorCode == null
                        val dependencies = binding.dependencies.map {
                            it.copy(isSelected = it.isSelected && onServedPath)
                        }
                        result.copy(dependencies = dependencies)
                    }
                }
            }
        }
    }

    /**
     * The browser's `bindPrecomputedDependencyEvaluations`, as the iOS core does: the prerequisites of a flag, in the
     * server's order, each with its top-level assignment or its error code. When the dependency evaluations do not
     * agree with the other flags, the flag reads as a parse error with the browser's message:
     * - a dependency must not have an invalid top-level error record;
     * - a successful dependency must have its own top-level assignment;
     * - a flag that serves a value ([isServed]) cannot have a failed dependency.
     *
     * A server error record serves no value, so none of its prerequisites is on the served path. In an obfuscated
     * configuration, a dependency key is encrypted with the key of its root flag, which the core does not decrypt: only
     * the last rule applies, and the flag has no prerequisites to track.
     */
    private fun bindDependencies(
        precomputed: Precomputed,
        evaluations: List<SavedDependency>,
        isServed: Boolean
    ): DependencyBinding {
        val obfuscated = precomputed.assignments.obfuscation != null
        val error = evaluations.firstNotNullOfOrNull { evaluation ->
            val keyError = if (obfuscated) null else bindingError(precomputed, evaluation)
            keyError ?: FAILED_DEPENDENCY.takeIf { evaluation is SavedDependency.Error && isServed }
        }
        return when {
            error != null -> DependencyBinding.Invalid(error)
            obfuscated -> DependencyBinding.Bound(emptyList())
            else -> DependencyBinding.Bound(evaluations.map { boundDependency(precomputed, it, isServed) })
        }
    }

    private fun bindingError(precomputed: Precomputed, evaluation: SavedDependency): String? {
        val flagKey = evaluation.flagKey
        val flagError = precomputed.flagErrors[flagKey]
        return when {
            flagKey in precomputed.invalidEvaluationErrorKeys -> INVALID_SERVER_ERROR
            evaluation is SavedDependency.Error -> null
            flagError != null -> flagError.ifEmpty { INVALID_FLAG }
            flagKey in precomputed.evaluationErrors || precomputed.assignments.flags[flagKey] == null ->
                MISSING_DEPENDENCY_ASSIGNMENT
            else -> null
        }
    }

    private fun boundDependency(
        precomputed: Precomputed,
        evaluation: SavedDependency,
        isServed: Boolean
    ): DependencyEvaluation = when (evaluation) {
        is SavedDependency.Error -> DependencyEvaluation(
            flagKey = evaluation.flagKey,
            flag = null,
            errorCode = evaluation.errorCode,
            isSelected = false
        )

        is SavedDependency.Success -> DependencyEvaluation(
            flagKey = evaluation.flagKey,
            flag = precomputed.assignments.flags[evaluation.flagKey],
            errorCode = null,
            isSelected = evaluation.isPresentInAssignment && isServed
        )
    }

    /** The outcome of [bindDependencies]. */
    private sealed interface DependencyBinding {
        data class Bound(val dependencies: List<DependencyEvaluation>) : DependencyBinding
        data class Invalid(val message: String) : DependencyBinding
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
    ): Evaluation<T> = if (error.errorCode == ErrorCode.GENERAL.name) {
        failure(flagKey, defaultValue, ErrorCode.GENERAL, error.errorMessage ?: SERVER_ERROR, consent)
    } else {
        failure(flagKey, defaultValue, ErrorCode.PARSE_ERROR, INVALID_SERVER_ERROR, consent)
    }

    // endregion

    // region Rules entry

    /**
     * Evaluates [flagKey] with the evaluator that the rules entry prepared, like the browser's
     * `evaluateRulesBasedConfiguration`. Like the browser, it reads the subject's opt-out policy from [context] again,
     * for the evaluator. The context has no assignment token: [setContext] removed it.
     */
    private fun <T : Any> evaluateRules(
        rules: Rules,
        flagKey: String,
        defaultValue: T,
        context: JsonObject
    ): Evaluation<T> {
        val consent = rules.configuration.observeFullEvaluationData
        val subject = RulesEvaluationContext.fromJson(context)
        // The selection already checked the timestamp with the same parser, so the policy is not null here.
        val optOut = RulesExperimentationOptOut.of(experimentationOptOutMode, subject)
            ?: return failure(flagKey, defaultValue, INVALID_OPT_OUT, consent)
        val evaluationTimeMs = timeProvider.getDeviceTimestampMillis()
        val evaluation = rules.evaluator.evaluate(flagKey, defaultValue, subject, evaluationTimeMs, optOut)
        val errorCode = evaluation.errorCode
        val assignment = evaluation.assignment
        val result = when {
            errorCode != null -> failure(
                flagKey,
                defaultValue,
                errorCode.toErrorCode(),
                evaluation.errorMessage ?: errorCode.name,
                consent,
                exactErrorCode = errorCode.name
            )

            // No allocation serves the subject: the default value with the reason DEFAULT, as in the browser.
            assignment == null -> Evaluation(
                ResolutionDetails(
                    value = defaultValue,
                    reason = ResolutionReason.DEFAULT,
                    flagMetadata = mapOf(OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY to consent)
                ),
                flag = null,
                errorCode = null
            )

            else -> served(flagKey, defaultValue, assignment.toFlag(consent), consent)
        }
        // Like the browser, every prerequisite that the evaluation reached comes with the result, failed ones too.
        val dependencies = evaluation.dependencies.map { dependency ->
            DependencyEvaluation(
                flagKey = dependency.flagKey,
                flag = dependency.assignment?.toFlag(consent),
                errorCode = dependency.errorCode?.name,
                isSelected = assignment?.dependencyKeys?.contains(dependency.flagKey) == true
            )
        }
        return result.copy(dependencies = dependencies)
    }

    // endregion

    // region Results

    /**
     * A served value, with the same details as [com.datadog.android.flags.FlagsClient.resolve]: the metadata of
     * [PrecomputedFlagResolution], with the hook features of the split.
     */
    private fun <T : Any> served(
        flagKey: String,
        defaultValue: T,
        flag: PrecomputedFlag,
        consent: Boolean
    ): Evaluation<T> = FlagValueConverter.convert(flag.variationValue, flag.variationType, defaultValue::class).fold(
        onSuccess = {
            val details = PrecomputedFlagResolution.success(flag, it, consent, internalLogger = null)
            Evaluation(details, flag, null, reason = flag.reason.ifBlank { details.reason?.name })
        },
        onFailure = { exception ->
            val error = PrecomputedFlagResolution.readError(
                flagKey,
                defaultValue,
                flag.variationValue,
                exception,
                internalLogger = null
            )
            failure(flagKey, defaultValue, error.errorCode, error.errorMessage, consent)
        }
    )

    private fun <T : Any> failure(
        flagKey: String,
        defaultValue: T,
        error: ConfigurationError,
        consent: Boolean = false
    ): Evaluation<T> = failure(flagKey, defaultValue, error.errorCode, error.errorMessage, consent)

    @Suppress("LongParameterList") // The exact code differs from the public one only for TARGETING_KEY_MISSING.
    private fun <T : Any> failure(
        flagKey: String,
        defaultValue: T,
        errorCode: ErrorCode,
        errorMessage: String,
        consent: Boolean,
        exactErrorCode: String = errorCode.name
    ): Evaluation<T> = Evaluation(
        PrecomputedFlagResolution.error(flagKey, defaultValue, errorCode, errorMessage, consent),
        flag = null,
        errorCode = exactErrorCode
    )

    /**
     * The browser's `withCoreConfigurationId`: only a served value of an allocation that logs exposures carries the
     * configuration ID. The exposure cache keys an exposure with it, so the same assignment from a changed
     * configuration is a new exposure, and a refetch of the same configuration is not.
     */
    private fun <T : Any> withConfigurationId(evaluation: Evaluation<T>, configurationId: String?): Evaluation<T> {
        val logsExposure = evaluation.flag?.doLog == true && evaluation.details.variant != null
        val identified = evaluation.copy(configurationId = configurationId)
        return if (configurationId == null || !logsExposure) {
            identified
        } else {
            val metadata = evaluation.details.flagMetadata + (CONFIGURATION_ID_METADATA_KEY to configurationId)
            identified.copy(details = evaluation.details.copy(flagMetadata = metadata))
        }
    }

    // endregion

    /**
     * One evaluation, with what an OpenFeature provider needs to track it.
     *
     * @param T the type of the default value.
     * @param details the result. A served value of an allocation that logs exposures has the configuration ID under
     * [CONFIGURATION_ID_METADATA_KEY], as in the browser.
     * @param flag the assignment that served the value, or null when the result is the default value. For the rules
     * entry, it holds the selected allocation, split and variation, and the configuration's consent.
     * @param errorCode the OpenFeature error code of a failed evaluation, or null. [ErrorCode] has no
     * `TARGETING_KEY_MISSING`, so for that code [details] has [ErrorCode.INVALID_CONTEXT], the closest code.
     * @param reason the exact reason, as the browser reports it. [ResolutionReason] has no case for an unknown or
     * future reason, such as the `UNKNOWN` of a rules split without a known reason, so [details] has none then.
     * @param dependencies the prerequisite flags of the evaluation: for the rules entry, the ones that the evaluation
     * reached, in the order their evaluation completed; for the precomputed entry, the server's `dependencyEvaluations`
     * of the flag, in the server's order.
     * @param configurationId the ID of the installed configuration, also when [details] does not carry it: a
     * prerequisite that logs exposures needs it when the requested flag does not.
     */
    data class Evaluation<T : Any>(
        val details: ResolutionDetails<T>,
        val flag: PrecomputedFlag?,
        val errorCode: String?,
        val reason: String? = details.reason?.name,
        val dependencies: List<DependencyEvaluation> = emptyList(),
        val configurationId: String? = null
    )

    /**
     * One prerequisite flag of an evaluation, as the browser's dependency evaluations describe it.
     *
     * @param flagKey the key of the prerequisite flag.
     * @param flag its assignment, or null when it failed or no allocation served it.
     * @param errorCode the exact error code when it failed, or null.
     * @param isSelected whether the served allocation of the requested flag selected it: its exposure then belongs
     * to that assignment, as the browser's `isPresentInAssignment`.
     */
    data class DependencyEvaluation(
        val flagKey: String,
        val flag: PrecomputedFlag?,
        val errorCode: String?,
        val isSelected: Boolean
    ) {
        /** The `HOOK` features of the prerequisite's split, as the requested flag's metadata holds its own. */
        val hookFeatures: Map<String, Any>
            get() = flag?.features.orEmpty()
                .filter { SplitFeature.DESTINATION_HOOK in it.destinations }
                .associate { it.key to it.value }
    }

    /** An event that a configuration installation causes. */
    sealed class Event {
        /** The evaluator can now evaluate the current context, and could not before this installation. */
        data object Ready : Event()

        /** A configuration that can evaluate the current context was installed. */
        data object ConfigurationChanged : Event()

        /**
         * The installed configuration cannot evaluate the current context, for the reason in [errorCode]. Like the
         * browser's error event, it has the message that [setContext] returns for that context.
         */
        data class Error(val errorCode: ErrorCode, val errorMessage: String) : Event()
    }

    /** Why the evaluator cannot evaluate the current context. */
    data class ConfigurationError(val errorCode: ErrorCode, val errorMessage: String)

    /** An installed configuration and its ID. */
    private class Installed(val configuration: PortableFlagsConfiguration, val configurationId: String) {
        val precomputed: Precomputed? = configuration.precomputed
        val rules: Rules? = configuration.rules

        // The decoding error that the browser reports first: the string's, then the rules', then the precomputed's.
        val parseError: ConfigurationError? =
            (configuration.configurationError ?: configuration.rulesError ?: configuration.precomputedError)
                ?.let { ConfigurationError(ErrorCode.PARSE_ERROR, it.message) }

        // Precomputed.context returns a new copy on each read, so read it once.
        val savedContext: JsonObject? = precomputed?.context

        // The server's acknowledgement of the opt-out policy. It does not change, so read it once.
        val evaluationOptions: JsonObject? = precomputed?.let { PrecomputedOptOut.evaluationOptions(it.response) }
    }

    private sealed class Selection {
        class Precomputed(val precomputed: PortableFlagsConfiguration.Precomputed) : Selection()

        class Rules(val rules: PortableFlagsConfiguration.Rules) : Selection()

        class Unavailable(val error: ConfigurationError) : Selection()
    }

    internal companion object {
        /** The flag metadata key of the configuration ID, as in the browser's `DatadogCoreProvider`. */
        const val CONFIGURATION_ID_METADATA_KEY: String = "__dd_core_configuration_id"

        private const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY = "__dd_observe_full_evaluation_data"
        private const val NOT_FOUND = "Flag not found"
        private const val SERVER_ERROR = "The server could not evaluate the flag"
        private const val INVALID_SERVER_ERROR = "Invalid precomputed flag evaluation error"

        // The browser's messages of dependency evaluations that do not bind.
        private const val INVALID_FLAG = "Invalid precomputed flag configuration"
        private const val FAILED_DEPENDENCY = "Successful root assignment contains a failed dependency evaluation"
        private const val MISSING_DEPENDENCY_ASSIGNMENT =
            "Successful dependency evaluation is missing its top-level assignment"
        private val INVALID_OPT_OUT =
            ConfigurationError(ErrorCode.INVALID_CONTEXT, ExperimentationOptOut.INVALID_CONTEXT_MESSAGE)
        private val OPT_OUT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed configuration must match the opted-out subject and acknowledge experimentation opt-out"
        )
        private val NO_CONTEXT = ConfigurationError(ErrorCode.PROVIDER_NOT_READY, "No evaluation context has been set")
        private val NO_CONFIGURATION =
            ConfigurationError(ErrorCode.PROVIDER_NOT_READY, "No flags configuration has been set")
        private val NO_USABLE_CAPABILITY =
            ConfigurationError(ErrorCode.PARSE_ERROR, "Flags configuration contains no usable capability")
        private val CONTEXT_MISMATCH = ConfigurationError(
            ErrorCode.INVALID_CONTEXT,
            "Precomputed flags configuration does not match the current context"
        )

        /** The public code of an evaluator error. [ErrorCode] has no `TARGETING_KEY_MISSING`. */
        private fun RulesErrorCode.toErrorCode(): ErrorCode = when (this) {
            RulesErrorCode.FLAG_NOT_FOUND -> ErrorCode.FLAG_NOT_FOUND
            RulesErrorCode.PARSE_ERROR -> ErrorCode.PARSE_ERROR
            RulesErrorCode.TYPE_MISMATCH -> ErrorCode.TYPE_MISMATCH
            RulesErrorCode.TARGETING_KEY_MISSING, RulesErrorCode.INVALID_CONTEXT -> ErrorCode.INVALID_CONTEXT
            RulesErrorCode.GENERAL -> ErrorCode.GENERAL
        }

        /**
         * The assignment of a rules evaluation, as the precomputed flag that the client's results and the tracking
         * read: the keys, the variation, the reason, `doLog`, the serial ID, the split's features and the
         * configuration's consent for full evaluation data.
         */
        private fun RulesAssignment.toFlag(observeFullEvaluationData: Boolean): PrecomputedFlag = PrecomputedFlag(
            variationType = RulesEvaluator.typeName(variationType),
            variationValue = variationValue,
            doLog = doLog,
            allocationKey = allocationKey,
            variationKey = variationKey,
            extraLogging = JSONObject(),
            reason = reason.name,
            serialId = serialId?.toLong(),
            observeFullEvaluationData = observeFullEvaluationData,
            features = features
        )
    }
}
