/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.remote.model

import com.datadog.android.DatadogSite
import com.datadog.android.utils.forge.Configurator
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import java.util.UUID

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(Configurator::class)
internal class RemoteConfigLastUsedRecordTest {

    @Forgery
    lateinit var fakeRcId: UUID

    @Forgery
    lateinit var fakeSite: DatadogSite

    @StringForgery(regex = "[0-9a-f]{64}")
    lateinit var fakeFolderHash: String

    private lateinit var fakeFolderName: String

    @BeforeEach
    fun `set up`() {
        fakeFolderName = "datadog-$fakeFolderHash"
    }

    @RepeatedTest(8)
    fun `M serialize deserialized record W toJson()+fromJson()`() {
        // Given
        val fakeRecord = RemoteConfigLastUsedRecord(fakeRcId.toString(), fakeSite.siteName, fakeFolderName)

        // When
        val result = RemoteConfigLastUsedRecord.fromJson(fakeRecord.toJson().toString())

        // Then
        assertThat(result).isEqualTo(fakeRecord)
    }

    @Test
    fun `M use id, site and folder keys W toJson()`() {
        // When
        val result = RemoteConfigLastUsedRecord(fakeRcId.toString(), fakeSite.siteName, fakeFolderName)
            .toJson().toString()

        // Then
        assertThat(result).isEqualTo(
            "{\"id\":\"$fakeRcId\",\"site\":\"${fakeSite.siteName}\",\"folder\":\"$fakeFolderName\"}"
        )
    }

    @Test
    fun `M throw JsonParseException W fromJson() { corrupted record }`() {
        // Given
        val site = fakeSite.siteName
        val folder = fakeFolderName
        val corruptedRecords = listOf(
            "not-json{{",
            "[]",
            "{}",
            "{\"id\":\"$fakeRcId\",\"folder\":\"$folder\"}",
            "{\"id\":null,\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":{},\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":\" \",\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":123,\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":\"$fakeRcId\",\"site\":true,\"folder\":\"$folder\"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\",\"folder\":null}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\",\"folder\":\"\"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\",\"folder\":[\"$folder\"]}"
        )

        // When
        val failures = corruptedRecords.map {
            runCatching { RemoteConfigLastUsedRecord.fromJson(it) }.exceptionOrNull()
        }

        // Then
        assertThat(failures).allSatisfy {
            assertThat(it).isInstanceOf(JsonParseException::class.java)
            assertThat(it).hasMessageContaining("Unable to parse json into type RemoteConfigLastUsedRecord")
        }
    }

    @Test
    fun `M throw JsonParseException W fromJson() { site missing }`() {
        // When
        val exception = assertThrows<JsonParseException> {
            RemoteConfigLastUsedRecord.fromJson("{\"id\":\"$fakeRcId\",\"folder\":\"$fakeFolderName\"}")
        }

        // Then
        assertThat(exception.cause).hasMessageContaining("missing site")
    }

    @Test
    fun `M throw JsonParseException W fromJsonObject() { id explicit null }`() {
        // Given
        val json = JsonObject().apply {
            add("id", JsonNull.INSTANCE)
            addProperty("site", fakeSite.siteName)
            addProperty("folder", fakeFolderName)
        }

        // When
        val exception = assertThrows<JsonParseException> {
            RemoteConfigLastUsedRecord.fromJsonObject(json)
        }

        // Then
        assertThat(exception).hasMessageContaining("missing id")
    }
}
