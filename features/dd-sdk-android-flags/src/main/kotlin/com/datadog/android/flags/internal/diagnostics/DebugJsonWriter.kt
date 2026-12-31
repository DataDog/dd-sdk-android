/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.diagnostics

import org.json.JSONArray
import org.json.JSONObject

/** JSON text that [DebugJsonWriter] writes without changes. */
@JvmInline
internal value class RawJson(val json: String)

/**
 * Writes debug values as JSON text, within the depth and node limits of one record.
 *
 * The writer converts each value it does not know to a string, so a value never makes the text invalid.
 */
internal class DebugJsonWriter {
    private val builder = StringBuilder()
    private var nodes = 0

    /** The number of containers replaced because they were nested too deep. */
    var truncatedDepth: Int = 0
        private set

    /** The number of container entries omitted after the node limit. */
    var truncatedNodes: Int = 0
        private set

    fun write(value: Any?): DebugJsonWriter {
        writeValue(value, 0)
        return this
    }

    override fun toString(): String = builder.toString()

    @Suppress("CyclomaticComplexMethod") // One branch for each supported value type.
    private fun writeValue(value: Any?, depth: Int) {
        nodes++
        when (value) {
            null, JSONObject.NULL -> builder.append("null")
            is RawJson -> builder.append(value.json)
            is String -> quote(value, builder)
            is Boolean, is Int, is Long, is Short, is Byte -> builder.append(value.toString())
            is Double -> if (value.isFinite()) builder.append(value.toString()) else quote(value.toString(), builder)
            is Float -> if (value.isFinite()) builder.append(value.toString()) else quote(value.toString(), builder)
            is Enum<*> -> quote(value.name, builder)
            is Throwable -> writeObject(depth) { entry ->
                entry("type", value.javaClass.name)
                entry("message", value.message)
            }
            is Map<*, *> -> writeObject(depth) { entry -> value.forEach { (key, item) -> entry(key, item) } }
            is JSONObject -> writeObject(depth) { entry -> value.keys().forEach { key -> entry(key, value.opt(key)) } }
            is Iterable<*> -> writeArray(depth) { element -> value.forEach { element(it) } }
            is Array<*> -> writeArray(depth) { element -> value.forEach { element(it) } }
            is JSONArray -> writeArray(depth) { element ->
                for (index in 0 until value.length()) element(value.opt(index))
            }
            else -> quote(value.toString(), builder)
        }
    }

    // Entries after the node limit are counted, not written.
    private fun writeObject(depth: Int, entries: (entry: (key: Any?, value: Any?) -> Unit) -> Unit) {
        if (depth >= MAX_DEPTH) {
            truncateDepth()
            return
        }
        builder.append('{')
        var written = 0
        entries { key, value ->
            if (nodes >= MAX_NODES) {
                truncatedNodes++
            } else {
                if (written++ > 0) builder.append(',')
                quote(key.toString(), builder)
                builder.append(':')
                writeValue(value, depth + 1)
            }
        }
        builder.append('}')
    }

    private fun writeArray(depth: Int, elements: (element: (value: Any?) -> Unit) -> Unit) {
        if (depth >= MAX_DEPTH) {
            truncateDepth()
            return
        }
        builder.append('[')
        var written = 0
        elements { value ->
            if (nodes >= MAX_NODES) {
                truncatedNodes++
            } else {
                if (written++ > 0) builder.append(',')
                writeValue(value, depth + 1)
            }
        }
        builder.append(']')
    }

    private fun truncateDepth() {
        truncatedDepth++
        quote(TRUNCATED, builder)
    }

    companion object {
        // Same limits as the browser SDK debug snapshots.
        internal const val MAX_DEPTH = 64
        internal const val MAX_NODES = 10_000
        internal const val TRUNCATED = "[truncated]"

        private const val UNICODE_ESCAPE_RADIX = 16
        private const val UNICODE_ESCAPE_DIGITS = 4
        private const val LINE_SEPARATOR = ' '
        private const val PARAGRAPH_SEPARATOR = ' '
        private const val MAX_ONE_BYTE_CHAR = 0x7F
        private const val MAX_TWO_BYTE_CHAR = 0x7FF
        private const val ONE_BYTE = 1
        private const val TWO_BYTES = 2
        private const val THREE_BYTES = 3
        private const val SURROGATE_PAIR_BYTES = 4

        /** Appends [value] as a JSON string. */
        internal fun quote(value: CharSequence, builder: StringBuilder) {
            builder.append('"')
            for (index in 0 until value.length) appendEscaped(value[index], builder)
            builder.append('"')
        }

        /** The UTF-8 size of [value]. */
        internal fun utf8Size(value: CharSequence): Int {
            var size = 0
            var index = 0
            while (index < value.length) {
                val char = value[index]
                size += when {
                    char.code <= MAX_ONE_BYTE_CHAR -> ONE_BYTE
                    char.code <= MAX_TWO_BYTE_CHAR -> TWO_BYTES
                    char.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate() -> {
                        index++
                        SURROGATE_PAIR_BYTES
                    }
                    else -> THREE_BYTES
                }
                index++
            }
            return size
        }

        /**
         * Splits [value] into parts whose JSON string form, without the quotes, is at most [maxEscapedBytes] in
         * UTF-8. A part never splits a surrogate pair.
         */
        internal fun splitEscaped(value: String, maxEscapedBytes: Int): List<String> {
            val parts = mutableListOf<String>()
            val part = StringBuilder()
            val escaped = StringBuilder()
            var partBytes = 0
            var index = 0
            while (index < value.length) {
                val pair = value[index].isHighSurrogate() && index + 1 < value.length &&
                    value[index + 1].isLowSurrogate()
                val end = if (pair) index + 2 else index + 1
                escaped.clear()
                for (position in index until end) appendEscaped(value[position], escaped)
                val bytes = utf8Size(escaped)
                if (partBytes + bytes > maxEscapedBytes && part.isNotEmpty()) {
                    parts.add(part.toString())
                    part.clear()
                    partBytes = 0
                }
                for (position in index until end) part.append(value[position])
                partBytes += bytes
                index = end
            }
            if (part.isNotEmpty() || parts.isEmpty()) parts.add(part.toString())
            return parts
        }

        private fun appendEscaped(char: Char, builder: StringBuilder) {
            when (char) {
                '"' -> builder.append("\\\"")
                '\\' -> builder.append("\\\\")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                '\b' -> builder.append("\\b")
                '\u000C' -> builder.append("\\f")
                else -> if (char < ' ' || char == LINE_SEPARATOR || char == PARAGRAPH_SEPARATOR) {
                    builder.append("\\u")
                    val hex = char.code.toString(UNICODE_ESCAPE_RADIX)
                    repeat(UNICODE_ESCAPE_DIGITS - hex.length) { builder.append('0') }
                    builder.append(hex)
                } else {
                    builder.append(char)
                }
            }
        }
    }
}
