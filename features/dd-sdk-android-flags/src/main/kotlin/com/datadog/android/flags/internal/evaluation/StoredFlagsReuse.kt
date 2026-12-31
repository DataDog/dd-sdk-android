/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.internal.repository.FlagsReuse

/**
 * Decides whether the stored flags replace a request under refetchAfter, and logs the decision. refetchAfterMs is the
 * age of stored flags from their request under which they replace a request; 0 always fetches.
 */
internal class StoredFlagsReuse(
    private val refetchAfterMs: Long,
    private val flagsRepository: FlagsRepository,
    private val assignmentAuthorization: AssignmentAuthorization,
    private val internalLogger: InternalLogger
) {
    val enabled: Boolean = refetchAfterMs > 0L

    // A request with an assignment token, or one that needs same-subject isolation, always goes to the server.
    fun check(request: ExperimentationOptOut.Request): FlagsReuse =
        if (request.assignmentAuthorization?.token != null || assignmentAuthorization.isIsolationActive()) {
            FlagsReuse.Miss(FlagsReuse.Reason.ASSIGNMENT_TOKEN)
        } else {
            flagsRepository.reusableFlags(request.context, refetchAfterMs)
        }

    fun log(reuse: FlagsReuse) {
        internalLogger.log(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            {
                when (reuse) {
                    is FlagsReuse.Hit ->
                        "Stored flags replace the request: ageMs=${reuse.ageMs}, refetchAfterMs=$refetchAfterMs"
                    is FlagsReuse.Miss ->
                        "Stored flags do not replace the request: reason=${reuse.reason.value}, " +
                            "ageMs=${reuse.ageMs}, refetchAfterMs=$refetchAfterMs"
                }
            }
        )
    }
}
