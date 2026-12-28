/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.webview.internal.profiling

import com.datadog.android.utils.forge.Configurator
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(Configurator::class)
internal class WebViewTraceCompressorTest {

    private lateinit var testedCompressor: WebViewTraceCompressor

    @BeforeEach
    fun `set up`() {
        testedCompressor = WebViewTraceCompressor()
    }

    @Test
    fun `M produce zlib-inflatable bytes W compress() { small json }`(
        @Forgery fakeTrace: JsonObject
    ) {
        // Given
        val rawBytes = fakeTrace.toString().toByteArray(Charsets.UTF_8)

        // When
        val compressed = testedCompressor.compress(rawBytes)

        // Then
        assertThat(compressed).isNotEmpty()
        assertThat(inflateZlib(compressed)).isEqualTo(rawBytes)
    }

    @Test
    fun `M produce valid zlib stream W compress() { empty bytes }`() {
        // Given
        val rawBytes = ByteArray(0)

        // When
        val compressed = testedCompressor.compress(rawBytes)

        // Then
        assertThat(compressed).isNotEmpty()
        assertThat(inflateZlib(compressed)).isEmpty()
    }

    @Test
    fun `M compress and inflate multi-chunk payload W compress() { large json }`(
        @StringForgery(size = 64) fakeSampleToken: String
    ) {
        // Given
        val largeJson = buildString {
            append("{\"samples\":[")
            repeat(1500) { idx ->
                if (idx > 0) append(",")
                append("{\"i\":$idx,\"token\":\"$fakeSampleToken\",\"ts\":${idx * 100}}")
            }
            append("]}")
        }
        val rawBytes = largeJson.toByteArray(Charsets.UTF_8)

        // When
        val compressed = testedCompressor.compress(rawBytes)

        // Then
        assertThat(compressed.size).isLessThan(rawBytes.size)
        assertThat(inflateZlib(compressed)).isEqualTo(rawBytes)
    }

    private fun inflateZlib(compressed: ByteArray): ByteArray {
        val inflater = Inflater()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4 * 1024)
        try {
            inflater.setInput(compressed)
            while (!inflater.finished()) {
                val count = inflater.inflate(buffer)
                if (count > 0) {
                    output.write(buffer, 0, count)
                } else {
                    break
                }
            }
        } finally {
            inflater.end()
        }
        return output.toByteArray()
    }
}
