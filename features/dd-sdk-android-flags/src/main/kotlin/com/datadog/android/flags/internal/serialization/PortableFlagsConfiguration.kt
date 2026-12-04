/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.google.gson.JsonObject

/** Detached precomputed data; decoding does not initialize Flags or perform I/O. */
internal class PortableFlagsConfiguration(
    val precomputed: Precomputed?,
    val failure: Failure?
) {
    /** [UNSUPPORTED_RULES]: the configuration has only a rules entry, which this codec does not decode yet. */
    enum class Failure { INVALID_ENVELOPE, INVALID_PRECOMPUTED, UNSUPPORTED_RULES }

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
     */
    class Precomputed(
        val response: String,
        context: JsonObject?,
        val fetchedAt: Double?,
        val etag: String?,
        val assignments: PrecomputedAssignments,
        val flagErrors: Map<String, String>,
        val evaluationErrors: Map<String, EvaluationError> = emptyMap()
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
