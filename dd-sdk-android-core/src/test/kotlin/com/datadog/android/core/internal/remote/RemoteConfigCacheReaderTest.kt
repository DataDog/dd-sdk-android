/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.remote

import android.content.Context
import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.SdkCoreRegistry
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RemoteConfigCacheReaderTest {

    @Mock
    lateinit var mockContext: Context

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @TempDir
    lateinit var fakeCacheDir: File

    @Forgery
    lateinit var fakeSite: DatadogSite

    @StringForgery
    lateinit var fakeDocument: String

    @StringForgery(regex = "[0-9a-f]{64}")
    lateinit var fakeFolderHash: String

    private lateinit var fakeFolderName: String

    private lateinit var fakeRcId: String

    private var fakeInstanceName: String? = null

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeRcId = forge.getForgery<UUID>().toString()
        fakeInstanceName = forge.aNullable { anAlphabeticalString() }
        fakeFolderName = "datadog-$fakeFolderHash"
        whenever(mockContext.cacheDir) doReturn fakeCacheDir
    }

    @Test
    fun `M return snapshot W readLastUsed() { record and document written by core }`() {
        // Given
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)
        writeLastUsed(fakeInstanceName, fakeFolderName)

        // When
        val result = RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // Then
        checkNotNull(result)
        assertThat(result.remoteConfigurationId).isEqualTo(fakeRcId)
        assertThat(result.site).isEqualTo(fakeSite.siteName)
        assertThat(result.document).isEqualTo(fakeDocument)
    }

    @Test
    fun `M write default record at a fixed path W writeLastUsed() { null instanceName }`() {
        // When
        writeLastUsed(null, fakeFolderName)

        // Then
        assertThat(File(fakeCacheDir, "datadog-rc/default.json")).hasContent(expectedRecord(fakeFolderName))
    }

    @Test
    fun `M write default record at a fixed path W writeLastUsed() { default instance alias }`() {
        // When
        writeLastUsed(SdkCoreRegistry.DEFAULT_INSTANCE_NAME, fakeFolderName)

        // Then
        assertThat(File(fakeCacheDir, "datadog-rc/default.json")).hasContent(expectedRecord(fakeFolderName))
    }

    @Test
    fun `M read default record W readLastUsed() { default instance alias }`() {
        // Given
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)
        writeLastUsed(null, fakeFolderName)

        // When
        val result = RemoteConfigCacheReader.readLastUsed(
            mockContext,
            SdkCoreRegistry.DEFAULT_INSTANCE_NAME,
            mockInternalLogger
        )

        // Then
        assertThat(result?.document).isEqualTo(fakeDocument)
    }

    @Test
    fun `M write named record at hashed path W writeLastUsed() { named instance }`(
        @StringForgery fakeName: String
    ) {
        // When
        writeLastUsed(fakeName, fakeFolderName)

        // Then
        assertThat(File(fakeCacheDir, "datadog-rc/${sha256Hex(fakeName)}.json"))
            .hasContent(expectedRecord(fakeFolderName))
    }

    @Test
    fun `M follow the record's folder W readLastUsed() { decoy document in the hashed default folder }`(
        @StringForgery fakeDecoyDocument: String
    ) {
        // Given
        val decoyFolder = "datadog-${sha256Hex("null/${DatadogSite.US1.siteName}")}"
        writeDocument(decoyFolder, fakeRcId, fakeDecoyDocument)
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)
        RemoteConfigCacheReader.writeLastUsed(
            fakeCacheDir,
            null,
            fakeRcId,
            DatadogSite.US1,
            fakeFolderName,
            mockInternalLogger
        )

        // When
        val result = RemoteConfigCacheReader.readLastUsed(mockContext, null, mockInternalLogger)

        // Then
        assertThat(result?.document).isEqualTo(fakeDocument)
    }

    @Test
    fun `M return null without logging W readLastUsed() { no record }`() {
        // Given
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)

        // When
        val result = RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return null without logging W readLastUsed() { record without document }`() {
        // Given
        writeLastUsed(fakeInstanceName, fakeFolderName)

        // When
        val result = RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return null W readLastUsed() { corrupted record }`() {
        // Given
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)
        writeDocument(fakeFolderName, " ", fakeDocument)
        writeDocument(" ", fakeRcId, fakeDocument)
        val site = fakeSite.siteName
        val folder = fakeFolderName
        val corruptedRecords = listOf(
            "not-json{{",
            "[]",
            "{}",
            "{\"id\":\"$fakeRcId\",\"folder\":\"$folder\"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\"}",
            "{\"id\":null,\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\",\"folder\":null}",
            "{\"id\":{},\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":123,\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":\"$fakeRcId\",\"site\":true,\"folder\":\"$folder\"}",
            "{\"id\":\" \",\"site\":\"$site\",\"folder\":\"$folder\"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"$site\",\"folder\":\" \"}",
            "{\"id\":\"$fakeRcId\",\"site\":\"mars1\",\"folder\":\"$folder\"}"
        )

        // When
        val results = corruptedRecords.map {
            writeRecord(fakeInstanceName, it)
            RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)
        }

        // Then
        assertThat(results).containsOnlyNulls()
    }

    @Test
    fun `M return null W readLastUsed() { after deleteLastUsed() }`() {
        // Given
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)
        writeLastUsed(fakeInstanceName, fakeFolderName)
        val beforeDelete = RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // When
        RemoteConfigCacheReader.deleteLastUsed(fakeCacheDir, fakeInstanceName, mockInternalLogger)
        val afterDelete = RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // Then
        assertThat(beforeDelete).isNotNull()
        assertThat(afterDelete).isNull()
    }

    @Test
    fun `M not write or delete anything W readLastUsed()`() {
        // Given
        writeDocument(fakeFolderName, fakeRcId, fakeDocument)
        writeLastUsed(fakeInstanceName, fakeFolderName)
        val treeBefore = snapshotTree()

        // When
        RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // Then
        assertThat(snapshotTree()).isEqualTo(treeBefore)
    }

    @Test
    fun `M return null W readLastUsed() { cacheDir throws }`() {
        // Given
        whenever(mockContext.cacheDir) doThrow SecurityException()

        // When
        val result = RemoteConfigCacheReader.readLastUsed(mockContext, fakeInstanceName, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            RemoteConfigCacheReader.ERROR_READ_LAST_USED,
            SecurityException::class.java
        )
    }

    private fun writeLastUsed(instanceName: String?, folderName: String) {
        RemoteConfigCacheReader.writeLastUsed(
            fakeCacheDir,
            instanceName,
            fakeRcId,
            fakeSite,
            folderName,
            mockInternalLogger
        )
    }

    private fun expectedRecord(folderName: String): String {
        return "{\"id\":\"$fakeRcId\",\"site\":\"${fakeSite.siteName}\",\"folder\":\"$folderName\"}"
    }

    private fun writeDocument(folderName: String, rcId: String, content: String) {
        val folder = File(fakeCacheDir, folderName)
        folder.mkdirs()
        File(folder, "$rcId.json").writeText(content)
    }

    private fun recordFile(instanceName: String?): File {
        val fileName = if (instanceName == null) "default" else sha256Hex(instanceName)
        return File(File(fakeCacheDir, "datadog-rc"), "$fileName.json")
    }

    private fun writeRecord(instanceName: String?, content: String) {
        val file = recordFile(instanceName)
        file.parentFile?.mkdirs()
        file.writeText(content)
    }

    private fun snapshotTree(): Map<String, String> {
        return fakeCacheDir.walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(fakeCacheDir).path to it.readText() }
    }

    private fun sha256Hex(input: String): String {
        return MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { "%02x".format(Locale.US, it) }
    }
}
