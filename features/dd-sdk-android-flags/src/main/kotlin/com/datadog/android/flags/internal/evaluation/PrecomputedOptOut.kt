/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.flags.ExperimentationOptOutMode
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * The experimentation opt-out rules of the browser SDK for a saved precomputed configuration
 * (`experimentation-opt-out.ts`): the policy that the current context asks for, and the `evaluation_options` of the
 * response, where the server acknowledges a policy. [ExperimentationOptOut.acknowledges] checks the acknowledgement.
 *
 * The server applies the opt-out when it precomputes the assignments, so an SDK can only check the acknowledgement.
 * It also checks it when the opt-out mode is disabled: a configuration that acknowledges an opt-out was computed for
 * another policy.
 */
internal object PrecomputedOptOut {

    /** The opt-out policy of a context. */
    sealed interface Policy {
        /** The mode is disabled, or the context has no opt-out timestamp. */
        object NotOptedOut : Policy

        /** The subject opted out at [cutoff], a valid timestamp of the context. */
        data class OptedOut(val mode: ExperimentationOptOutMode, val cutoff: String) : Policy
    }

    /**
     * Returns the policy that [context] asks for with [mode], or null when its `dd_experimentation_opt_out_at` member
     * is not a valid timestamp string. Like the browser, the member is checked only when [mode] is not disabled.
     */
    fun policy(context: JsonObject, mode: ExperimentationOptOutMode): Policy? {
        if (mode == ExperimentationOptOutMode.DISABLED || !context.has(ExperimentationOptOut.ATTRIBUTE)) {
            return Policy.NotOptedOut
        }
        val cutoff = stringOrNull(context.get(ExperimentationOptOut.ATTRIBUTE))
        return if (cutoff != null && ExperimentationOptOut.isValidTimestamp(cutoff)) {
            Policy.OptedOut(mode, cutoff)
        } else {
            null
        }
    }

    /**
     * Returns the `evaluation_options` object of the server's response text, or null when it has none. The codec
     * already validated the text, so it is valid JSON.
     */
    fun evaluationOptions(response: String): JsonObject? = try {
        val root = JsonParser.parseString(response) as? JsonObject
        val attributes = (root?.get("data") as? JsonObject)?.get("attributes") as? JsonObject
        attributes?.get(EVALUATION_OPTIONS) as? JsonObject
    } catch (_: JsonParseException) {
        null
    }

    private fun stringOrNull(value: JsonElement?): String? =
        if (value?.isJsonPrimitive == true && value.asJsonPrimitive.isString) value.asString else null

    private const val EVALUATION_OPTIONS = "evaluation_options"
}
