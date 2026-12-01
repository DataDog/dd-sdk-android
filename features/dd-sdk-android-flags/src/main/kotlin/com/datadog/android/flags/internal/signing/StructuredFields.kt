/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing

import okio.ByteString.Companion.decodeBase64

/** An RFC 8941 bare item. */
internal sealed class SfBareItem {
    data class Integer(val value: Long) : SfBareItem()

    /** [thousandths] keeps the exact parsed value, so the serializer writes it back without rounding. */
    data class Decimal(val thousandths: Long) : SfBareItem()
    data class Text(val value: String) : SfBareItem()
    data class Token(val value: String) : SfBareItem()
    class Bytes(val value: ByteArray) : SfBareItem()
    data class Bool(val value: Boolean) : SfBareItem()
}

/** A dictionary member value: an item or an inner list, each with its parameters in received order. */
internal sealed class SfMember {
    abstract val parameters: List<Pair<String, SfBareItem>>

    class Item(val value: SfBareItem, override val parameters: List<Pair<String, SfBareItem>>) : SfMember()
    class InnerList(val items: List<Item>, override val parameters: List<Pair<String, SfBareItem>>) : SfMember()
}

/**
 * Strict RFC 8941 section 4.2 parser for dictionaries, and the section 4.1 serializer for the parts that a signature
 * base needs. Two changes from RFC 8941 keep a proof unambiguous: [dictionary] keeps every member of a duplicate key,
 * and a duplicate parameter key fails. Every failure is the v2 [rule] of the caller.
 */
@Suppress("MagicNumber", "TooManyFunctions") // RFC 8941 length limits; one function for each grammar rule.
internal class StructuredFields private constructor(private val text: String, private val rule: String) {
    private var index = 0

    private fun peek(): Char? = if (index < text.length) text[index] else null

    private fun take(): Char = peek()?.also { index++ } ?: fail()

    private fun fail(): Nothing = v2Failure(rule)

    private fun check(condition: Boolean) {
        if (!condition) fail()
    }

    private fun slice(start: Int, end: Int): String = try {
        text.substring(start, end)
    } catch (_: IndexOutOfBoundsException) {
        fail()
    }

    private fun skipSpaces() {
        while (peek() == ' ') index++
    }

    private fun skipOws() {
        while (peek() == ' ' || peek() == '\t') index++
    }

    private fun parseDictionary(): List<Pair<String, SfMember>> {
        skipSpaces()
        val members = mutableListOf<Pair<String, SfMember>>()
        while (index < text.length) {
            val key = key()
            val value = if (peek() == '=') {
                index++
                if (peek() == '(') innerList() else item()
            } else {
                SfMember.Item(SfBareItem.Bool(true), parameters())
            }
            members.add(key to value)
            skipOws()
            if (index == text.length) break
            check(take() == ',')
            skipOws()
            check(index < text.length)
        }
        return members
    }

    private fun innerList(): SfMember.InnerList {
        check(take() == '(')
        val items = mutableListOf<SfMember.Item>()
        while (true) {
            skipSpaces()
            if (peek() == ')') {
                index++
                return SfMember.InnerList(items, parameters())
            }
            items.add(item())
            check(peek() == ' ' || peek() == ')')
        }
    }

    private fun item(): SfMember.Item = SfMember.Item(bareItem(), parameters())

    private fun parameters(): List<Pair<String, SfBareItem>> {
        val parameters = mutableListOf<Pair<String, SfBareItem>>()
        while (peek() == ';') {
            index++
            skipSpaces()
            val key = key()
            val value = if (peek() == '=') {
                index++
                bareItem()
            } else {
                SfBareItem.Bool(true)
            }
            check(parameters.none { it.first == key })
            parameters.add(key to value)
        }
        return parameters
    }

    private fun key(): String {
        val first = peek()
        check(first != null && (first in 'a'..'z' || first == '*'))
        val start = index
        while (peek()?.let { it in 'a'..'z' || it in '0'..'9' || it in KEY_SYMBOLS } == true) index++
        return slice(start, index)
    }

    private fun bareItem(): SfBareItem {
        val first = peek() ?: fail()
        return when {
            first == '-' || first in '0'..'9' -> number()
            first == '"' -> string()
            first == '*' || first.isAsciiLetter() -> token()
            first == ':' -> byteSequence()
            first == '?' -> boolean()
            else -> fail()
        }
    }

