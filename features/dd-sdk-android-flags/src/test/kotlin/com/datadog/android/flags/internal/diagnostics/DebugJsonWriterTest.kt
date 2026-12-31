/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.diagnostics

import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONArray
import org.json.JSONObject
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
@ForgeConfiguration(ForgeConfigurator::class)
internal class DebugJsonWriterTest {

    @Test
    fun `M write valid JSON W write() {supported values}`(
        @StringForgery fakeString: String,
        @IntForgery fakeInt: Int,
        forge: Forge
    ) {
        // Given
        val fakeMode = forge.aValueFrom(ExperimentationOptOutMode::class.java)
        val fakeText = "$fakeString\"\\\n\t\u0001 "
        val values = linkedMapOf<String, Any?>(
            "text" to fakeText,
            "int" to fakeInt,
            "nan" to Double.NaN,
            "null" to null,
            "enum" to fakeMode,
            "object" to JSONObject().put("key", fakeString),
            "array" to JSONArray().put(fakeInt),
            "list" to listOf(fakeString),
            "error" to IllegalStateException(fakeString),
            "other" to StringBuilder(fakeString)
        )

        // When
        val json = JSONObject(DebugJsonWriter().write(values).toString())

        // Then
        assertThat(json.getString("text")).isEqualTo(fakeText)
        assertThat(json.getInt("int")).isEqualTo(fakeInt)
        assertThat(json.getString("nan")).isEqualTo("NaN")
        assertThat(json.isNull("null")).isTrue()
        assertThat(json.getString("enum")).isEqualTo(fakeMode.name)
        assertThat(json.getJSONObject("object").getString("key")).isEqualTo(fakeString)
        assertThat(json.getJSONArray("array").getInt(0)).isEqualTo(fakeInt)
        assertThat(json.getJSONArray("list").getString(0)).isEqualTo(fakeString)
        assertThat(json.getJSONObject("error").getString("type")).isEqualTo(IllegalStateException::class.java.name)
        assertThat(json.getJSONObject("error").getString("message")).isEqualTo(fakeString)
        assertThat(json.getString("other")).isEqualTo(fakeString)
    }

    @RepeatedTest(8)
    fun `M return the UTF-8 size W utf8Size()`(forge: Forge) {
        // Given
        val fakeText = forge.aList { anElementFrom("a", "é", "中", "😀") }.joinToString(separator = "")

        // When
        val size = DebugJsonWriter.utf8Size(fakeText)

        // Then
        assertThat(size).isEqualTo(fakeText.toByteArray(Charsets.UTF_8).size)
    }

    @Test
    fun `M keep surrogate pairs and size limit W splitEscaped()`(
        @IntForgery(min = 1, max = 64) fakeCount: Int
    ) {
        // Given
        val fakeText = "\"😀".repeat(fakeCount)

        // When
        val parts = DebugJsonWriter.splitEscaped(fakeText, MAX_PART_BYTES)

        // Then
        assertThat(parts.joinToString(separator = "")).isEqualTo(fakeText)
        parts.forEach { part ->
            assertThat(part.last().isHighSurrogate()).isFalse()
            val escaped = StringBuilder().also { DebugJsonWriter.quote(part, it) }
            assertThat(DebugJsonWriter.utf8Size(escaped) - QUOTES_BYTES).isLessThanOrEqualTo(MAX_PART_BYTES)
        }
    }

    companion object {
        private const val MAX_PART_BYTES = 7
        private const val QUOTES_BYTES = 2
    }
}
