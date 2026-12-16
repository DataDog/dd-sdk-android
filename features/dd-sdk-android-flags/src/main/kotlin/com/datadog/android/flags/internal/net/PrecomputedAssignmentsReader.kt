/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.net

import androidx.annotation.WorkerThread
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.tools.annotation.NoOpImplementation

@NoOpImplementation
internal interface PrecomputedAssignmentsReader {
    @WorkerThread
    fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics
    ): PrecomputedAssignmentsResult?

    @WorkerThread
    fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String
    ): PrecomputedAssignmentsResult?

    /**
     * Runs the same request as [readPrecomputedFlags], with [attributeValues] as the targeting attributes in place
     * of the string attributes of [context]: a string, a boolean, a number or null. [assignmentToken] is sent when it
     * is not null.
     */
    @WorkerThread
    fun readPrecomputedFlags(
        context: EvaluationContext,
        datadogContext: DatadogContext,
        diagnostics: Diagnostics,
        assignmentToken: String?,
        attributeValues: Map<String, Any?>
    ): PrecomputedAssignmentsResult?
}

internal sealed interface PrecomputedAssignmentsResult {
    data object AuthorizationRejected : PrecomputedAssignmentsResult

    /**
     * The server answered with a status that is not OK. [message] is the browser's error message: "Failed to fetch
     * flag configuration: ", then the server's error detail. Only the standalone fetch gets it; the other methods
     * return null for it.
     */
    data class Rejected(val message: String) : PrecomputedAssignmentsResult
}

/**
 * [flagSelectionIgnoredReason] is the sanitized `DD-Flag-Selection-Ignored` reason, or null when the header is absent.
 * [etag] is the response `ETag` header, or null when the header is absent or empty.
 */
internal data class PrecomputedAssignmentsResponse(
    val body: String,
    val flagSelectionIgnoredReason: String?,
    val etag: String? = null
) : PrecomputedAssignmentsResult