    @Suppress("CyclomaticComplexMethod") // One branch for each RFC 8941 section 4.2.4 step.
    private fun number(): SfBareItem {
        val negative = peek() == '-'
        if (negative) index++
        check(peek()?.let { it in '0'..'9' } == true)
        val integer = StringBuilder()
        val fraction = StringBuilder()
        var decimal = false
        while (true) {
            val next = peek()
            when {
                next != null && next in '0'..'9' -> (if (decimal) fraction else integer).append(next)
                next == '.' && !decimal -> {
                    check(integer.length <= 12)
                    decimal = true
                }
                else -> break
            }
            index++
            check(if (decimal) integer.length + fraction.length < 16 else integer.length <= 15)
        }
        val whole = integer.toString().toLongOrNull() ?: fail()
        if (!decimal) return SfBareItem.Integer(if (negative) -whole else whole)
        check(fraction.length in 1..3)
        val value = whole * 1000 + (fraction.toString().padEnd(3, '0').toLongOrNull() ?: fail())
        return SfBareItem.Decimal(if (negative) -value else value)
    }

    private fun string(): SfBareItem {
        take()
        val value = StringBuilder()
        while (true) {
            when (val next = take()) {
                '\\' -> {
                    val escaped = take()
                    check(escaped == '"' || escaped == '\\')
                    value.append(escaped)
                }
                '"' -> return SfBareItem.Text(value.toString())
                else -> {
                    check(next.code in PRINTABLE)
                    value.append(next)
                }
            }
        }
    }

    private fun token(): SfBareItem {
        val start = index++
        while (peek()?.let { it.isTokenChar() || it == ':' || it == '/' } == true) index++
        return SfBareItem.Token(slice(start, index))
    }

    // RFC 8941 section 4.2.7: absent padding is allowed, and the parser does not check the pad bits.
    private fun byteSequence(): SfBareItem {
        take()
        val end = text.indexOf(':', index)
        check(end >= 0)
        val encoded = slice(index, end)
        index = end + 1
        check(encoded.all { it.isAsciiLetter() || it in '0'..'9' || it == '+' || it == '/' || it == '=' })
        val body = encoded.trimEnd('=')
        check('=' !in body && encoded.length - body.length <= 2 && body.length % 4 != 1)
        val padded = body.padEnd(body.length + (4 - body.length % 4) % 4, '=')
        return SfBareItem.Bytes((padded.decodeBase64() ?: fail()).toByteArray())
    }

    private fun boolean(): SfBareItem {
        take()
        return when (take()) {
            '0' -> SfBareItem.Bool(false)
            '1' -> SfBareItem.Bool(true)
            else -> fail()
        }
    }

    companion object {
        private const val KEY_SYMBOLS = "_-.*"
        private const val TOKEN_SYMBOLS = "!#$%&'*+-.^_`|~"
        private val PRINTABLE = 0x20..0x7e

        /** Parses one field line; an empty line is an empty dictionary. */
        fun dictionary(text: String, rule: String): List<Pair<String, SfMember>> {
            v2Check(text.all { it.code in PRINTABLE || it == '\t' }, rule)
            val parser = StructuredFields(text, rule)
            val members = parser.parseDictionary()
            parser.skipSpaces()
            parser.check(parser.index == text.length)
            return members
        }

        fun serialize(inner: SfMember.InnerList): String =
            inner.items.joinToString(" ", "(", ")") { serialize(it) } + serialize(inner.parameters)

        fun serialize(item: SfMember.Item): String = serialize(item.value) + serialize(item.parameters)

        fun serialize(value: SfBareItem): String = when (value) {
            is SfBareItem.Integer -> value.value.toString()
            is SfBareItem.Decimal -> decimal(value.thousandths)
            is SfBareItem.Text -> "\"" + value.value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            is SfBareItem.Token -> value.value
            is SfBareItem.Bytes -> ":" + value.value.signingBytes().base64() + ":"
            is SfBareItem.Bool -> if (value.value) "?1" else "?0"
        }

        private fun serialize(parameters: List<Pair<String, SfBareItem>>): String =
            parameters.joinToString("") { (key, value) ->
                if (value == SfBareItem.Bool(true)) ";$key" else ";$key=${serialize(value)}"
            }

        private fun decimal(thousandths: Long): String {
            val sign = if (thousandths < 0) "-" else ""
            val magnitude = if (thousandths < 0) -thousandths else thousandths
            val fraction = (magnitude % 1000).toString().padStart(3, '0').trimEnd('0').ifEmpty { "0" }
            return "$sign${magnitude / 1000}.$fraction"
        }

        private fun Char.isAsciiLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

        private fun Char.isTokenChar(): Boolean = isAsciiLetter() || this in '0'..'9' || this in TOKEN_SYMBOLS
    }
}
