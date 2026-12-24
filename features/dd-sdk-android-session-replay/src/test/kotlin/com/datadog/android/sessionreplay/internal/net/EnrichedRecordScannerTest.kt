/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.processor.EnrichedRecord
import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class EnrichedRecordScannerTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @RepeatedTest(64)
    fun `M return the same records as Gson W scan()`(forge: Forge) {
        // Given
        val fakeEvent = forge.anEvent()

        // When
        val result = scan(fakeEvent.toString())

        // Then
        val expectedRecords = fakeEvent.expectedRecords()
        checkNotNull(result) { "Expected a non-null result" }
        assertThat(result.rumContext).isEqualTo(fakeEvent.expectedRumContext())
        assertThat(result.records.map { it.toJsonString() }).isEqualTo(expectedRecords.map { it.toString() })
        assertThat(result.records.map { it.timestamp })
            .isEqualTo(expectedRecords.map { it.get(TIMESTAMP_KEY).asLong })
        assertThat(result.records.map { it.type }).isEqualTo(expectedRecords.map { it.get(TYPE_KEY)?.asLong })
    }

    @RepeatedTest(256)
    fun `M not accept more than Gson W scan() { corrupted byte }`(forge: Forge) {
        // Given
        val fakeData = forge.anEvent().toString().toByteArray()
        fakeData[forge.anInt(min = 0, max = fakeData.size)] =
            forge.anElementFrom("{}[],:\"\\1".toList()).code.toByte()

        // When
        val result = try {
            EnrichedRecordScanner(fakeData, mockInternalLogger).scan()
        } catch (_: JsonParseException) {
            null
        }

        // Then
        if (result != null) {
            val expectedEvent = JsonParser.parseString(String(fakeData, Charsets.UTF_8)).asJsonObject
            assertThat(result.rumContext).isEqualTo(expectedEvent.expectedRumContext())
            assertThat(result.records.map { JsonParser.parseString(it.toJsonString()) })
                .isEqualTo(expectedEvent.expectedRecords())
        }
    }

    @Test
    fun `M return the records W scan() { whitespace between tokens }`(@LongForgery fakeTimestamp: Long) {
        // Given
        val fakeRecord = "{ \"timestamp\"\t: $fakeTimestamp , \"data\" : [ ] , \"type\" :\n10 }"

        // When
        val result = scan(anEventJson(" [\r\n$fakeRecord , $fakeRecord ] "))

        // Then
        checkNotNull(result) { "Expected a non-null result" }
        assertThat(result.records.map { it.toJsonString() }).isEqualTo(listOf(fakeRecord, fakeRecord))
        assertThat(result.records.map { it.timestamp }).isEqualTo(listOf(fakeTimestamp, fakeTimestamp))
        assertThat(result.records.map { it.type }).isEqualTo(listOf(10L, 10L))
    }

    @Test
    fun `M return the record W scan() { deeply nested }`(@LongForgery fakeTimestamp: Long) {
        // Given
        val fakeData = "{\"a\":[".repeat(NESTING_DEPTH) + "]}".repeat(NESTING_DEPTH)
        val fakeRecord = "{\"data\":$fakeData,\"timestamp\":$fakeTimestamp}"

        // When
        val result = scan(anEventJson("[$fakeRecord]"))

        // Then
        checkNotNull(result) { "Expected a non-null result" }
        assertThat(result.records.single().toJsonString()).isEqualTo(fakeRecord)
    }

    @ParameterizedTest
    @ValueSource(strings = ["null", "{}", "[1]", "true", "\"invalid\"", "\"1.5\""])
    fun `M drop only the invalid record W scan() { invalid timestamp }`(fakeInvalidTimestamp: String) {
        // Given
        val fakeRecord = "{\"timestamp\":1}"

        // When
        val result = scan(anEventJson("[{\"timestamp\":$fakeInvalidTimestamp},$fakeRecord]"))

        // Then
        checkNotNull(result) { "Expected a non-null result" }
        assertThat(result.records.single().toJsonString()).isEqualTo(fakeRecord)
    }

    @ParameterizedTest
    @ValueSource(
        strings = [
            "[1,]",
            "[,1]",
            "[1 2]",
            "[1}",
            "[1",
            "{\"a\":1]",
            "{\"a\":1,}",
            "{\"a\"}",
            "{\"a\":}",
            "{\"a\" 1}",
            "{a:1}",
            "{\"a\":{\"b\":[}]}",
            "\"unterminated",
            "\"\\x\"",
            "\"\\u12G4\"",
            "\"\\u12"
        ]
    )
    fun `M throw W scan() { malformed value in a record }`(fakeMalformedValue: String) {
        // Given
        val fakeJson = anEventJson("[{\"timestamp\":1,\"data\":$fakeMalformedValue}]")

        // When / Then
        assertThatThrownBy { scan(fakeJson) }
            .isInstanceOf(JsonParseException::class.java)
            .hasMessageStartingWith(EnrichedRecordScanner.MALFORMED_JSON_ERROR_MESSAGE)
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " ", "null", "[]", "{", "{} {}", "{}}"])
    fun `M throw W scan() { not a single object }`(fakeJson: String) {
        // When / Then
        assertThatThrownBy { scan(fakeJson) }
            .isInstanceOf(JsonParseException::class.java)
    }

    // region Internal

    private fun scan(json: String): SerializedEnrichedRecord? {
        return EnrichedRecordScanner(json.toByteArray(), mockInternalLogger).scan()
    }

    private fun anEventJson(records: String): String {
        return "{\"application_id\":\"a\",\"session_id\":\"s\",\"view_id\":\"v\",\"records\":$records}"
    }

    private fun Forge.anEvent(): JsonObject {
        val records = JsonArray()
        repeat(anInt(min = 1, max = 5)) { records.add(aRecord()) }
        val properties = listOf(
            EnrichedRecord.APPLICATION_ID_KEY to JsonPrimitive(aText()),
            EnrichedRecord.SESSION_ID_KEY to JsonPrimitive(aText()),
            EnrichedRecord.VIEW_ID_KEY to JsonPrimitive(aText()),
            EnrichedRecord.RECORDS_KEY to records
        )
        return JsonObject().apply { shuffle(properties).forEach { (key, value) -> add(key, value) } }
    }

    private fun Forge.aRecord(): JsonObject {
        val timestamp = anElementFrom(
            JsonPrimitive(aLong()),
            JsonPrimitive(aLong().toString()),
            JsonPrimitive(aFloat(min = 0f, max = 1000f))
        )
        val properties = listOfNotNull(
            aNullable { TIMESTAMP_KEY to timestamp },
            aNullable { TYPE_KEY to JsonPrimitive(aLong()) },
            "data" to aJsonElement(depth = 0),
            "other" to aJsonElement(depth = 0)
        )
        return JsonObject().apply { shuffle(properties).forEach { (key, value) -> add(key, value) } }
    }

    private fun Forge.aJsonElement(depth: Int): JsonElement {
        val maxKind = if (depth < MAX_DEPTH) 7 else 5
        return when (anInt(min = 0, max = maxKind)) {
            0 -> JsonNull.INSTANCE
            1 -> JsonPrimitive(aBool())
            2 -> JsonPrimitive(aLong())
            3 -> JsonPrimitive(aDouble())
            4 -> JsonPrimitive(aText())
            5 -> JsonArray().also { array ->
                repeat(anInt(min = 0, max = 4)) { array.add(aJsonElement(depth + 1)) }
            }
            else -> JsonObject().also { json ->
                repeat(anInt(min = 0, max = 4)) {
                    val key = anElementFrom(TIMESTAMP_KEY, TYPE_KEY, EnrichedRecord.RECORDS_KEY, aText())
                    json.add(key, aJsonElement(depth + 1))
                }
            }
        }
    }

    private fun Forge.aText(): String {
        return anElementFrom(
            anAlphabeticalString(),
            aString(),
            "\"quoted\" \\ \n\t\u0001\u2028",
            "}],{[:\"",
            "日本語 é 🚀",
            ""
        )
    }

    private fun JsonObject.expectedRumContext() = SessionReplayRumContext(
        applicationId = get(EnrichedRecord.APPLICATION_ID_KEY).asString,
        sessionId = get(EnrichedRecord.SESSION_ID_KEY).asString,
        viewId = get(EnrichedRecord.VIEW_ID_KEY).asString
    )

    private fun JsonObject.expectedRecords(): List<JsonObject> {
        return getAsJsonArray(EnrichedRecord.RECORDS_KEY)
            .filterIsInstance<JsonObject>()
            .filter { it.get(TIMESTAMP_KEY).isLong() }
    }

    private fun JsonElement?.isLong(): Boolean {
        return this is JsonPrimitive && runCatching { asLong }.isSuccess
    }

    // endregion

    private companion object {
        const val TIMESTAMP_KEY = "timestamp"
        const val TYPE_KEY = "type"
        const val MAX_DEPTH = 4
        const val NESTING_DEPTH = 10_000
    }
}
