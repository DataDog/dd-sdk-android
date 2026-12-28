/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.constraints

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.constraints.StringTransform
import com.datadog.android.core.internal.utils.toMutableMap
import java.util.Locale

/**
 * Data constraints validator per Datadog requirements.
 *
 * @param internalLogger Internal logger.
 */
class DatadogDataConstraints(private val internalLogger: InternalLogger) : DataConstraints {

    // region DataConstraints

    /** @inheritdoc */
    override fun validateTags(tags: List<String>): List<String> {
        val convertedTags = tags.mapNotNull {
            val tag = convertTag(it)
            if (tag == null) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.USER,
                    { "\"$it\" is an invalid tag, and was ignored." }
                )
            } else if (tag != it) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    { "tag \"$it\" was modified to \"$tag\" to match our constraints." },
                    onlyOnce = true
                )
            }
            tag
        }
        val discardedCount = convertedTags.size - MAX_TAG_COUNT
        if (discardedCount > 0) {
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { "too many tags were added, $discardedCount had to be discarded." }
            )
        }
        return convertedTags.take(MAX_TAG_COUNT)
    }

    /** @inheritdoc */
    override fun <T> validateAttributes(
        attributes: Map<String, T>,
        keyPrefix: String?,
        attributesGroupName: String?,
        reservedKeys: Set<String>
    ): MutableMap<String, T> {
        // prefix = "a.b" => dotCount = 1+1 ("a.b." + key)
        val prefixDotCount = keyPrefix?.let { it.count { character -> character == '.' } + 1 } ?: 0
        val convertedAttributes = attributes.mapNotNull {
            // We need this in case the attributes are added from JAVA code and a null key may be
            // passed.
            @Suppress("SENSELESS_COMPARISON")
            if (it.key == null) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.USER,
                    { "\"$it\" is an invalid attribute, and was ignored." }
                )
                null
            } else if (it.key in reservedKeys) {
                internalLogger.log(
                    InternalLogger.Level.ERROR,
                    InternalLogger.Target.USER,
                    { "\"$it\" key was in the reservedKeys set, and was dropped." }
                )
                null
            } else {
                val key = convertAttributeKey(it.key, prefixDotCount)
                if (key != it.key) {
                    internalLogger.log(
                        InternalLogger.Level.WARN,
                        InternalLogger.Target.USER,
                        {
                            "Key \"${it.key}\" " +
                                "was modified to \"$key\" to match our constraints."
                        }
                    )
                }
                key to it.value
            }
        }
        val discardedCount = convertedAttributes.size - MAX_ATTR_COUNT
        if (discardedCount > 0) {
            val warningMessage = resolveDiscardedAttrsWarning(
                attributesGroupName,
                discardedCount
            )
            internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { warningMessage }
            )
        }
        return convertedAttributes.take(MAX_ATTR_COUNT).toMutableMap()
    }

    /** @inheritdoc */
    override fun validateTimings(timings: Map<String, Long>): MutableMap<String, Long> {
        return timings.mapKeys { entry ->
            val sanitizedKey = entry.key
                .replaceInvalidCharacters(INVALID_TIMING_KEY_CHARACTER_REGEX) { isValidTimingKeyCharacter(it) }
            if (sanitizedKey != entry.key) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.USER,
                    {
                        CUSTOM_TIMING_KEY_REPLACED_WARNING.format(
                            Locale.US,
                            entry.key,
                            sanitizedKey
                        )
                    }
                )
            }
            sanitizedKey
        }.toMutableMap()
    }

    // Validation runs for every tag and timing of every event, and each Regex call allocates a native Matcher,
    // so the regex is used only if there is something to replace.
    private inline fun String.replaceInvalidCharacters(
        invalidCharacterRegex: Regex,
        isValid: (Char) -> Boolean
    ): String = if (all { isValid(it) }) this else replace(invalidCharacterRegex, "_")

    // Must accept the same characters as INVALID_TIMING_KEY_CHARACTER_REGEX
    private fun isValidTimingKeyCharacter(character: Char): Boolean = when (character) {
        in 'a'..'z', in 'A'..'Z', in '0'..'9', '-', '_', '.', '@', '$' -> true
        else -> false
    }

    // Must accept the same characters as INVALID_TAG_CHARACTER_REGEX
    private fun isValidTagCharacter(character: Char): Boolean = when (character) {
        in 'a'..'z', in '0'..'9', '_', ':', '.', '/', '-' -> true
        else -> false
    }

    private fun resolveDiscardedAttrsWarning(
        attributesGroupName: String?,
        discardedCount: Int
    ): String {
        return if (attributesGroupName != null) {
            "Too many attributes were added for [$attributesGroupName], " +
                "$discardedCount had to be discarded."
        } else {
            "Too many attributes were added, " +
                "$discardedCount had to be discarded."
        }
    }

    // endregion

    // region Internal/Tag

    @Suppress("UnsafeThirdPartyFunctionCall") // substring IndexOutOfBounds is impossible here
    private val tagTransforms = listOf<StringTransform>(
        // Tags must be lowercase
        { it.lowercase(Locale.US) },
        // Tags must start with a letter
        { if (it.getOrNull(0) !in 'a'..'z') null else it },
        // Tags convert illegal characters to underscore
        { tag -> tag.replaceInvalidCharacters(INVALID_TAG_CHARACTER_REGEX) { isValidTagCharacter(it) } },
        // Tags cannot end with a colon
        { if (it.endsWith(':')) it.substring(0, it.lastIndex) else it },
        // Tags can be up to 200 characters long
        { if (it.length > MAX_TAG_LENGTH) it.substring(0, MAX_TAG_LENGTH) else it },
        // Dismiss tags with reserved keys
        { if (isKeyReserved(it)) null else it }
    )

    private fun convertTag(rawTag: String?): String? {
        return tagTransforms.fold(rawTag) { tag, transform ->
            @Suppress("UnsafeThirdPartyFunctionCall") // internal safe call
            if (tag == null) null else transform.invoke(tag)
        }
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // substring IndexOutOfBounds is impossible here
    private fun isKeyReserved(tag: String): Boolean {
        val firstColon = tag.indexOf(':')
        return if (firstColon > 0) {
            val key = tag.substring(0, firstColon)
            key in reservedTagKeys
        } else {
            false
        }
    }

    // endregion

    // region Internal/Attribute

    private fun convertAttributeKey(rawKey: String, prefixDotCount: Int): String {
        var dotCount = prefixDotCount
        val mapped = rawKey.map {
            if (it == '.') {
                dotCount++
                if (dotCount > MAX_DEPTH_LEVEL) '_' else it
            } else {
                it
            }
        }
        return String(mapped.toCharArray())
    }

    // endregion

    internal companion object {

        private const val MAX_TAG_LENGTH = 200
        private const val MAX_TAG_COUNT = 100

        private const val MAX_ATTR_COUNT = 1900
        private const val MAX_DEPTH_LEVEL = 9

        internal const val CUSTOM_TIMING_KEY_REPLACED_WARNING = "Invalid timing name: %s," +
            " sanitized to: %s"

        private val INVALID_TIMING_KEY_CHARACTER_REGEX = Regex("[^a-zA-Z0-9\\-_.@$]")
        private val INVALID_TAG_CHARACTER_REGEX = Regex("[^a-z0-9_:./-]")

        private val reservedTagKeys = setOf(
            "host",
            "device",
            "source"
        )
    }
}
