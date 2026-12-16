/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.datadog.android.flags.internal.rules.RulesConfiguration
import com.datadog.android.flags.internal.rules.RulesEvaluator
import com.google.gson.JsonObject

/**
 * A detached configuration, like the browser's `FlagsConfiguration`: a precomputed entry, a rules entry, or both.
 * Decoding does not initialize Flags or perform I/O.
 *
 * Like the browser, each entry has its own error. An entry that cannot be read keeps its error, and the other entry
 * stays usable.
 *
 * @param precomputed the precomputed entry, or null.
 * @param rules the rules entry, or null.
 * @param configurationError the browser's `configurationError`: the string could not be read, so the configuration
 * has no entry.
 * @param precomputedError the browser's `precomputedError`: the precomputed entry could not be read.
 * @param rulesError the browser's `rulesError`: the rules entry could not be read.
 */
internal class PortableFlagsConfiguration(
    val precomputed: Precomputed? = null,
    val rules: Rules? = null,
    val configurationError: Failure? = null,
    val precomputedError: Failure? = null,
    val rulesError: Failure? = null
) {
    /**
     * Why a string, or one of its entries, could not be read, with the browser's message. The browser has a message
     * for each kind of invalid precomputed entry. This codec has one, the message of an invalid entry.
     */
    enum class Failure(val message: String) {
        /** The string is not a JSON object with `version` 1 or 2. */
        INVALID_ENVELOPE("Invalid flags configuration wire format"),

        /** The precomputed entry, or its response, is not valid. */
        INVALID_PRECOMPUTED("Invalid precomputed configuration wire entry"),

        /**
         * The rules entry is not an object with a string `response`, or its `fetchedAt` is not a finite number, or
         * its `etag` is not a string.
         */
        INVALID_RULES("Invalid rules configuration wire entry"),

        /** The rules `response` is not the base64 form of a configuration that the protobuf decoder reads. */
        UNDECODABLE_RULES("Rules configuration response could not be decoded")
    }

    /**
     * The rules entry: a rules-based configuration, which the device evaluates for any context.
     *
     * @param response the protobuf body of the client rules endpoint, in base64, as the string or the fetch gave it.
     * [PortableFlagsConfigurationCodec.encode] writes it back unchanged. The browser encodes the decoded configuration
     * again instead, but this SDK has no protobuf encoder.
     * @param fetchedAt when the response was fetched, in milliseconds since the epoch.
     * @param etag the entity tag of the response.
     * @param configuration the decoded body.
     */
    class Rules(
        val response: String,
        val fetchedAt: Double?,
        val etag: String?,
        val configuration: RulesConfiguration
    ) {
        /**
         * The evaluator of [configuration]. The entry creates it once, as the browser prepares a decoded response
         * once: it checks every flag, with its activations, conditions and regular expressions, and every evaluation
         * reuses the result.
         */
        val evaluator: RulesEvaluator = RulesEvaluator(configuration)
    }

    /**
     * The precomputed entry.
     *
     * @param response the server's response text, kept as is.
     * @param context the saved context. It never holds the assignment token ([PortableContext.ASSIGNMENT_TOKEN]):
     * the constructor removes it.
     * @param fetchedAt when the response was fetched, in milliseconds since the epoch.
     * @param etag the entity tag of the response.
     * @param assignments the flags that the codec could read, by stored key.
     * @param flagErrors the flags that the codec could not read, by stored key, with the error message.
     * @param evaluationErrors the flags that the server could not evaluate (`flagEvaluationErrors`), by stored key.
     * @param dependencyEvaluations the `dependencyEvaluations` of the assignments that have some, by stored key, in
     * the server's order.
     * @param invalidEvaluationErrorKeys the stored keys of the server error records that the codec could not read.
     */
    @Suppress("LongParameterList") // The fields of the browser's precomputed entry.
    class Precomputed(
        val response: String,
        context: JsonObject?,
        val fetchedAt: Double?,
        val etag: String?,
        val assignments: PrecomputedAssignments,
        val flagErrors: Map<String, String>,
        val evaluationErrors: Map<String, EvaluationError> = emptyMap(),
        val dependencyEvaluations: Map<String, List<DependencyEvaluation>> = emptyMap(),
        val invalidEvaluationErrorKeys: Set<String> = emptySet()
    ) {
        private val storedContext = context?.let(PortableContext::withoutAssignmentToken)
        val context: JsonObject? get() = storedContext?.deepCopy()
    }

    /**
     * A server error record from `flagEvaluationErrors`, which the browser keeps as the server sent it. Like the
     * browser, the flag evaluates to the default value, with the reason `ERROR` and [errorCode]. The codec keeps
     * only valid records, so [errorCode] is `GENERAL`: another code makes the record invalid, in `flagErrors`.
     */
    data class EvaluationError(
        val errorCode: String,
        val errorMessage: String?,
        val dependencyEvaluations: List<DependencyEvaluation>
    )

    /**
     * One entry of `dependencyEvaluations`: a flag that the server evaluated as a dependency of another flag. In an
     * obfuscated response, [flagKey] is the encrypted key, which the codec does not decrypt.
     */
    sealed interface DependencyEvaluation {
        val flagKey: String

        data class Success(override val flagKey: String, val isPresentInAssignment: Boolean) : DependencyEvaluation

        data class Error(
            override val flagKey: String,
            val errorCode: String,
            val errorMessage: String?
        ) : DependencyEvaluation
    }
}
