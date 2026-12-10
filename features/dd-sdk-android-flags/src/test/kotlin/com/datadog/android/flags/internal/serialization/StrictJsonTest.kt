/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.google.gson.JsonParser
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

internal class StrictJsonTest {

    @ParameterizedTest(name = "document [{0}]")
    @ValueSource(
        strings = [
            "{}",
            "[]",
            "{\"a\":[1,-0,0.5,-1.5e3,2E+10,3e-2],\"b\":{\"c\":null},\"d\":true,\"e\":false}",
            " \t\r\n{ \"a\" : 1 }\n",
            "{\"a\":\"\\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u00e9 \\uD83D\\uDE00 \\u00E9\"}",
            "{\"a\":\"\u00e9 \u2028 \u007f\"}",
            "\"text\"",
            "123",
            "null"
        ]
    )
    fun `M return the value W parse() {strict JSON}`(document: String) {
        // When
        val value = StrictJson.parse(document)

        // Then
        assertThat(value).isEqualTo(JsonParser.parseString(document))
    }

    @ParameterizedTest(name = "document [{0}]")
    @ValueSource(
        strings = [
            // Keywords in another case, which Gson's non-lenient reader accepts.
            "{\"a\":TRUE}",
            "{\"a\":False}",
            "[NULL]",
            // Control characters inside a string, which Gson accepts.
            "{\"a\":\"line\nbreak\"}",
            "{\"a\":\"tab\there\"}",
            // A `\u` escape that is not hexadecimal, for which Gson throws NumberFormatException.
            "{\"a\":\"\\u00zz\"}",
            "{\"a\":\"\\u12\"}",
            "{\"a\":\"\\q\"}",
            // Numbers outside the JSON grammar.
            "{\"a\":01}",
            "{\"a\":+1}",
            "{\"a\":.5}",
            "{\"a\":1.}",
            "{\"a\":1e}",
            "{\"a\":0x10}",
            "{\"a\":NaN}",
            "{\"a\":Infinity}",
            // Other lenient syntax.
            "{a:1}",
            "{'a':1}",
            "{\"a\":1,}",
            "{\"a\":1;\"b\":2}",
            "/* c */ {}",
            "{} {}",
            "{\"a\":\"unterminated}",
            "",
            " "
        ]
    )
    fun `M return null W parse() {not strict JSON}`(document: String) {
        // When
        val value = StrictJson.parse(document)

        // Then
        assertThat(value).isNull()
    }
}
