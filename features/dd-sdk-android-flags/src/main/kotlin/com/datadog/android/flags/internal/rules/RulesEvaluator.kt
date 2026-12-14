/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.FlagValueConverter
import com.datadog.android.flags.internal.TypeMismatchException
import com.datadog.android.flags.internal.model.VariationType
import kotlin.reflect.KClass

/**
 * Evaluates the flags of a rules-based configuration on the device, as the browser SDK and the server's evaluator
 * do. It only evaluates: it does no I/O, and it sends no exposures, evaluation events, logs or telemetry.
 *
 * Each evaluation uses one configuration (this instance), one context and one clock reading, also for the
 * prerequisite flags of dependent-flag conditions.
 *
 * The value is read as the type of the default value, with the rules of the precomputed flags
 * ([FlagValueConverter]), so both modes return the same value: Boolean, String, Int, Double, JSONObject, Map, or Any
 * for a JSON object or array. An integer or numeric flag reads as Int only without loss, so `3.0` reads as `3` and
 * `2.5` is a type mismatch. An integer flag can hold any 64-bit integer.
 *
 * Thread-safe: concurrent evaluations can share one instance.
 *
 * @param configuration the decoded configuration of the client rules endpoint.
 */
internal class RulesEvaluator(configuration: RulesConfiguration) {

    private val prepared = RulesPreparedConfiguration(configuration)

    /**
     * Evaluates [flagKey] for [context] at [evaluationTimeMs], and reads the value as the type of [defaultValue].
     *
     * @param T the type of the flag value: Boolean, String, Int, Double, JSONObject, Map, or Any for a JSON object or
     * array.
     * @param flagKey the key of the flag.
     * @param defaultValue the value to return when the evaluation fails or no allocation matches.
     * @param context the targeting key and attributes.
     * @param evaluationTimeMs the clock reading, in Unix milliseconds, for allocation time ranges.
     * @param optOut the subject's experimentation opt-out, which [RulesExperimentationOptOut.of] reads from the
     * context.
     */
    fun <T : Any> evaluate(
        flagKey: String,
        defaultValue: T,
        context: RulesEvaluationContext,
        evaluationTimeMs: Long,
        optOut: RulesExperimentationOptOut = RulesExperimentationOptOut.None
    ): RulesEvaluation<T> {
        val session = RulesEvaluationSession(prepared, context, evaluationTimeMs, flagKey, optOut)
        val resolution = resolve(session, flagKey, defaultValue::class)
        return when (resolution) {
            is RulesResolution.Assigned -> read(resolution.assignment, defaultValue, session)
            is RulesResolution.Unassigned -> RulesEvaluation(
                value = defaultValue,
                variant = null,
                reason = RulesReason.DEFAULT,
                errorCode = null,
                errorMessage = null,
                flagMetadata = baseMetadata(session),
                assignment = null,
                dependencies = session.dependencies
            )
            is RulesResolution.Failed -> failure(defaultValue, resolution.errorCode, resolution.errorMessage, session)
        }
    }

    private fun resolve(session: RulesEvaluationSession, flagKey: String, type: KClass<*>): RulesResolution =
        when (val flag = prepared.flag(flagKey)) {
            null -> RulesResolution.Failed(RulesErrorCode.FLAG_NOT_FOUND, "Flag not found")
            is PreparedFlag.Invalid -> RulesResolution.Failed(RulesErrorCode.PARSE_ERROR, flag.message)
            is PreparedFlag.Valid -> if (FlagValueConverter.isTypeCompatible(typeName(flag.flag.variationType), type)) {
                RulesFlagResolver(session, flag, RulesFlagFrame(flagKey, depth = 0)).resolve()
            } else {
                RulesResolution.Failed(
                    RulesErrorCode.TYPE_MISMATCH,
                    "Flag has type '${typeName(flag.flag.variationType)}' but " +
                        "${FlagValueConverter.getTypeName(type)} was requested"
                )
            }
        }

    private fun <T : Any> read(
        assignment: RulesAssignment,
        defaultValue: T,
        session: RulesEvaluationSession
    ): RulesEvaluation<T> = convert(assignment, defaultValue::class).fold(
        onSuccess = { value ->
            RulesEvaluation(
                value = value,
                variant = assignment.variationKey,
                reason = assignment.reason,
                errorCode = null,
                errorMessage = null,
                flagMetadata = assignmentMetadata(assignment, session),
                assignment = assignment,
                dependencies = session.dependencies
            )
        },
        onFailure = { exception ->
            val errorCode = if (exception is TypeMismatchException) {
                RulesErrorCode.TYPE_MISMATCH
            } else {
                RulesErrorCode.PARSE_ERROR
            }
            failure(defaultValue, errorCode, exception.message ?: "Failed to read the flag value", session)
        }
    )

