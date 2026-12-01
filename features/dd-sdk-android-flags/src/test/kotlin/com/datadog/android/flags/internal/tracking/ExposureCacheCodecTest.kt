/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.api.InternalLogger
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.utils.verifyLog
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.verifyNoInteractions

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ExposureCacheCodecTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @StringForgery
    lateinit var fakeScope: String

    private lateinit var testedCodec: ExposureCacheCodec

    @BeforeEach
    fun `set up`() {
        testedCodec = ExposureCacheCodec(mockInternalLogger)
    }

    @Test
    fun `M read the snapshot W deserialize(encode())`(forge: Forge) {
        // Given
        val entries = forge.aList { ExposureCacheEntry(aLong(), aLong()) }

        // When
        val snapshot = testedCodec.deserialize(testedCodec.encode(ExposureCacheSnapshot(fakeScope, entries)))

        // Then
        checkNotNull(snapshot) { "Expected a snapshot" }
        assertThat(snapshot.scope).isEqualTo(fakeScope)
        assertThat(snapshot.entries).isEqualTo(entries)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M skip the entries that are not hashes W deserialize()`(
        forge: Forge,
        @StringForgery(regex = "[g-z]{32}") fakeInvalidEntry: String
    ) {
        // Given
        val entries = forge.aList { ExposureCacheEntry(aLong(), aLong()) }
        val json = JsonObject().apply {
            addProperty("scope", fakeScope)
            add(
                "entries",
                JsonArray().apply {
                    entries.forEach { add(it.encode()) }
                    add(fakeInvalidEntry)
                    add(5)
                }
            )
        }

        // When
        val snapshot = testedCodec.deserialize(json.toString())

        // Then
        assertThat(snapshot?.entries).isEqualTo(entries)
    }

    @Test
    fun `M return null and log W deserialize() {missing scope}`() {
        // Given
        val json = JsonObject().apply { add("entries", JsonArray()) }

        // When
        val snapshot = testedCodec.deserialize(json.toString())

        // Then
        assertThat(snapshot).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            ExposureCacheCodec.READ_FAILED_MESSAGE,
            throwableClass = JsonParseException::class.java
        )
    }

    @Test
    fun `M return null and log W deserialize() {an entry is an object}`() {
        // Given
        val json = JsonObject().apply {
            addProperty("scope", fakeScope)
            add("entries", JsonArray().apply { add(JsonObject()) })
        }

        // When
        val snapshot = testedCodec.deserialize(json.toString())

        // Then
        assertThat(snapshot).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            ExposureCacheCodec.READ_FAILED_MESSAGE,
            throwableClass = UnsupportedOperationException::class.java
        )
    }
}
