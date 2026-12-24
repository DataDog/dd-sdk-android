/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.internal.gson.safeGetAsJsonArray
import com.datadog.android.sessionreplay.internal.gson.safeGetAsJsonObject
import com.datadog.android.sessionreplay.internal.gson.safeGetAsLong
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * Locates the records in the UTF-8 JSON of an [EnrichedRecord], without building a JSON tree: a
 * batch can take up to 10 MB, and its tree is about 10 times larger than that.
 *
 * It works directly on bytes, because all the JSON structural characters are ASCII, and ASCII bytes
 * are never part of a multi-byte UTF-8 sequence.
 *
 * An instance is meant to scan its [data] only once.
 */
@Suppress("TooManyFunctions")
internal class EnrichedRecordScanner(
    private val data: ByteArray,
    private val internalLogger: InternalLogger
) {

    private var position = 0

    // Content of the last string read, without the quotes
    private var stringStart = 0
    private var stringEnd = 0
    private var stringHasEscapes = false

    // For each open container, the byte which ends it
    private var containerEnds = ByteArray(INITIAL_DEPTH)

    /**
     * Returns the records which have a valid timestamp, or null if the RUM context is incomplete or
     * if there are no records.
     * @throws JsonParseException if the JSON is malformed.
     */
    @Throws(JsonParseException::class)
    fun scan(): SerializedEnrichedRecord? {
        var applicationId: String? = null
        var sessionId: String? = null
        var viewId: String? = null
        var records: List<SerializedRecord>? = null
        readObject {
            when {
                isKey(APPLICATION_ID_KEY) -> applicationId = readString()
                isKey(SESSION_ID_KEY) -> sessionId = readString()
                isKey(VIEW_ID_KEY) -> viewId = readString()
                isKey(RECORDS_KEY) -> records = readRecords()
                else -> skipValue()
            }
        }
        if (nextToken() != END_OF_DATA) failMalformed()

        val rumContext = resolveRumContext(applicationId, sessionId, viewId)
        return records?.let { nonNullRecords ->
            rumContext?.let { SerializedEnrichedRecord(it, nonNullRecords) }
        }
    }

    // region Records

    private fun resolveRumContext(
        applicationId: String?,
        sessionId: String?,
        viewId: String?
    ): SessionReplayRumContext? {
        if (applicationId == null || sessionId == null || viewId == null) {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.TELEMETRY,
                { BatchesToSegmentsMapper.ILLEGAL_STATE_ENRICHED_RECORD_ERROR_MESSAGE },
                null,
                true
            )
            return null
        }
        return SessionReplayRumContext(
            applicationId = applicationId,
            sessionId = sessionId,
            viewId = viewId
        )
    }

    @Suppress("ReturnCount")
    private fun readRecords(): List<SerializedRecord>? {
        if (nextToken() != ARRAY_START) {
            readElement().safeGetAsJsonArray(internalLogger)
            return null
        }
        position++
        if (nextToken() == ARRAY_END) {
            position++
            return null
        }
        val records = mutableListOf<SerializedRecord>()
        do {
            if (nextToken() == OBJECT_START) {
                readRecord()?.let { records.add(it) }
            } else {
                readElement().safeGetAsJsonObject(internalLogger)
            }
        } while (hasNext(ARRAY_END))
        return records
    }

    private fun readRecord(): SerializedRecord? {
        val startIndex = position
        var timestamp: Long? = null
        var type: Long? = null
        readObject {
            when {
                isKey(TIMESTAMP_KEY) -> timestamp = readLong()
                isKey(TYPE_KEY) -> type = readLong()
                else -> skipValue()
            }
        }
        return timestamp?.let {
            SerializedRecord(
                source = data,
                startIndex = startIndex,
                endIndex = position,
                timestamp = it,
                type = type
            )
        }
    }

    // endregion

    // region Values

    private inline fun readObject(onKey: () -> Unit) {
        if (nextToken() != OBJECT_START) failMalformed()
        position++
        if (nextToken() == OBJECT_END) {
            position++
            return
        }
        do {
            skipKey()
            onKey()
        } while (hasNext(OBJECT_END))
    }

    private fun readString(): String? {
        if (nextToken() == QUOTE) {
            val start = position
            skipString()
            if (!stringHasEscapes) return decode(stringStart, stringEnd)
            position = start
        }
        val element = readElement()
        @Suppress("UnsafeThirdPartyFunctionCall") // JsonPrimitive.getAsString does not throw
        return if (element.isJsonPrimitive) element.asString else null
    }

    private fun readLong(): Long? {
        val start = nextTokenPosition()
        skipValue()
        val element = decode(start, position).let { value ->
            value.toLongOrNull()?.let { return it }
            // Unusual value (quoted, decimal, invalid…)
            parse(value)
        }
        return if (element.isJsonPrimitive) element.asJsonPrimitive.safeGetAsLong(internalLogger) else null
    }

    private fun readElement(): JsonElement {
        val start = nextTokenPosition()
        skipValue()
        return parse(decode(start, position))
    }

    private fun parse(json: String): JsonElement {
        @Suppress("UnsafeThirdPartyFunctionCall") // JsonParseException is declared by scan()
        return JsonParser.parseString(json)
    }

    private fun decode(startIndex: Int, endIndex: Int): String {
        return String(data, startIndex, endIndex - startIndex, Charsets.UTF_8)
    }

    // endregion

    // region Tokens

    /**
     * Skips a value of any type. It is iterative, because the records coming from a WebView can be
     * deeply nested.
     */
    private fun skipValue() {
        var depth = 0
        do {
            val token = nextToken()
            if (token == OBJECT_START || token == ARRAY_START) {
                val containerEnd = if (token == OBJECT_START) OBJECT_END else ARRAY_END
                if (depth == containerEnds.size) {
                    @Suppress("UnsafeThirdPartyFunctionCall") // the size is positive
                    containerEnds = containerEnds.copyOf(depth * 2)
                }
                containerEnds[depth++] = containerEnd.toByte()
                position++
                if (nextToken() != containerEnd) {
                    if (containerEnd == OBJECT_END) skipKey()
                    continue
                }
                position++
                depth--
            } else if (token == QUOTE) {
                skipString()
            } else {
                skipLiteral()
            }
            // A value just ended: close the containers which end with it
            while (depth > 0) {
                val containerEnd = containerEnds[depth - 1].toInt()
                if (hasNext(containerEnd)) {
                    if (containerEnd == OBJECT_END) skipKey()
                    break
                }
                depth--
            }
        } while (depth > 0)
    }

    /**
     * Consumes the separator between two values, or the end of their container.
     */
    private fun hasNext(containerEnd: Int): Boolean {
        val token = nextToken()
        if (token != COMMA && token != containerEnd) failMalformed()
        position++
        return token == COMMA
    }

    private fun skipKey() {
        if (nextToken() != QUOTE) failMalformed()
        skipString()
        if (nextToken() != COLON) failMalformed()
        position++
    }

    private fun skipString() {
        val bytes = data
        var index = position + 1
        stringStart = index
        stringHasEscapes = false
        while (index < bytes.size) {
            when (bytes[index].toInt()) {
                QUOTE -> {
                    stringEnd = index
                    position = index + 1
                    return
                }

                BACKSLASH -> {
                    stringHasEscapes = true
                    index += escapeLength(index)
                }

                else -> index++
            }
        }
        failMalformed()
    }

    private fun escapeLength(index: Int): Int {
        val escaped = if (index + 1 < data.size) data[index + 1].toInt().toChar() else null
        if (escaped == 'u') {
            val end = index + UNICODE_ESCAPE_LENGTH
            if (end > data.size) failMalformed()
            for (i in index + SIMPLE_ESCAPE_LENGTH until end) {
                if (data[i].toInt().toChar() !in HEX_DIGITS) failMalformed()
            }
            return UNICODE_ESCAPE_LENGTH
        }
        if (escaped == null || escaped !in SIMPLE_ESCAPES) failMalformed()
        return SIMPLE_ESCAPE_LENGTH
    }

    /**
     * Skips a number, a boolean or null. As in Gson, the exact value is not validated: for example,
     * NaN is accepted.
     */
    private fun skipLiteral() {
        val start = position
        while (position < data.size && isLiteral(data[position].toInt().toChar())) position++
        if (position == start) failMalformed()
    }

    private fun isLiteral(char: Char): Boolean {
        return char in '0'..'9' || char in 'a'..'z' || char in 'A'..'Z' || char == '-' || char == '+' || char == '.'
    }

    private fun nextTokenPosition(): Int {
        nextToken()
        return position
    }

    private fun nextToken(): Int {
        while (position < data.size) {
            when (val token = data[position].toInt()) {
                SPACE, LINE_FEED, CARRIAGE_RETURN, TAB -> position++
                else -> return token
            }
        }
        return END_OF_DATA
    }

    private fun isKey(key: ByteArray): Boolean {
        if (stringEnd - stringStart != key.size) return false
        var index = 0
        while (index < key.size && data[stringStart + index] == key[index]) index++
        return index == key.size
    }

    private fun failMalformed(): Nothing {
        @Suppress("ThrowingInternalException") // declared by scan()
        throw JsonParseException(MALFORMED_JSON_ERROR_MESSAGE + position)
    }

    // endregion

    internal companion object {
        internal const val MALFORMED_JSON_ERROR_MESSAGE = "Malformed enriched record at byte "

        private const val INITIAL_DEPTH = 32

        // Not a valid byte value
        private const val END_OF_DATA = Int.MIN_VALUE

        private const val OBJECT_START = '{'.code
        private const val OBJECT_END = '}'.code
        private const val ARRAY_START = '['.code
        private const val ARRAY_END = ']'.code
        private const val COMMA = ','.code
        private const val COLON = ':'.code
        private const val QUOTE = '"'.code
        private const val BACKSLASH = '\\'.code
        private const val SPACE = ' '.code
        private const val LINE_FEED = '\n'.code
        private const val CARRIAGE_RETURN = '\r'.code
        private const val TAB = '\t'.code

        private const val SIMPLE_ESCAPES = "\"\\/bfnrt"
        private const val SIMPLE_ESCAPE_LENGTH = 2
        private const val UNICODE_ESCAPE_LENGTH = 6
        private const val HEX_DIGITS = "0123456789abcdefABCDEF"

        private val APPLICATION_ID_KEY = EnrichedRecord.APPLICATION_ID_KEY.toByteArray(Charsets.UTF_8)
        private val SESSION_ID_KEY = EnrichedRecord.SESSION_ID_KEY.toByteArray(Charsets.UTF_8)
        private val VIEW_ID_KEY = EnrichedRecord.VIEW_ID_KEY.toByteArray(Charsets.UTF_8)
        private val RECORDS_KEY = EnrichedRecord.RECORDS_KEY.toByteArray(Charsets.UTF_8)
        private val TIMESTAMP_KEY = BatchesToSegmentsMapper.TIMESTAMP_KEY.toByteArray(Charsets.UTF_8)
        private val TYPE_KEY = "type".toByteArray(Charsets.UTF_8)
    }
}
