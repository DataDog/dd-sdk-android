/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

@file:Suppress(
    "LongParameterList",
    "ReturnCount",
    "UndocumentedPublicProperty",
    "UnsafeThirdPartyFunctionCall"
)

package com.datadog.android.flags

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.DatadogFlagsClient
import com.datadog.android.flags.internal.NoOpFlagsClient
import com.datadog.android.flags.internal.evaluation.EvaluationContextOutcomeCallback
import com.datadog.android.flags.internal.model.ExtendedEvaluationDetailsCodec
import com.datadog.android.flags.internal.model.OpenFeatureErrorCode
import com.datadog.android.flags.internal.model.RootEvaluationDetails
import com.datadog.android.flags.internal.model.RoutedFeatures
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionDetails
import com.datadog.android.flags.model.UnparsedFlag
import com.datadog.android.internal.time.DefaultTimeProvider
import com.datadog.android.lint.InternalApi
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonParser
import java.math.BigDecimal
import com.datadog.android.flags.internal.model.DatadogEvaluationDetails as InternalDatadogEvaluationDetails

/**
 * This class exposes internal methods that are used by other Datadog modules and cross-platform
 * frameworks. It is not meant for public use.
 *
 * DO NOT USE this class or its methods if you are not working on the internals of the Datadog SDK
 * or one of the cross-platform frameworks.
 *
 * Methods, members, and functionality of this class are subject to change without notice, as they
 * are not considered part of the public interface of the Datadog SDK.
 */
@InternalApi
@Suppress("ClassName", "ClassNaming", "UndocumentedPublicFunction", "TooManyFunctions")
class _FlagsInternalProxy(private val client: FlagsClient) {
    private val fallbackTimeProvider = DefaultTimeProvider()

    /**
     * Returns the logger of the SDK core that the client was created for. A [FlagsClient] that the application
     * implements gets [InternalLogger.UNBOUND].
     */
    fun getInternalLogger(): InternalLogger = when (client) {
        is DatadogFlagsClient -> client.featureSdkCore.internalLogger
        is NoOpFlagsClient -> client.sdkCore.internalLogger
        else -> InternalLogger.UNBOUND
    }

    fun isExperimentationOptOutEnabled(): Boolean =
        (client as? DatadogFlagsClient)?.experimentationOptOut?.enabled == true

    fun setEvaluationContextWithOutcome(
        context: EvaluationContext,
        telemetryOptedOut: Boolean?,
        completion: (FlagsClientState, Throwable?) -> Unit
    ) {
        val callback = object : EvaluationContextOutcomeCallback {
            override fun onSuccess(state: FlagsClientState) = completion(state, null)

            override fun onFailure(error: Throwable, state: FlagsClientState) = completion(state, error)

            override fun onSuccess() = completion(client.state.getCurrentState(), null)

            override fun onFailure(error: Throwable) = completion(client.state.getCurrentState(), error)
        }
        if (client is DatadogFlagsClient) {
            client.setEvaluationContext(context, callback, telemetryOptedOut)
        } else {
            client.setEvaluationContext(context, callback)
        }
    }

    fun isEvaluationTelemetryOptOutParameterEnabled(): Boolean =
        (client as? DatadogFlagsClient)?.evaluationTelemetryOptOutParameterEnabled == true

    /**
     * Returns the installed assignments only if they were fetched for [context] and, with an enabled
     * experimentation opt-out mode, [context] is still the current request. Returns null otherwise,
     * including for a client that is not a Datadog client.
     * Use it in a completion callback: a newer request can install before the callback runs.
     * Both snapshot functions omit a numeric assignment that no Int or Double read accepts, such as `1e400`.
     */
    fun getFlagAssignmentsSnapshot(context: EvaluationContext): Map<String, UnparsedFlag>? =
        (client as? DatadogFlagsClient)?.getFlagAssignmentsSnapshot(context)

    fun getFlagAssignmentsSnapshot(): Map<String, UnparsedFlag> = if (client is DatadogFlagsClient) {
        client.getFlagAssignmentsSnapshot()
    } else {
        emptyMap()
    }

    /**
     * Records exposure, evaluation, and RUM tracking according to the enabled native features.
     * Use the separate operations below for independently selected tracking hooks.
     */
    fun trackFlagSnapshotEvaluation(flagKey: String, flag: UnparsedFlag, context: EvaluationContext) {
        trackFlagSnapshotEvaluation(flagKey, flag, context, context.targetingKey)
    }

