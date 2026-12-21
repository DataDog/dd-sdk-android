/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.remote

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.configuration.Configuration.RemoteConfigurationMode
import com.datadog.android.core.internal.DatadogCore
import com.datadog.android.core.internal.persistence.file.FileReaderWriter
import com.datadog.android.core.internal.remote.model.RemoteConfigSyncMetadata
import com.datadog.android.core.internal.remote.model.RemoteConfiguration
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import com.google.gson.JsonParseException
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.api.io.TempDir
import org.mockito.Mock
import org.mockito.Mockito.clearInvocations
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.File
import java.util.concurrent.ExecutorService

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class RemoteConfigServiceTest {

    @Mock
    lateinit var mockFetcher: RemoteConfigFetcher

    @Mock
    lateinit var mockExecutor: ExecutorService

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockFileReaderWriter: FileReaderWriter

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @TempDir
    lateinit var fakeStorageDir: File

    @LongForgery(min = 1_000_000L)
    var fakeNow: Long = 0L

    private lateinit var testedService: RemoteConfigServiceImpl

    private val fakeRemoteConfigurationId = "test-rc-id"
    private val fakeEndpoint: HttpUrl = "https://sdk-configuration.browser-intake-datadoghq.com".toHttpUrl()

    @BeforeEach
    fun `set up`() {
        // Run executor tasks synchronously
        whenever(mockExecutor.execute(any())).thenAnswer { invocation ->
            val runnable = invocation.getArgument<Runnable>(0)
            runnable.run()
        }

        // No cache on disk by default
        whenever(mockFileReaderWriter.readData(any(), any())).doReturn(ByteArray(0))
        whenever(mockFileReaderWriter.writeData(any(), any(), any(), any())).doReturn(true)

        whenever(mockTimeProvider.getDeviceTimestampMillis()).doReturn(fakeNow)
    }

    private fun buildService(
        mode: RemoteConfigurationMode = RemoteConfigurationMode.FetchAndApply
    ): RemoteConfigServiceImpl {
        return RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = mode,
            fileReaderWriter = mockFileReaderWriter
        )
    }

    // region getCurrentConfig() — cold-start

    @Test
    fun `M return null W getCurrentConfig() { no cache on disk }`() {
        // Given
        testedService = buildService()

        // When
        val result = testedService.getCurrentConfig()

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return cached config W getCurrentConfig() { valid cache on disk }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — write a real file so existsSafe() passes
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        val cacheFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        cacheFile.writeText(fakeJson)
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
            // use real FileReaderWriter to read the real file
        )

        // When
        val result = testedService.getCurrentConfig()

        // Then — compare JSON output: the generated model uses Number fields that deserialize
        // as LazilyParsedNumber (no equals() override), so object equality is unreliable.
        // Comparing serialized JSON verifies the full roundtrip without false negatives.
        assertThat(result?.toJson()?.toString()).isEqualTo(fakeJson)
    }

    @Test
    fun `M return null and delete corrupt file W getCurrentConfig() { invalid JSON on disk }`() {
        // Given — write a real file with invalid JSON
        val cacheFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        cacheFile.writeText("not-valid-json{{{")
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        val result = testedService.getCurrentConfig()

        // Then
        assertThat(result).isNull()
        assertThat(cacheFile).doesNotExist()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            message = RemoteConfigServiceImpl.ERROR_PARSE,
            throwableClass = JsonParseException::class.java
        )
    }

    // endregion

    // region syncWithRemote() — success

    @Test
    fun `M write to disk without updating cachedConfig W syncWithRemote() { successful fetch }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given
        testedService = buildService()
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = fakeJson, versionId = null, lastModified = null)
        )

        // When
        testedService.syncWithRemote()

        // Then — the fetch is persisted to disk for the next process to pick up, but a
        // mid-session fetch must not retroactively change what this process applies: nothing
        // was cached at construction, so getCurrentConfig() stays null for this session.
        assertThat(testedService.getCurrentConfig()).isNull()
        verify(mockFileReaderWriter).writeData(
            file = any(),
            data = eq(fakeJson.toByteArray(Charsets.UTF_8)),
            append = eq(false),
            telemetryContext = any()
        )
    }

    @Test
    fun `M build correct URL W syncWithRemote()`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given
        testedService = buildService()
        val expectedUrl = fakeEndpoint.newBuilder()
            .addPathSegment("v1")
            .addPathSegment("$fakeRemoteConfigurationId.json")
            .build()
        whenever(mockFetcher.fetch(expectedUrl)).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )

        // When
        testedService.syncWithRemote()

        // Then
        verify(mockFetcher).fetch(expectedUrl)
    }

    @Test
    fun `M create storageDir and write config to disk W syncWithRemote() { storageDir does not exist yet }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — use a non-existent subdirectory as storageDir
        val nonExistentStorageDir = File(fakeStorageDir, "not-yet-created")
        assertThat(nonExistentStorageDir).doesNotExist()
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = fakeJson, versionId = null, lastModified = null)
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = nonExistentStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
            // use real FileReaderWriter so the actual disk write path is exercised
        )

        // When
        testedService.syncWithRemote()

        // Then — written to disk for the next process; this process's applied config (nothing
        // was cached at construction) is unaffected by the mid-session fetch.
        val cacheFile = File(nonExistentStorageDir, "$fakeRemoteConfigurationId.json")
        assertThat(cacheFile).exists()
        assertThat(cacheFile.readText()).isEqualTo(fakeJson)
        assertThat(testedService.getCurrentConfig()).isNull()
    }

    @Test
    fun `M evict http cache before fetching W syncWithRemote() { cachedConfig is null }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — nothing was on disk at construction (missing or corrupt config file), so a
        // fresh cache hit from OkHttp must not be silently discarded until the cache goes stale.
        testedService = buildService()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )

        // When
        testedService.syncWithRemote()

        // Then — the cache is evicted before the fetch, forcing a genuine network round-trip
        // instead of risking a discarded cache hit.
        inOrder(mockFetcher) {
            verify(mockFetcher).evictCache()
            verify(mockFetcher).fetch(any())
        }
    }

    @Test
    fun `M not evict http cache W syncWithRemote() { cachedConfig already set }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — a valid config already exists on disk at construction
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        testedService.syncWithRemote()

        // Then — a healthy session must not force away OkHttp's cheap 304 revalidation
        verify(mockFetcher, never()).evictCache()
    }

    @Test
    fun `M not evict http cache W syncWithRemote() { second sync after a successful first fetch }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — nothing on disk at construction, but the first sync successfully repairs it
        testedService = buildService()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )
        testedService.syncWithRemote()
        clearInvocations(mockFetcher)

        // When — a later sync in the same process (e.g. a foreground-triggered resync)
        testedService.syncWithRemote()

        // Then — the file was already repaired by the first sync; this process must not keep
        // forcing away OkHttp's cheap cache hit / 304 revalidation on every subsequent sync just
        // because cachedConfig — frozen at construction — is still null.
        verify(mockFetcher, never()).evictCache()
    }

    @Test
    fun `M evict http cache W syncWithRemote() { config write fails despite valid cachedConfig }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — a valid config already on disk at construction (configFileNeedsRecovery
        // starts false), but the write for a newly fetched version fails
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.createNewFile()
        whenever(mockFileReaderWriter.readData(any(), any())).doReturn(
            RemoteConfiguration().toJson().toString().toByteArray(Charsets.UTF_8)
        )
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply,
            fileReaderWriter = mockFileReaderWriter
        )
        whenever(mockFileReaderWriter.writeData(any(), any(), any(), any())).doReturn(false)

        // When
        testedService.syncWithRemote()

        // Then — the network round-trip succeeded and OkHttp cached the response, but the write
        // failed, so the cache must be evicted immediately rather than left to be silently
        // reused as a stale cache hit on the next sync.
        verify(mockFetcher).evictCache()
        assertThat(testedService.getCurrentConfig()).isNotNull()
    }

    @Test
    fun `M evict http cache again W syncWithRemote() { previous write failed }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — a valid config on disk at construction, but the first sync's write fails
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.createNewFile()
        whenever(mockFileReaderWriter.readData(any(), any())).doReturn(
            RemoteConfiguration().toJson().toString().toByteArray(Charsets.UTF_8)
        )
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply,
            fileReaderWriter = mockFileReaderWriter
        )
        whenever(mockFileReaderWriter.writeData(any(), any(), any(), any()))
            .doReturn(false, true)
        testedService.syncWithRemote()
        clearInvocations(mockFetcher)

        // When — a later sync, after the previous write failed, whose own write succeeds (so
        // the failure branch itself won't be the one evicting this time)
        testedService.syncWithRemote()

        // Then — the failed write from the previous sync is remembered, so this sync's pre-check
        // proactively evicts before fetching, retrying the eviction in case the first attempt's
        // evictCache() call itself silently failed.
        verify(mockFetcher).evictCache()
    }

    // endregion

    // region syncWithRemote() — fetch failure

    @Test
    fun `M not update cache W syncWithRemote() { fetch returns null }`() {
        // Given
        testedService = buildService()
        whenever(mockFetcher.fetch(any())).doReturn(null)

        // When
        testedService.syncWithRemote()

        // Then
        assertThat(testedService.getCurrentConfig()).isNull()
        verify(mockFileReaderWriter, never()).writeData(any(), any(), any(), any())
    }

    // endregion

    // region syncWithRemote() — parse failure

    @Test
    fun `M not update cache or disk W syncWithRemote() { response with unknown enum value }`() {
        // Given — valid JSON but with an unknown vitalsUpdateFrequency enum value
        testedService = buildService()
        val fakeJson = """
            {
              "platform": "android",
              "rum": {
                "applicationId": "38030dde-f9f9-4e52-9443-b9804a030080",
                "vitalsUpdateFrequency": "supersonic"
              }
            }
        """.trimIndent()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = fakeJson, versionId = null, lastModified = null)
        )

        // When
        testedService.syncWithRemote()

        // Then
        assertThat(testedService.getCurrentConfig()).isNull()
        verify(mockFileReaderWriter, never()).writeData(any(), any(), any(), any())
        // Once because cachedConfig was null at construction, once because the response failed
        // to parse — both independently trigger an eviction.
        verify(mockFetcher, times(2)).evictCache()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            message = RemoteConfigServiceImpl.ERROR_PARSE,
            throwableClass = NoSuchElementException::class.java
        )
    }

    @Test
    fun `M return null W getCurrentConfig() { cached file has unknown enum value }`() {
        // Given — write a real file with an unknown enum value
        val cacheFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        cacheFile.writeText(
            """
            {
              "platform": "android",
              "rum": {
                "applicationId": "38030dde-f9f9-4e52-9443-b9804a030080",
                "vitalsUpdateFrequency": "supersonic"
              }
            }
            """.trimIndent()
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        val result = testedService.getCurrentConfig()

        // Then
        assertThat(result).isNull()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            message = RemoteConfigServiceImpl.ERROR_PARSE,
            throwableClass = NoSuchElementException::class.java
        )
    }

    @Test
    fun `M not update cache or disk W syncWithRemote() { invalid JSON response }`() {
        // Given
        testedService = buildService()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = "not-valid-json{{{", versionId = null, lastModified = null)
        )

        // When
        testedService.syncWithRemote()

        // Then
        assertThat(testedService.getCurrentConfig()).isNull()
        verify(mockFileReaderWriter, never()).writeData(any(), any(), any(), any())
        // Once because cachedConfig was null at construction, once because the response failed
        // to parse — both independently trigger an eviction.
        verify(mockFetcher, times(2)).evictCache()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            message = RemoteConfigServiceImpl.ERROR_PARSE,
            throwableClass = JsonParseException::class.java
        )
    }

    // endregion

    // region syncWithRemote() — disk write failure

    @Test
    fun `M not update cachedConfig W syncWithRemote() { disk write fails }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given
        testedService = buildService()
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = fakeJson, versionId = null, lastModified = null)
        )
        whenever(mockFileReaderWriter.writeData(any(), any(), any(), any())).doReturn(false)

        // When
        testedService.syncWithRemote()

        // Then
        assertThat(testedService.getCurrentConfig()).isNull()
    }

    // endregion

    // region stop()

    @Test
    fun `M release fetcher resources W stop()`() {
        // Given
        testedService = buildService()

        // When
        testedService.stop()

        // Then
        verify(mockFetcher).release()
    }

    // endregion

    // region getSyncMetadata() — cold start

    @Test
    fun `M return null W getSyncMetadata() { no metadata on disk }`() {
        // Given
        testedService = buildService()

        // When / Then
        assertThat(testedService.getSyncMetadata()).isNull()
    }

    // endregion

    // region getSyncMetadata() — warm start with metadata on disk

    @Test
    fun `M stamp firstApplied and return it W getSyncMetadata() { metadata on disk, firstApplied null }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given — config and metadata on disk, but firstApplied is null
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        val metadataNoFirstApplied = fakeMetadata.copy(firstApplied = null)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(metadataNoFirstApplied.toJson().toString())
        whenever(mockTimeProvider.getDeviceTimestampMillis()).doReturn(fakeNow)

        // executor runs tasks inline (set up in @BeforeEach)
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        val result = testedService.getSyncMetadata()

        // Then — firstApplied is stamped with fakeNow and persisted
        assertThat(result).isNotNull()
        assertThat(result!!.firstApplied).isEqualTo(fakeNow)
        assertThat(metadataFile.readText()).contains("\"firstApplied\":$fakeNow")
    }

    @Test
    fun `M return metadata without re-stamping W getSyncMetadata() { firstApplied already set }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata,
        @LongForgery(min = 1L) fakeFirstApplied: Long
    ) {
        // Given — metadata on disk with firstApplied already set
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        val metadataWithFirstApplied = fakeMetadata.copy(firstApplied = fakeFirstApplied)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(metadataWithFirstApplied.toJson().toString())

        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        val result = testedService.getSyncMetadata()

        // Then — firstApplied is NOT overwritten
        assertThat(result!!.firstApplied).isEqualTo(fakeFirstApplied)
        // timeProvider was never called (no stamp needed)
        verify(mockTimeProvider, never()).getDeviceTimestampMillis()
    }

    @Test
    fun `M return null and delete file W getSyncMetadata() { corrupt metadata file }`() {
        // Given
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText("not-valid-json{{{")

        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        val result = testedService.getSyncMetadata()

        // Then
        assertThat(result).isNull()
        assertThat(metadataFile).doesNotExist()
        mockInternalLogger.verifyLog(
            level = InternalLogger.Level.ERROR,
            targets = listOf(InternalLogger.Target.MAINTAINER, InternalLogger.Target.TELEMETRY),
            message = RemoteConfigServiceImpl.ERROR_PARSE_METADATA,
            throwableClass = JsonParseException::class.java
        )
    }

    // endregion

    // region getSyncMetadata() — orphaned metadata (no usable config)

    @Test
    fun `M return null and delete metadata W getSyncMetadata() { valid metadata but corrupt config }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given — valid metadata on disk, but the paired config file is corrupt
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText("not-valid-json{{{")
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(fakeMetadata.toJson().toString())

        // When
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // Then — exposing the old metadata here would make configuration telemetry report a
        // version that RUM never actually applied (getCurrentConfig() is null, so RUM applies
        // no remote configuration at all)
        assertThat(testedService.getCurrentConfig()).isNull()
        assertThat(testedService.getSyncMetadata()).isNull()
        assertThat(configFile).doesNotExist()
        assertThat(metadataFile).doesNotExist()
    }

    @Test
    fun `M return null and delete metadata W getSyncMetadata() { valid metadata but config file missing }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given — a stray metadata file on disk, but no config file exists at all (e.g. it was
        // never written, or was removed by some means other than this class's own cleanup)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(fakeMetadata.toJson().toString())

        // When
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // Then — readConfigFromDisk()'s "file missing" path never calls deleteRemoteConfigFiles()
        // itself, so this exercises the constructor-level guard being the only line of defense
        assertThat(testedService.getCurrentConfig()).isNull()
        assertThat(testedService.getSyncMetadata()).isNull()
        assertThat(metadataFile).doesNotExist()
    }

    // endregion

    // region syncWithRemote() — metadata written on fetch

    @Test
    fun `M write metadata to disk without updating syncMetadata W syncWithRemote() { successful fetch }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @StringForgery fakeVersionId: String
    ) {
        // Given
        testedService = buildService()
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        val fakeFetchResult = RemoteConfigFetcher.FetchResult(
            body = fakeJson,
            versionId = fakeVersionId,
            lastModified = 1_700_000_000_000L
        )
        whenever(mockFetcher.fetch(any())).doReturn(fakeFetchResult)
        whenever(mockTimeProvider.getDeviceTimestampMillis()).doReturn(fakeNow)

        // When
        testedService.syncWithRemote()

        // Then — metadata written to disk with firstApplied = null and correct fields, but this
        // process's applied metadata (nothing was cached at construction) is unaffected by the
        // mid-session fetch. writeData is called twice: once for config, once for metadata.
        argumentCaptor<ByteArray> {
            verify(mockFileReaderWriter, times(2)).writeData(
                file = any(),
                data = capture(),
                append = any(),
                telemetryContext = any()
            )
            val meta = RemoteConfigSyncMetadata.fromJson(String(secondValue, Charsets.UTF_8))
            assertThat(meta.configId).isEqualTo(fakeRemoteConfigurationId)
            assertThat(meta.versionId).isEqualTo(fakeVersionId)
            assertThat(meta.lastModified).isEqualTo(1_700_000_000_000L)
            assertThat(meta.lastSynced).isEqualTo(fakeNow)
            assertThat(meta.firstApplied).isNull()
            assertThat(meta.syncId).isNotEmpty()
        }
        assertThat(testedService.getSyncMetadata()).isNull()
    }

    @Test
    fun `M carry over firstApplied to disk W syncWithRemote() { re-fetch returns same versionId }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @Forgery fakeMetadata: RemoteConfigSyncMetadata,
        @LongForgery(min = 1L) fakeFirstApplied: Long,
        @StringForgery fakeVersionId: String
    ) {
        // Given — a previously stamped metadata on disk for versionId X, and the CDN re-serves X
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        val stamped = fakeMetadata.copy(versionId = fakeVersionId, firstApplied = fakeFirstApplied)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(stamped.toJson().toString())
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = fakeVersionId,
                lastModified = null
            )
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        testedService.syncWithRemote()

        // Then — firstApplied survives the re-fetch of the same version, persisted to disk. This
        // process's applied metadata (frozen at construction) is unaffected by the mid-session fetch.
        val persisted = RemoteConfigSyncMetadata.fromJson(metadataFile.readText())
        assertThat(persisted.versionId).isEqualTo(fakeVersionId)
        assertThat(persisted.firstApplied).isEqualTo(fakeFirstApplied)
        assertThat(testedService.getSyncMetadata()).isEqualTo(stamped)
    }

    @Test
    fun `M reset firstApplied to disk W syncWithRemote() { fetch returns different versionId }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @Forgery fakeMetadata: RemoteConfigSyncMetadata,
        @LongForgery(min = 1L) fakeFirstApplied: Long,
        @StringForgery fakeOldVersionId: String,
        @StringForgery fakeNewVersionId: String
    ) {
        // Given — a stamped metadata for the old version, and the CDN publishes a new version
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        val stamped = fakeMetadata.copy(versionId = fakeOldVersionId, firstApplied = fakeFirstApplied)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(stamped.toJson().toString())
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = fakeNewVersionId,
                lastModified = null
            )
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        testedService.syncWithRemote()

        // Then — a new version has not been applied yet, so firstApplied resets on disk. This
        // process's applied metadata (frozen at construction, still the old version) is untouched.
        val persisted = RemoteConfigSyncMetadata.fromJson(metadataFile.readText())
        assertThat(persisted.versionId).isEqualTo(fakeNewVersionId)
        assertThat(persisted.firstApplied).isNull()
        assertThat(testedService.getSyncMetadata()).isEqualTo(stamped)
    }

    @Test
    fun `M reset firstApplied to disk W syncWithRemote() { both old and new versionId are null }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @Forgery fakeMetadata: RemoteConfigSyncMetadata,
        @LongForgery(min = 1L) fakeFirstApplied: Long
    ) {
        // Given — a stamped metadata with no versionId (CDN omitted x-amz-version-id previously),
        // and a genuine re-fetch that also comes back with no versionId
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(RemoteConfiguration().toJson().toString())
        val stamped = fakeMetadata.copy(versionId = null, firstApplied = fakeFirstApplied)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(stamped.toJson().toString())
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeRemoteConfiguration.toJson().toString(),
                versionId = null,
                lastModified = null
            )
        )
        testedService = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // When
        testedService.syncWithRemote()

        // Then — without a real versionId there is no way to know this is the same content, so
        // firstApplied must not be carried over on disk
        val persisted = RemoteConfigSyncMetadata.fromJson(metadataFile.readText())
        assertThat(persisted.versionId).isNull()
        assertThat(persisted.firstApplied).isNull()
        assertThat(testedService.getSyncMetadata()).isEqualTo(stamped)
    }

    @Test
    fun `M not write metadata W syncWithRemote() { config write fails }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given — config write returns false (disk full etc.)
        testedService = buildService()
        val fakeFetchResult = RemoteConfigFetcher.FetchResult(
            body = fakeRemoteConfiguration.toJson().toString(),
            versionId = null,
            lastModified = null
        )
        whenever(mockFetcher.fetch(any())).doReturn(fakeFetchResult)
        whenever(mockFileReaderWriter.writeData(any(), any(), any(), any())).doReturn(false)

        // When
        testedService.syncWithRemote()

        // Then — metadata stays null
        assertThat(testedService.getSyncMetadata()).isNull()
    }

    @Test
    fun `M not write metadata W syncWithRemote() { fetch returns null }`() {
        // Given
        testedService = buildService()
        whenever(mockFetcher.fetch(any())).doReturn(null)

        // When
        testedService.syncWithRemote()

        // Then
        assertThat(testedService.getSyncMetadata()).isNull()
        verify(mockFileReaderWriter, never()).writeData(any(), any(), any(), any())
    }

    // endregion

    // region applied-at-next-launch invariant

    @Test
    fun `M expose config and metadata as applied W constructed after a previous session's fetch`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @StringForgery fakeVersionId: String
    ) {
        // Given — a first session fetches and persists a new version
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = fakeJson,
                versionId = fakeVersionId,
                lastModified = 1_700_000_000_000L
            )
        )
        val firstSession = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )
        firstSession.syncWithRemote()

        // The fetch does not retroactively apply within the session that downloaded it
        assertThat(firstSession.getCurrentConfig()).isNull()
        assertThat(firstSession.getSyncMetadata()).isNull()

        // When — a second session is constructed later, simulating the next application launch
        val secondSession = RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = RemoteConfigurationMode.FetchAndApply
        )

        // Then — the second session applies what the first session fetched
        assertThat(secondSession.getCurrentConfig()?.toJson()?.toString()).isEqualTo(fakeJson)
        assertThat(secondSession.getSyncMetadata()?.versionId).isEqualTo(fakeVersionId)
        assertThat(secondSession.getSyncMetadata()?.firstApplied).isNotNull()
    }

    // endregion

    // region stop() + new service — default mode

    @Test
    fun `M apply fetched config W new service after stop() { default mode }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @StringForgery fakeVersionId: String,
        @Mock mockSecondFetcher: RemoteConfigFetcher
    ) {
        // Given
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = fakeJson, versionId = fakeVersionId, lastModified = null)
        )
        val firstSession = buildServiceWithRealFiles(mode = RemoteConfigurationMode.FetchAndApply)
        firstSession.syncWithRemote()
        firstSession.stop()

        // When
        val secondSession = buildServiceWithRealFiles(
            mode = RemoteConfigurationMode.FetchAndApply,
            fetcher = mockSecondFetcher
        )

        // Then
        verify(mockFetcher).release()
        assertThat(secondSession.getCurrentConfig()?.toJson()?.toString()).isEqualTo(fakeJson)
        assertThat(secondSession.getSyncMetadata()?.versionId).isEqualTo(fakeVersionId)
    }

    // endregion

    // region store-only mode

    @Test
    fun `M keep file and not apply W getCurrentConfig() { store-only, valid RC file on disk }`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @BoolForgery fakeWrapperApplied: Boolean
    ) {
        // Given
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(fakeJson)
        testedService =
            buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // When
        val result = testedService.getCurrentConfig()

        // Then
        assertThat(result).isNull()
        assertThat(configFile).hasContent(fakeJson)
    }

    @Test
    fun `M keep file and not log parse error W getCurrentConfig() { store-only, non-RC file on disk }`(
        @BoolForgery fakeWrapperApplied: Boolean,
        forge: Forge
    ) {
        // Given
        val fakeDocument = forge.anElementFrom(FAKE_WRAPPER_DOCUMENT, "not-valid-json{{{")
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(fakeDocument)
        testedService =
            buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // When
        val result = testedService.getCurrentConfig()

        // Then
        assertThat(result).isNull()
        assertThat(configFile).hasContent(fakeDocument)
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M load metadata and stamp firstApplied W getSyncMetadata() { store-only, wrapper applied }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(FAKE_WRAPPER_DOCUMENT)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        metadataFile.writeText(fakeMetadata.copy(firstApplied = null).toJson().toString())
        testedService = buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = true))

        // When
        val result = testedService.getSyncMetadata()

        // Then
        assertThat(result).isEqualTo(fakeMetadata.copy(firstApplied = fakeNow))
        assertThat(metadataFile.readText()).contains("\"firstApplied\":$fakeNow")
        assertThat(configFile).hasContent(FAKE_WRAPPER_DOCUMENT)
    }

    @Test
    fun `M not re-stamp W getSyncMetadata() { store-only, wrapper applied, firstApplied already set }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata,
        @LongForgery(min = 1L) fakeFirstApplied: Long
    ) {
        // Given
        File(fakeStorageDir, "$fakeRemoteConfigurationId.json").writeText(FAKE_WRAPPER_DOCUMENT)
        val metadata = fakeMetadata.copy(firstApplied = fakeFirstApplied)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        val metadataJson = metadata.toJson().toString()
        metadataFile.writeText(metadataJson)
        testedService = buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = true))

        // When
        val result = testedService.getSyncMetadata()

        // Then
        assertThat(result).isEqualTo(metadata)
        assertThat(metadataFile).hasContent(metadataJson)
    }

    @Test
    fun `M return null and keep files W getSyncMetadata() { store-only, wrapper not applied }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(FAKE_WRAPPER_DOCUMENT)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        val metadataJson = fakeMetadata.copy(firstApplied = null).toJson().toString()
        metadataFile.writeText(metadataJson)
        testedService = buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = false))

        // When
        val result = testedService.getSyncMetadata()

        // Then
        assertThat(result).isNull()
        assertThat(configFile).hasContent(FAKE_WRAPPER_DOCUMENT)
        assertThat(metadataFile).hasContent(metadataJson)
        verifyNoInteractions(mockExecutor)
    }

    @Test
    fun `M return null and not delete W getSyncMetadata() { store-only, wrapper applied, config file missing }`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        val metadataJson = fakeMetadata.toJson().toString()
        metadataFile.writeText(metadataJson)
        testedService = buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = true))

        // When
        val result = testedService.getSyncMetadata()

        // Then
        assertThat(result).isNull()
        assertThat(metadataFile).hasContent(metadataJson)
    }

    @Test
    fun `M write body without parsing W syncWithRemote() { store-only, non-RC body }`(
        @BoolForgery fakeWrapperApplied: Boolean,
        @StringForgery fakeVersionId: String
    ) {
        // Given
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(FAKE_WRAPPER_DOCUMENT)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        val fakeBody = "{\"platform\":\"react-native\",\"rum\":{\"trackErrors\":false}}"
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = fakeBody, versionId = fakeVersionId, lastModified = null)
        )
        testedService = buildService(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // When
        testedService.syncWithRemote()

        // Then
        verify(mockFileReaderWriter).writeData(
            file = eq(configFile),
            data = eq(fakeBody.toByteArray(Charsets.UTF_8)),
            append = eq(false),
            telemetryContext = any()
        )
        verify(mockFileReaderWriter).writeData(
            file = eq(metadataFile),
            data = any(),
            append = eq(false),
            telemetryContext = any()
        )
        verify(mockFetcher, never()).evictCache()
        verifyNoInteractions(mockInternalLogger)
        assertThat(testedService.getCurrentConfig()).isNull()
    }

    @Test
    fun `M not evict or rewrite W syncWithRemote() { store-only, second sync gets not-modified }`(
        @BoolForgery fakeWrapperApplied: Boolean
    ) {
        // Given
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = FAKE_WRAPPER_DOCUMENT, versionId = null, lastModified = null),
            null
        )
        testedService = buildService(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // When
        testedService.syncWithRemote()
        testedService.syncWithRemote()

        // Then
        verify(mockFetcher, times(2)).fetch(any())
        verify(mockFetcher).evictCache()
        verify(mockFileReaderWriter, times(2)).writeData(any(), any(), any(), any())
    }

    @Test
    fun `M evict http cache before fetching W syncWithRemote() { store-only, zero-byte file on disk }`(
        @BoolForgery fakeWrapperApplied: Boolean
    ) {
        // Given
        File(fakeStorageDir, "$fakeRemoteConfigurationId.json").createNewFile()
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = FAKE_WRAPPER_DOCUMENT, versionId = null, lastModified = null)
        )
        testedService = buildService(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // When
        testedService.syncWithRemote()

        // Then
        inOrder(mockFetcher) {
            verify(mockFetcher).evictCache()
            verify(mockFetcher).fetch(any())
        }
    }

    @Test
    fun `M evict http cache W syncWithRemote() { store-only, write fails }`(
        @BoolForgery fakeWrapperApplied: Boolean
    ) {
        // Given
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(FAKE_WRAPPER_DOCUMENT)
        val metadataFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json")
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(body = FAKE_WRAPPER_DOCUMENT, versionId = null, lastModified = null)
        )
        whenever(mockFileReaderWriter.writeData(any(), any(), any(), any())).doReturn(false)
        testedService = buildService(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // When
        testedService.syncWithRemote()

        // Then
        inOrder(mockFetcher, mockFileReaderWriter) {
            verify(mockFetcher).fetch(any())
            verify(mockFileReaderWriter).writeData(eq(configFile), any(), eq(false), any())
            verify(mockFetcher).evictCache()
        }
        verify(mockFileReaderWriter, never()).writeData(eq(metadataFile), any(), any(), any())
    }

    @Test
    fun `M not expose fetched config W constructed after a previous store-only session's fetch`(
        @StringForgery fakeVersionId: String
    ) {
        // Given
        whenever(mockFetcher.fetch(any())).doReturn(
            RemoteConfigFetcher.FetchResult(
                body = FAKE_WRAPPER_DOCUMENT,
                versionId = fakeVersionId,
                lastModified = null
            )
        )
        buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = false)).syncWithRemote()

        // When
        val secondSession = buildServiceWithRealFiles(mode = RemoteConfigurationMode.StoreOnly(applied = true))

        // Then
        assertThat(secondSession.getCurrentConfig()).isNull()
        assertThat(secondSession.getSyncMetadata()?.versionId).isEqualTo(fakeVersionId)
        assertThat(secondSession.getSyncMetadata()?.firstApplied).isEqualTo(fakeNow)
        assertThat(File(fakeStorageDir, "$fakeRemoteConfigurationId.json")).hasContent(FAKE_WRAPPER_DOCUMENT)
    }

    // endregion

    // region default factory

    @Test
    fun `M forward store-only flag W DEFAULT_REMOTE_CONFIG_SERVICE_FACTORY create()`(
        @Forgery fakeRemoteConfiguration: RemoteConfiguration,
        @BoolForgery fakeWrapperApplied: Boolean
    ) {
        // Given
        val fakeJson = fakeRemoteConfiguration.toJson().toString()
        val configFile = File(fakeStorageDir, "$fakeRemoteConfigurationId.json")
        configFile.writeText(fakeJson)

        // When
        val defaultService = createWithDefaultFactory(mode = RemoteConfigurationMode.FetchAndApply)
        val storeOnlyService =
            createWithDefaultFactory(mode = RemoteConfigurationMode.StoreOnly(applied = fakeWrapperApplied))

        // Then
        assertThat(defaultService.getCurrentConfig()?.toJson()?.toString()).isEqualTo(fakeJson)
        assertThat(storeOnlyService.getCurrentConfig()).isNull()
        assertThat(configFile).hasContent(fakeJson)
    }

    @Test
    fun `M forward applied flag W DEFAULT_REMOTE_CONFIG_SERVICE_FACTORY create()`(
        @Forgery fakeMetadata: RemoteConfigSyncMetadata
    ) {
        // Given
        File(fakeStorageDir, "$fakeRemoteConfigurationId.json").writeText(FAKE_WRAPPER_DOCUMENT)
        File(fakeStorageDir, "$fakeRemoteConfigurationId.metadata.json").writeText(fakeMetadata.toJson().toString())

        // When
        val appliedService = createWithDefaultFactory(mode = RemoteConfigurationMode.StoreOnly(applied = true))
        val notAppliedService = createWithDefaultFactory(mode = RemoteConfigurationMode.StoreOnly(applied = false))

        // Then
        assertThat(appliedService.getSyncMetadata()?.syncId).isEqualTo(fakeMetadata.syncId)
        assertThat(notAppliedService.getSyncMetadata()).isNull()
    }

    // endregion

    private fun buildServiceWithRealFiles(
        mode: RemoteConfigurationMode,
        fetcher: RemoteConfigFetcher = mockFetcher
    ): RemoteConfigServiceImpl {
        return RemoteConfigServiceImpl(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = fetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = mode
        )
    }

    private fun createWithDefaultFactory(mode: RemoteConfigurationMode): RemoteConfigService {
        return DatadogCore.DEFAULT_REMOTE_CONFIG_SERVICE_FACTORY.create(
            remoteConfigurationId = fakeRemoteConfigurationId,
            remoteConfigurationEndpoint = fakeEndpoint,
            fetcher = mockFetcher,
            storageDir = fakeStorageDir,
            executor = mockExecutor,
            internalLogger = mockInternalLogger,
            timeProvider = mockTimeProvider,
            mode = mode
        )
    }

    companion object {
        private const val FAKE_WRAPPER_DOCUMENT =
            "{\"platform\":\"react-native\",\"rum\":{\"trackResources\":false}}"
    }
}
