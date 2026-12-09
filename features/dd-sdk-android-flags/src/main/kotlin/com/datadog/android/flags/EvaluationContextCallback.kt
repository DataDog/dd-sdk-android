/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags

import com.datadog.android.flags.model.FlagsClientState

/**
 * Callback interface for asynchronous evaluation context update operations.
 *
 * This callback is invoked on a background thread after the [FlagsClient.setEvaluationContext]
 * operation completes. It is normally invoked after the corresponding [FlagsClientState]
 * transition. The first operation can fail with [FlagsInitializationTimeoutException].
 * The request continues and can transition the client to [FlagsClientState.Ready] later.
 */
interface EvaluationContextCallback {
    /**
     * Invoked when the evaluation context update completes successfully.
     *
     * This method is called on a background executor thread after the state transitions to [FlagsClientState.Ready].
     * If the request of the response is already past [FlagsConfiguration.Builder.staleAfter], the state transitions to
     * [FlagsClientState.Stale] instead.
     * A newer context can replace the installed assignments before delivery.
     * In enabled experimentation opt-out modes, resolutions return defaults until assignments match the current context.
     * In disabled mode, previous assignments normally remain available until replaced, but subject authorization can
     * withhold them when a different subject is requested.
     */
    fun onSuccess()

    /**
     * Invoked when the evaluation context update fails.
     *
     * This method is normally called on a background executor thread after the state transitions
     * to either [FlagsClientState.Stale] (network failed but cached flags available) or
     * [FlagsClientState.Error] (network failed with no cached flags). An initialization timeout uses
     * the same state selection based on matching cached assignments. The request continues and can
     * transition the client to [FlagsClientState.Ready] later.
     *
     * If the request of the response is already past [FlagsConfiguration.Builder.expireAfter], the update fails with
     * [FlagsExpiredException], and the state transitions to [FlagsClientState.Error]. Both limits count the age from
     * the start of the request. Flags that become stale do not start a new request.
     *
     * In enabled experimentation opt-out modes, malformed timestamps fail with [FlagsInvalidContextException]
     * without an assignment request. An exact subject-authorization rejection fails with
     * [FlagsAssignmentAuthorizationException]. When experimentation opt-out or subject-authorization ordering is
     * active, a request replaced before its result is processed fails with [FlagsContextSupersededException], whether
     * its fetch succeeds or fails, unless its timeout already completed it. A result processed before the request is
     * replaced keeps its original completion outcome.
     * Treat that exception as cancellation. It does not change the newer request's client state.
     *
     * @param error A [Throwable] containing details about the failure, typically including
     * a message explaining the network request failure.
     */
    fun onFailure(error: Throwable)
}
