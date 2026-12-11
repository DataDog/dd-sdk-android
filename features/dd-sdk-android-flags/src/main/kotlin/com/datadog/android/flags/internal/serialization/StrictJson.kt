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
 *
 * Gson also rejects a number of 1,024 characters or more, which strict JSON allows. [isValid] checks the structure
 * of such a document with each long number replaced by `0`. [parse] cannot give the value of a long number, so it
 * returns null for such a document.
 */
internal object StrictJson {

    private const val INVALID = -1
    private const val UNICODE_ESCAPE_DIGITS = 4
    private const val SIMPLE_ESCAPES = "\"\\/bfnrt"
    private const val HEX_DIGITS = "0123456789abcdefABCDEF"
    private const val STRUCTURAL = " \t\r\n{}[]:,"

    // The length from which a literal is replaced by `0` before Gson checks the structure. Gson reads up to 1,023.
    private const val LONG_LITERAL = 256

    // A literal: a keyword, or a number with the JSON grammar (no leading zero, no `+`, no `.5`, no `NaN`).
    private val LITERAL = Regex("true|false|null|-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?")

    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: Gson has a built-in adapter for JsonElement.
    private val JSON_ELEMENT_ADAPTER: TypeAdapter<JsonElement> by lazy { Gson().getAdapter(JsonElement::class.java) }

    /**
     * Returns the value of [text], or null when [text] is not exactly one strict JSON document, or when it has a
     * number that Gson cannot read (see [StrictJson]).
     */
    fun parse(text: String): JsonElement? = if (longLiterals(text)?.isEmpty() == true) read(text) else null

    /** Whether [text] is exactly one strict JSON document. */
    fun isValid(text: String): Boolean {
        val longLiterals = longLiterals(text)
        return when {
            longLiterals == null -> false
            longLiterals.isEmpty() -> read(text) != null
            // The tokens are strict JSON, so a valid number can stand in for each long one.
            else -> read(withShortLiterals(text, longLiterals)) != null
        }
    }

    private fun read(text: String): JsonElement? = try {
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

    /**
     * Returns the literals of [text] of [LONG_LITERAL] characters or more, or null when a token of [text] is not a
     * structural character, white space, a string or a literal of JSON.
     */
    private fun longLiterals(text: String): List<IntRange>? {
        val longLiterals = mutableListOf<IntRange>()
        var index = 0
        while (index >= 0 && index < text.length) {
            val start = index
            index = when (text[index]) {
                in STRUCTURAL -> index + 1
                '"' -> stringEnd(text, index + 1)
                else -> {
                    val end = literalEnd(text, index)
                    if (end - start >= LONG_LITERAL) longLiterals.add(start until end)
                    end
                }
            }
        }
        return if (index == text.length) longLiterals else null
    }

    /** Returns [text] with each of the [literals] replaced by `0`. */
    @Suppress("UnsafeThirdPartyFunctionCall") // Safe: the literals are ranges of text, in order and apart.
    private fun withShortLiterals(text: String, literals: List<IntRange>): String {
        val short = StringBuilder()
        var copied = 0
        for (literal in literals) {
            short.append(text, copied, literal.first).append('0')
            copied = literal.last + 1
        }
        return short.append(text, copied, text.length).toString()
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