    /**
     * Reads the variation as [type] with `FlagValueConverter`, as a precomputed value is read. A numeric variation read
     * as a Double is the Double of the configuration, like the browser SDK and the server read it: its text reads back
     * as that Double, also a whole value that the converter cannot check, longer than 64 digits, such as 1e300.
     */
    @Suppress("UNCHECKED_CAST") // Safe: type is Double::class, so T is Double.
    private fun <T : Any> convert(assignment: RulesAssignment, type: KClass<T>): Result<T> {
        val double = if (assignment.variationType == UfcVariationType.NUMERIC && type == Double::class) {
            assignment.variationValue.toDoubleOrNull()
        } else {
            null
        }
        return if (double != null) {
            Result.success(double as T)
        } else {
            FlagValueConverter.convert(assignment.variationValue, typeName(assignment.variationType), type)
        }
    }

    private fun <T : Any> failure(
        defaultValue: T,
        errorCode: RulesErrorCode,
        errorMessage: String,
        session: RulesEvaluationSession
    ): RulesEvaluation<T> = RulesEvaluation(
        value = defaultValue,
        variant = null,
        reason = RulesReason.ERROR,
        errorCode = errorCode,
        errorMessage = errorMessage,
        flagMetadata = baseMetadata(session),
        assignment = null,
        dependencies = session.dependencies
    )

    private fun baseMetadata(session: RulesEvaluationSession): MutableMap<String, Any> {
        val metadata = LinkedHashMap<String, Any>()
        metadata[EVALUATION_TIMESTAMP_METADATA_KEY] = session.evaluationTimeMs
        metadata[OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY] = prepared.configuration.observeFullEvaluationData
        return metadata
    }

    /** The metadata of the browser SDK for a protobuf assignment, with its legacy keys. */
    private fun assignmentMetadata(assignment: RulesAssignment, session: RulesEvaluationSession): Map<String, Any> {
        val metadata = baseMetadata(session)
        metadata[ALLOCATION_KEY_METADATA_KEY] = assignment.allocationKey
        metadata[DO_LOG_METADATA_KEY] = assignment.doLog
        assignment.serialId?.let { metadata[SPLIT_SERIAL_ID_METADATA_KEY] = it }
        RulesSplitFeatures.addMetadata(assignment.features, metadata)
        metadata[LEGACY_ALLOCATION_KEY] = assignment.allocationKey
        metadata[LEGACY_VARIATION_TYPE] = flagValueType(assignment.variationType)
        metadata[LEGACY_DO_LOG] = assignment.doLog
        return metadata
    }

    internal companion object {
        const val EVALUATION_TIMESTAMP_METADATA_KEY: String = "__dd_eval_timestamp_ms"
        const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY: String = "__dd_observe_full_evaluation_data"
        const val ALLOCATION_KEY_METADATA_KEY: String = "__dd_allocation_key"
        const val DO_LOG_METADATA_KEY: String = "__dd_do_log"
        const val SPLIT_SERIAL_ID_METADATA_KEY: String = "__dd_split_serial_id"
        const val LEGACY_ALLOCATION_KEY: String = "allocationKey"
        const val LEGACY_VARIATION_TYPE: String = "variationType"
        const val LEGACY_DO_LOG: String = "doLog"

        /** The variation type name of the precomputed flags, which [FlagValueConverter] reads. */
        fun typeName(type: UfcVariationType): String = when (type) {
            UfcVariationType.BOOLEAN -> VariationType.BOOLEAN.value
            UfcVariationType.STRING -> VariationType.STRING.value
            UfcVariationType.INTEGER -> VariationType.INTEGER.value
            UfcVariationType.NUMERIC -> VariationType.NUMBER.value
            else -> VariationType.OBJECT.value
        }

        /** The value type of the browser SDK's metadata: integer and numeric flags are both `number`. */
        fun flagValueType(type: UfcVariationType): String = when (type) {
            UfcVariationType.INTEGER, UfcVariationType.NUMERIC -> VariationType.NUMBER.value
            else -> typeName(type)
        }
    }
}
