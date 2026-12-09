/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.UnparsedFlag

/**
 * An exposure as the browser SDK's exposure cache stores it.
 *
 * [key] identifies the flag and the subject: the flag key, the targeting key and the attributes. [value] identifies
 * the whole exposure: the key fields, the allocation, the variant, the split serial id and the configuration id.
 * An exposure is a repeat when the cache maps its [key] to the same [value]. So new attributes give a new key, and a
 * new assignment or configuration gives a new value for the same key. Split features are not part of the entry, so a
 * change of features alone is a repeat.
 *
 * Both are hashes (see [ExposureCacheHash]), so the cache stores no subject data.
 */
internal data class ExposureCacheEntry(val key: Long, val value: Long) {

    /** The persisted form: [key] then [value], as hexadecimal digits. */
    fun encode(): String = ExposureCacheHash.toHex(key) + ExposureCacheHash.toHex(value)

    internal companion object {
        /**
         * Creates the entry of the exposure of [flag] for [flagKey]. [context] is the subject, without the assignment
         * token. [configurationId] identifies the evaluated configuration, or is null when unknown.
         */
        fun create(
            flagKey: String,
            flag: UnparsedFlag,
            context: EvaluationContext,
            configurationId: String?
        ): ExposureCacheEntry {
            val subject = subjectFields(context)
            val key = ExposureCacheHash.of(listOf(KEY_FIELDS, flagKey) + subject)
            val value = ExposureCacheHash.of(
                listOf(VALUE_FIELDS, flag.allocationKey, flagKey, flag.variationKey, flag.serialId?.toString()) +
                    subject +
                    configurationId
            )
            return ExposureCacheEntry(key, value)
        }

        /** Reads an entry written by [encode], or returns null for any other text. */
        fun decode(text: String): ExposureCacheEntry? {
            if (text.length != ExposureCacheHash.HEX_LENGTH * 2) return null
            val key = ExposureCacheHash.fromHex(text, 0)
            val value = ExposureCacheHash.fromHex(text, ExposureCacheHash.HEX_LENGTH)
            return if (key != null && value != null) ExposureCacheEntry(key, value) else null
        }

        private fun subjectFields(context: EvaluationContext): List<String> {
            // Map order has no meaning, so the same attributes in another order are the same subject.
            val attributes = context.attributes.entries.toList().sortedBy { it.key }
            return listOf(context.targetingKey, attributes.size.toString()) +
                attributes.flatMap { listOf(it.key, it.value) }
        }

        // Keep key and value hashes apart even when their other fields match.
        private const val KEY_FIELDS = "key"
        private const val VALUE_FIELDS = "value"
    }
}
