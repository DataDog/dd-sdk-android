/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonParseException
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

/**
 * Reads strict JSON (RFC 8259), as the browser SDK and the server's evaluator parse it.
 *
 * Gson 2.10 has no strict mode. Its non-lenient reader still accepts the keywords in any case (`TRUE`, `Null`) and
 * control characters inside strings, and it throws [NumberFormatException] for a `\u` escape that is not
 * hexadecimal. So the tokens are checked first, and Gson then checks the structure.
 */
internal object StrictJson {

    private const val INVALID = -1
    private const val UNICODE_ESCAPE_DIGITS = 4
    private const val SIMPLE_ESCAPES = "\"\\/bfnrt"
    private const val HEX_DIGITS = "0123456789abcdefABCDEF"
    private const val STRUCTURAL = " \t\r\n{}[]:,"

    // A literal: a keyword, or a number with the JSON grammar (no leading zero, no `+`, no `.5`, no `NaN`).
    private val LITERAL = Regex("true|false|null|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: Gson has a built-in adapter for JsonElement.
    private val JSON_ELEMENT_ADAPTER: TypeAdapter<JsonElement> by lazy { Gson().getAdapter(JsonElement::class.java) }

    /** Returns the value of [text], or null when [text] is not exactly one strict JSON document. */
    fun parse(text: String): JsonElement? = if (hasStrictTokens(text)) {
        try {
            @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the reader is never null.
            val reader = JsonReader(StringReader(text))
            val value = JSON_ELEMENT_ADAPTER.read(reader)
            if (reader.peek() == JsonToken.END_DOCUMENT) value else null
        } catch (_: IOException) {
            null
        } catch (_: JsonParseException) {
            null
        } catch (_: IllegalStateException) {
            null
        } catch (_: NumberFormatException) {
            // The token check already rejects a malformed `\u` escape, which Gson reports this way.
            null
        }
    } else {
        null
    }

    /** Whether every token of [text] is a structural character, white space, a string or a literal of JSON. */
    private fun hasStrictTokens(text: String): Boolean {
        var index = 0
        while (index >= 0 && index < text.length) {
            index = when (text[index]) {
                in STRUCTURAL -> index + 1
                '"' -> stringEnd(text, index + 1)
                else -> literalEnd(text, index)
            }
        }
        return index == text.length
    }

    /** Returns the index after the string that starts at [start], after its opening quote, or [INVALID]. */
    private fun stringEnd(text: String, start: Int): Int {
        var index = start
        while (index >= start && index < text.length) {
            val char = text[index]
            index = when {
                char == '"' -> return index + 1
                char < ' ' -> INVALID
                char == '\\' -> escapeEnd(text, index + 1)
                else -> index + 1
            }
        }
        return INVALID
    }

    /** Returns the index after the escape whose letter is at [start], or [INVALID]. */
    private fun escapeEnd(text: String, start: Int): Int {
        val letter = text.getOrNull(start)
        val digitsEnd = start + 1 + UNICODE_ESCAPE_DIGITS
        return when {
            letter == null -> INVALID
            letter in SIMPLE_ESCAPES -> start + 1
            letter == 'u' && isHex(text, start + 1, digitsEnd) -> digitsEnd
            else -> INVALID
        }
    }

    private fun isHex(text: String, start: Int, end: Int): Boolean =
        end <= text.length && (start until end).all { text[it] in HEX_DIGITS }

    /** Returns the index after the literal at [start], or [INVALID] when it is not a keyword or a number. */
    private fun literalEnd(text: String, start: Int): Int {
        @Suppress("UnsafeThirdPartyFunctionCall") // Safe: start is an index of text.
        val end = LITERAL.matchAt(text, start)?.range?.last?.plus(1) ?: return INVALID
        return if (end == text.length || text[end] in STRUCTURAL) end else INVALID
    }
}
