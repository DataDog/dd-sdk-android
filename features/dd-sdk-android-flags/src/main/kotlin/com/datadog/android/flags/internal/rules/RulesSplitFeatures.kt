/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

import com.datadog.android.flags.internal.model.SplitFeature

/** Reads the features of the selected split, and routes them into flag metadata like the browser SDK. */
internal object RulesSplitFeatures {

    /** Flag-metadata prefixes for the [SplitFeature.DESTINATION_HOOK] destination. */
    const val HOOK_PREFIX: String = "__dd_feature."

    /** Flag-metadata prefix for the [SplitFeature.DESTINATION_EXPOSURE] destination. */
    const val EXPOSURE_PREFIX: String = "__dd_exposure_feature."

    /** Flag-metadata prefix for the [SplitFeature.DESTINATION_EVALUATION] destination. */
    const val EVALUATION_PREFIX: String = "__dd_evaluation_feature."

    /** Present, and true, when a feature has the [SplitFeature.DESTINATION_EVALUATION] destination. */
    const val HAS_EVALUATION_FEATURES: String = "__dd_has_evaluation_features"

    /**
     * Returns the valid features, in order. Like the server's evaluator, a valid feature has a non-empty key, a
     * string, finite number or boolean value, and at least one non-empty destination. On a repeated key, the first
     * valid feature wins. Unknown destinations are kept.
     */
    fun features(features: List<UfcFeature>): List<SplitFeature> {
        val keys = HashSet<String>()
        return features.mapNotNull { feature ->
            val value: Any? = when (val featureValue = feature.value) {
                is UfcFeature.Value.StringValue -> featureValue.value
                is UfcFeature.Value.NumberValue -> if (featureValue.value.isFinite()) featureValue.value else null
                is UfcFeature.Value.BoolValue -> featureValue.value
                null -> null
            }
            val destinations = feature.destinations.filter { it.isNotEmpty() }
            val isValid = feature.key.isNotEmpty() && destinations.isNotEmpty()
            if (value != null && isValid &&
                keys.add(feature.key)
            ) {
                SplitFeature(feature.key, value, destinations)
            } else {
                null
            }
        }
    }

    /** Adds one metadata entry for each known destination of each feature. Unknown destinations add nothing. */
    fun addMetadata(features: List<SplitFeature>, metadata: MutableMap<String, Any>) {
        for (feature in features) {
            for (destination in feature.destinations) {
                val prefix = when (destination) {
                    SplitFeature.DESTINATION_HOOK -> HOOK_PREFIX
                    SplitFeature.DESTINATION_EXPOSURE -> EXPOSURE_PREFIX
                    SplitFeature.DESTINATION_EVALUATION -> EVALUATION_PREFIX
                    else -> null
                }
                if (prefix != null) metadata[prefix + feature.key] = feature.value
                if (prefix == EVALUATION_PREFIX) metadata[HAS_EVALUATION_FEATURES] = true
            }
        }
    }
}
