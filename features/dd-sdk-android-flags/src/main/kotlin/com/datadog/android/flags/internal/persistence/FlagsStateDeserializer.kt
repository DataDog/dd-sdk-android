/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.persistence

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.flags.internal.model.FlagsStateEntry
import com.datadog.android.flags.internal.model.PrecomputedDependencyEvaluation
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.model.PrecomputedFlagEvaluationError
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.internal.serialization.FlagsJson
import com.datadog.android.flags.model.EvaluationContext
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

internal class FlagsStateDeserializer(private val internalLogger: InternalLogger) :
    Deserializer<String, FlagsStateEntry> {

    @Suppress("LongMethod", "UnsafeThirdPartyFunctionCall", "ThrowingInternalException")
    override fun deserialize(model: String): FlagsStateEntry? = try {
        val json = FlagsJson.objectValue(JsonParser.parseString(model))
        val obfuscation = FlagsJson.readObfuscation(json)
        val state = FlagsJson.readState(json, obfuscation)
        val assignments = (if (obfuscation == null) state.flags else state.encodedFlags)?.additionalProperties
        if (assignments == null) {
            @Suppress("ThrowingInternalException") // Caught below and reported as an invalid cache.
            throw JsonParseException("Missing persisted assignments")
        }
        if (obfuscation != null) FlagsJson.validateKeys(assignments.keys.iterator())
        val rawErrors = (
            if (obfuscation == null) {
                state.flagEvaluationErrors
            } else {
                state.encodedFlagEvaluationErrors
            }
            )?.additionalProperties.orEmpty()
        if (obfuscation != null) FlagsJson.validateKeys(rawErrors.keys.iterator())
        if (assignments.keys.any { rawErrors.containsKey(it) }) {
            throw JsonParseException("A persisted flag cannot have both an assignment and an evaluation error")
        }
        val (flags, skippedAssignmentKeys) = readFlags(assignments)
        val flagEvaluationErrors = rawErrors.mapValues { (_, value) ->
            FlagsJson.readEvaluationError(FlagsJson.objectValue(value))
        }
        FlagsJson.validateDependencyEncryption(flags.values, flagEvaluationErrors.values, obfuscation)
        if (retainedTraceMayReferenceSkippedAssignment(
                flags,
                flagEvaluationErrors,
                skippedAssignmentKeys,
                encoded = obfuscation != null
            )
        ) {
            throw JsonParseException("Persisted dependency trace references an unreadable assignment")
        }

        // A nonempty cache with no readable flags is not a valid empty configuration.
        if (flags.isEmpty() && assignments.isNotEmpty()) {
            null
        } else {
            FlagsStateEntry(
                evaluationContext = EvaluationContext(
                    state.evaluationContext.targetingKey,
                    state.evaluationContext.attributes?.additionalProperties.orEmpty().mapValues {
                        FlagsJson.stringValue(it.value as JsonElement)
                    }
                ),
                flags = flags,
                lastUpdateTimestamp = state.lastUpdateTimestamp,
                flagEvaluationErrors = flagEvaluationErrors,
                obfuscation = obfuscation,
                observeFullEvaluationData = state.observeFullEvaluationData == true,
                flagSelection = state.flagSelection?.let { CanonicalFlagSelection(it.tags, it.keyPatterns) }
            )
        }
    } catch (e: JsonParseException) {
        reportInvalidCache(e)
    } catch (e: UnsupportedOperationException) {
        // Generated required-field readers use this exception for explicit JSON nulls. Persisted
        // state is a mutable/version-skew boundary, so normalize it to the same invalid-cache path.
        reportInvalidCache(e)
    }

    private fun reportInvalidCache(exception: RuntimeException): FlagsStateEntry? {
        internalLogger.log(
            InternalLogger.Level.ERROR,
            InternalLogger.Target.MAINTAINER,
            { "Failed to deserialize FlagsStateEntry from JSON" },
            exception
        )

        internalLogger.log(
            level = InternalLogger.Level.ERROR,
            target = InternalLogger.Target.TELEMETRY,
            messageBuilder = { "Failed to parse persisted flag state" },
            throwable = exception,
            onlyOnce = true
        )

        return null
    }

    @Throws(JsonParseException::class)
    private fun readFlags(assignments: Map<String, Any?>): ReadFlagsResult {
        val skippedKeys = mutableSetOf<String>()
        val flags = assignments.mapNotNull { (key, value) ->
            // A malformed object can be skipped; a non-object entry invalidates the cache, as before.
            val flagJson = FlagsJson.objectValue(value)
            try {
                key to FlagsJson.readAssignment(flagJson)
            } catch (e: JsonParseException) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.MAINTAINER,
                    { "Failed to deserialize precomputed flag, skipping" },
                    e
                )
                skippedKeys += key
                null
            }
        }.toMap()
        return ReadFlagsResult(flags, skippedKeys)
    }

    private fun retainedTraceMayReferenceSkippedAssignment(
        flags: Map<String, PrecomputedFlag>,
        errors: Map<String, PrecomputedFlagEvaluationError>,
        skippedKeys: Set<String>,
        encoded: Boolean
    ): Boolean {
        if (skippedKeys.isEmpty()) return false
        return if (encoded) {
            hasSuccessfulDependencyEvaluation(flags, errors)
        } else {
            flags.values.any { it.dependencyEvaluations.referencesAny(skippedKeys) } ||
                errors.values.any { it.dependencyEvaluations.referencesAny(skippedKeys) }
        }
    }

    private fun List<PrecomputedDependencyEvaluation>.referencesAny(keys: Set<String>): Boolean =
        any { it is PrecomputedDependencyEvaluation.Success && it.flagKey in keys }

    private fun hasSuccessfulDependencyEvaluation(
        flags: Map<String, PrecomputedFlag>,
        errors: Map<String, PrecomputedFlagEvaluationError>
    ): Boolean = flags.values.any { it.dependencyEvaluations.hasSuccess() } ||
        errors.values.any { it.dependencyEvaluations.hasSuccess() }

    private fun List<PrecomputedDependencyEvaluation>.hasSuccess(): Boolean =
        any { it is PrecomputedDependencyEvaluation.Success }

    private data class ReadFlagsResult(
        val flags: Map<String, PrecomputedFlag>,
        val skippedKeys: Set<String>
    )
}