    /**
     * Replays an evaluation with a separate identity for evaluation telemetry.
     *
     * [telemetryTargetingKey] is omitted when null and preserved when empty. Non-empty values follow
     * the snapshot's telemetry consent. [context] still identifies the subject for exposures and opt-out.
     */
    fun trackFlagSnapshotEvaluation(
        flagKey: String,
        flag: UnparsedFlag,
        context: EvaluationContext,
        telemetryTargetingKey: String?
    ) {
        if (client is DatadogFlagsClient) {
            client.trackFlagSnapshotEvaluation(flagKey, flag, context, telemetryTargetingKey)
        }
    }

    /**
     * Records only an exposure, using the flag and context captured by the caller, without fetching configuration.
     * Evaluation telemetry opt-out intentionally does not suppress exposures.
     */
    fun trackFlagExposure(flagKey: String, flag: UnparsedFlag, context: EvaluationContext) {
        if (client is DatadogFlagsClient) {
            client.trackFlagExposure(flagKey, flag, context)
        }
    }

    /**
     * Records only an evaluation event, without fetching configuration or reporting to RUM.
     * Respects the client's evaluation telemetry opt-out settings.
     * A missing flag represents a runtime default. Unknown OpenFeature error codes are reported as `GENERAL`.
     * The sanitized code is sent as the event's error message, matching the iOS bridge.
     */
    fun trackFlagEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?
    ) {
        if (client is DatadogFlagsClient) {
            client.trackFlagEvaluationEvent(flagKey, flag, context, errorCode)
        }
    }

    /**
     * Records an evaluation with the consent and telemetry identity captured by the bridge.
     * This also preserves consent for errors without an assignment. Null identities are omitted;
     * empty identities remain empty. [context] continues to identify the subject for opt-out.
     */
    fun trackFlagEvaluationEvent(
        flagKey: String,
        flag: UnparsedFlag?,
        context: EvaluationContext,
        errorCode: String?,
        observeFullEvaluationData: Boolean,
        telemetryTargetingKey: String?
    ) {
        if (client is DatadogFlagsClient) {
            client.trackFlagEvaluationEvent(
                flagKey,
                flag,
                context,
                errorCode,
                observeFullEvaluationData,
                telemetryTargetingKey
            )
        }
    }

    /**
     * Records only a RUM flag annotation, respecting the client's evaluation telemetry opt-out settings.
     * Does not fetch configuration, record an exposure, or record an evaluation event.
     */
    fun trackFlagRumEvaluation(flagKey: String, variantKey: String, context: EvaluationContext) {
        if (client is DatadogFlagsClient) {
            client.trackFlagRumEvaluation(flagKey, variantKey, context)
        }
    }

    /** Resolves for OpenFeature without running native evaluation side effects. */
    fun <T : Any> resolveForOpenFeature(flagKey: String, defaultValue: T): ResolutionDetails<T> =
        if (client is DatadogFlagsClient) {
            client.resolveForOpenFeature(flagKey, defaultValue)
        } else {
            client.resolve(flagKey, defaultValue)
        }

    /** Reads a metadata value without exposing an OpenFeature SDK type to the flags module. */
    fun interface FlagMetadataReader {
        fun get(key: String): Any?
    }

    /** Datadog-owned input for the stateless OpenFeature rehydration boundary. */
    class OpenFeatureEvaluationDetails(
        val flagKey: String,
        val value: Any?,
        val valueType: String?,
        val variant: String?,
        val reason: String?,
        val errorCode: String?,
        val errorMessage: String?,
        val metadata: FlagMetadataReader
    )

    /** Destination-specific split features reconstructed from Datadog metadata. */
    class RoutedFeatureMaps internal constructor(
        val publicHook: Map<String, Any>,
        val exposureEvent: Map<String, Any>,
        val evaluationEvent: Map<String, Any>
    )

    /** A Datadog evaluation record reconstructed from one OpenFeature result. */
    class DatadogEvaluationDetails internal constructor(
        val flagKey: String,
        val value: Any?,
        val valueType: String?,
        val variant: String?,
        val reason: String,
        val errorCode: String?,
        val errorMessage: String?,
        val evaluatedAtMs: Long,
        val observeFullEvaluationData: Boolean,
        val allocationKey: String?,
        val targetingRuleKey: String?,
        val serialId: Long?,
        val doLog: Boolean,
        val isPresentInAssignment: Boolean,
        val exposureCacheHit: Boolean?,
        val features: RoutedFeatureMaps
    )

    /** Root plus reached dependency records; dependency records are leaves. */
    class ExtendedEvaluationDetails internal constructor(
        val root: DatadogEvaluationDetails,
        val parentEvaluations: List<DatadogEvaluationDetails>
    )

    /** Rehydrates root metadata and the parent envelope without consulting client state. */
    fun rehydrateEvaluationDetails(details: OpenFeatureEvaluationDetails): ExtendedEvaluationDetails =
        rehydrate(details)

    /** Runs Datadog's observers once from the final OpenFeature lifecycle result. */
    fun observeOpenFeatureEvaluation(context: EvaluationContext, details: OpenFeatureEvaluationDetails) {
        if (client is DatadogFlagsClient) {
            client.observeOpenFeatureEvaluation(
                context,
                rehydrate(details),
                details.metadata.get(EVALUATION_TELEMETRY_OPTED_OUT_METADATA_KEY) == true
            )
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun rehydrate(details: OpenFeatureEvaluationDetails): ExtendedEvaluationDetails {
        val metadata = details.metadata
        // Capture the fallback once so the root and every reached parent share one invocation timestamp.
        val evaluatedAtMs = metadata.timestamp(EVALUATED_AT_METADATA_KEY) ?: currentTimeMillis()
        val root = RootEvaluationDetails(
            flagKey = details.flagKey,
            value = details.value.toJsonElement(),
            valueType = details.valueType.toEvaluationValueType(details.value),
            variant = details.variant,
            reason = details.reason ?: "UNKNOWN",
            errorCode = details.errorCode.toOpenFeatureErrorCode(),
            errorMessage = details.errorMessage,
            evaluatedAtMs = evaluatedAtMs,
            observeFullEvaluationData = metadata.get(OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY) == true,
            allocationKey = metadata.get(ALLOCATION_KEY_METADATA_KEY) as? String,
            targetingRuleKey = metadata.get(TARGETING_RULE_KEY_METADATA_KEY) as? String,
            serialId = metadata.number(SERIAL_ID_METADATA_KEY)?.let(BigDecimal::valueOf),
            doLog = metadata.get(DO_LOG_METADATA_KEY) == true,
            isPresentInAssignment = details.errorCode == null && details.reason != "ERROR",
            exposureCacheHit = metadata.get(EXPOSURE_CACHE_HIT_METADATA_KEY) as? Boolean,
            features = metadata.routedFeatures(),
            flagMetadata = mapOfNotNull(
                EXTENDED_DETAILS_METADATA_KEY to metadata.get(EXTENDED_DETAILS_METADATA_KEY)
            )
        )
        val extended = ExtendedEvaluationDetailsCodec.rehydrate(root)
        return ExtendedEvaluationDetails(extended.root.external(), extended.parentEvaluations.map { it.external() })
    }

    private fun InternalDatadogEvaluationDetails.external() = DatadogEvaluationDetails(
        flagKey = flagKey,
        value = value.toRuntimeValue(),
        valueType = valueType?.wireValue,
        variant = variant,
        reason = reason,
        errorCode = errorCode?.name,
        errorMessage = errorMessage,
        evaluatedAtMs = evaluatedAtMs,
        observeFullEvaluationData = observeFullEvaluationData,
        allocationKey = allocationKey,
        targetingRuleKey = targetingRuleKey,
        serialId = serialId?.let { runCatching { it.longValueExact() }.getOrNull() },
        doLog = doLog,
        isPresentInAssignment = isPresentInAssignment,
        exposureCacheHit = exposureCacheHit,
        features = features.external()
    )

    private fun RoutedFeatures?.external() = RoutedFeatureMaps(
        publicHook = this?.publicHook.toRuntimeMap(),
        exposureEvent = this?.exposureEvent.toRuntimeMap(),
        evaluationEvent = this?.evaluationEvent.toRuntimeMap()
    )

    private fun Map<String, com.google.gson.JsonPrimitive>?.toRuntimeMap(): Map<String, Any> =
        orEmpty().mapValues { (_, value) -> value.toRuntimeValue() ?: value.toString() }

    private fun FlagMetadataReader.routedFeatures(): RoutedFeatures? {
        val encodedKeys = get(ROOT_FEATURE_KEYS_METADATA_KEY) as? String ?: return null
        val keys = runCatching { JsonParser.parseString(encodedKeys).asJsonArray.map { it.asString } }.getOrNull()
            ?: return null
        fun route(prefix: String): Map<String, com.google.gson.JsonPrimitive>? = keys.mapNotNull { key ->
            val value = get(prefix + key) ?: return@mapNotNull null
            val primitive = value.toJsonElement().takeIf { it.isJsonPrimitive }?.asJsonPrimitive
                ?: return@mapNotNull null
            key to primitive
        }.toMap().takeIf { it.isNotEmpty() }
        return RoutedFeatures(
            publicHook = route(HOOK_FEATURE_METADATA_PREFIX),
            exposureEvent = route(EXPOSURE_FEATURE_METADATA_PREFIX),
            evaluationEvent = route(EVALUATION_FEATURE_METADATA_PREFIX)
        )
    }

    @Suppress("UnsafeThirdPartyFunctionCall")
    private fun Any?.toJsonElement(): JsonElement = if (this == null) JsonNull.INSTANCE else Gson().toJsonTree(this)

    private fun JsonElement?.toRuntimeValue(): Any? = when {
        this == null || isJsonNull -> null
        isJsonPrimitive && asJsonPrimitive.isBoolean -> asBoolean
        isJsonPrimitive && asJsonPrimitive.isString -> asString
        isJsonPrimitive && asJsonPrimitive.isNumber -> asBigDecimal
        isJsonArray -> asJsonArray.map { it.toRuntimeValue() }
        isJsonObject -> asJsonObject.entrySet().associate { it.key to it.value.toRuntimeValue() }
        else -> null
    }

    private fun String?.toEvaluationValueType(value: Any?) = when (this?.lowercase()) {
        "boolean" -> com.datadog.android.flags.internal.model.EvaluationValueType.BOOLEAN
        "string" -> com.datadog.android.flags.internal.model.EvaluationValueType.STRING
        "integer" -> com.datadog.android.flags.internal.model.EvaluationValueType.INTEGER
        "double", "float", "number", "numeric" ->
            com.datadog.android.flags.internal.model.EvaluationValueType.DOUBLE
        "object" -> com.datadog.android.flags.internal.model.EvaluationValueType.OBJECT
        else -> when (value) {
            is Boolean -> com.datadog.android.flags.internal.model.EvaluationValueType.BOOLEAN
            is String -> com.datadog.android.flags.internal.model.EvaluationValueType.STRING
            is Byte, is Short, is Int, is Long -> com.datadog.android.flags.internal.model.EvaluationValueType.INTEGER
            is Number -> com.datadog.android.flags.internal.model.EvaluationValueType.DOUBLE
            null -> null
            else -> com.datadog.android.flags.internal.model.EvaluationValueType.OBJECT
        }
    }

    private fun String?.toOpenFeatureErrorCode(): OpenFeatureErrorCode? = if (this == null) {
        null
    } else {
        runCatching { OpenFeatureErrorCode.valueOf(this) }.getOrDefault(OpenFeatureErrorCode.GENERAL)
    }

    private fun FlagMetadataReader.number(key: String): Long? = when (val value = get(key)) {
        is Byte -> value.toLong()
        is Short -> value.toLong()
        is Int -> value.toLong()
        is Long -> value
        is Float -> value.takeIf { it.isFinite() && it % 1f == 0f }?.toLong()
        is Double -> value.takeIf {
            it.isFinite() && it % 1.0 == 0.0 && it >= Long.MIN_VALUE.toDouble() && it <= Long.MAX_VALUE.toDouble()
        }?.toLong()
        else -> null
    }

    private fun FlagMetadataReader.timestamp(key: String): Long? =
        number(key)?.takeIf { it in 0..MAX_SAFE_INTEGER }

    private fun currentTimeMillis(): Long = runCatching {
        when (client) {
            is DatadogFlagsClient -> client.featureSdkCore.timeProvider.getDeviceTimestampMillis()
            is NoOpFlagsClient -> client.sdkCore.timeProvider.getDeviceTimestampMillis()
            else -> fallbackTimeProvider.getDeviceTimestampMillis()
        }
    }.getOrElse { fallbackTimeProvider.getDeviceTimestampMillis() }

    private fun <K : Any, V : Any> mapOfNotNull(pair: Pair<K, V?>): Map<K, V> =
        pair.second?.let { mapOf(pair.first to it) }.orEmpty()

    private companion object {
        const val EVALUATED_AT_METADATA_KEY = "__dd_eval_timestamp_ms"
        const val OBSERVE_FULL_EVALUATION_DATA_METADATA_KEY = "__dd_observe_full_evaluation_data"
        const val EVALUATION_TELEMETRY_OPTED_OUT_METADATA_KEY = "__dd_evaluation_telemetry_opted_out"
        const val ALLOCATION_KEY_METADATA_KEY = "allocationKey"
        const val TARGETING_RULE_KEY_METADATA_KEY = "targetingRuleKey"
        const val SERIAL_ID_METADATA_KEY = "__dd_split_serial_id"
        const val DO_LOG_METADATA_KEY = "__dd_do_log"
        const val EXPOSURE_CACHE_HIT_METADATA_KEY = "__dd_exposure_cache_hit"
        const val EXTENDED_DETAILS_METADATA_KEY = "__dd_extended_evaluation_details"
        const val ROOT_FEATURE_KEYS_METADATA_KEY = "__dd_routed_feature_keys"
        const val HOOK_FEATURE_METADATA_PREFIX = "__dd_feature."
        const val EXPOSURE_FEATURE_METADATA_PREFIX = "__dd_exposure_feature."
        const val EVALUATION_FEATURE_METADATA_PREFIX = "__dd_evaluation_feature."
        private const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
    }
}
