/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.DatadogSite
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.core.persistence.datastore.DataStoreContent
import com.datadog.android.flags.utils.InMemoryDataStoreHandler
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.utils.verifyLog
import com.google.gson.JsonParseException
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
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
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doThrow
import org.mockito.kotlin.eq
import org.mockito.kotlin.isNull
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import org.mockito.stubbing.Answer
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class ExposureCacheTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockWriteExecutor: ScheduledExecutorService

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @StringForgery
    lateinit var fakeCustomExposureEndpoint: String

    @LongForgery
    var fakeKey: Long = 0L

    @LongForgery
    var fakeValue: Long = 0L

    private lateinit var fakeDataStore: InMemoryDataStoreHandler
    private lateinit var testedCache: ExposureCache

    // The delayed writes, which run when a test calls runScheduledWrites().
    private val scheduledWrites = mutableListOf<Runnable>()
    private val captureWrite = Answer<ScheduledFuture<*>> {
        scheduledWrites.add(it.getArgument(0))
        mock()
    }

    @BeforeEach
    fun `set up`() {
        // The cache writes only under granted consent.
        fakeDatadogContext = fakeDatadogContext.copy(trackingConsent = TrackingConsent.GRANTED)
        fakeDataStore = InMemoryDataStoreHandler()
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.createScheduledExecutorService(any())) doReturn mockWriteExecutor
        whenever(mockWriteExecutor.schedule(any<Runnable>(), any(), any())).thenAnswer(captureWrite)
        whenever(mockFlagsFeatureScope.dataStore) doReturn fakeDataStore
        whenever(mockFlagsFeatureScope.withContext(any(), any())) doAnswer {
            it.getArgument<(DatadogContext) -> Unit>(1).invoke(fakeDatadogContext)
        }
        testedCache = createCache()
    }

    // region Repeat rule

    @Test
    fun `M report a new exposure then a repeat W record() twice`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)

        // When
        val first = testedCache.record(entry)
        val second = testedCache.record(entry)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
    }

    @Test
    fun `M report a new exposure each time W record() {value of a key changes back and forth}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        val changed = ExposureCacheEntry(fakeKey, fakeValue + 1)

        // When
        val results = listOf(entry, changed, entry, changed).map { testedCache.record(it) }

        // Then
        assertThat(results).containsExactly(false, false, false, false)
    }

    @Test
    fun `M keep the entry of each key W record() {keys change back and forth}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        val otherKey = ExposureCacheEntry(fakeKey + 1, fakeValue)

        // When
        val results = listOf(entry, otherKey, entry, otherKey).map { testedCache.record(it) }

        // Then
        assertThat(results).containsExactly(false, false, true, true)
    }

    @Test
    fun `M record nothing W contains()`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)

        // When
        val before = testedCache.contains(entry)
        val first = testedCache.record(entry)
        val after = testedCache.contains(entry)

        // Then
        assertThat(before).isFalse()
        assertThat(first).isFalse()
        assertThat(after).isTrue()
    }

    // endregion

    // region Limit and eviction

    @Test
    fun `M keep the browser SDK's limit W record() {one entry over 50,000}`() {
        // Given
        fakeDataStore.deferOperations = true
        val entries = (0..BROWSER_LIMIT).map { ExposureCacheEntry(it.toLong(), fakeValue) }
        entries.forEach { testedCache.record(it) }

        // When
        val oldest = testedCache.contains(entries.first())
        val kept = entries.drop(1).map { testedCache.contains(it) }

        // Then
        assertThat(oldest).isFalse()
        assertThat(kept).containsOnly(true)
    }

    @Test
    fun `M evict the least recently used entry W record() {limit reached after a check}`() {
        // Given
        testedCache = createCache(maxEntries = SMALL_LIMIT)
        val entries = (0 until SMALL_LIMIT).map { ExposureCacheEntry(it.toLong(), fakeValue) }
        entries.forEach { testedCache.record(it) }
        testedCache.contains(entries[0])

        // When
        testedCache.record(ExposureCacheEntry(SMALL_LIMIT.toLong(), fakeValue))

        // Then
        assertThat(testedCache.contains(entries[0])).isTrue()
        assertThat(testedCache.contains(entries[1])).isFalse()
        assertThat(testedCache.contains(entries[2])).isTrue()
    }

    // endregion

    // region Persistence

    @Test
    fun `M report a repeat W record() {after a restart}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()
        val restartedCache = createCache()

        // When
        val isLoaded = restartedCache.waitForLoad(LOAD_TIMEOUT_MS)
        val isRepeat = restartedCache.record(entry)

        // Then
        assertThat(isLoaded).isTrue()
        assertThat(isRepeat).isTrue()
    }

    @Test
    fun `M keep the least recently used order W record() {after a restart}`() {
        // Given
        testedCache = createCache(maxEntries = SMALL_LIMIT)
        val entries = (0 until SMALL_LIMIT).map { ExposureCacheEntry(it.toLong(), fakeValue) }
        entries.forEach { testedCache.record(it) }
        testedCache.contains(entries[0])
        testedCache.record(ExposureCacheEntry(fakeKey, fakeValue + 1))
        runScheduledWrites()
        val restartedCache = createCache(maxEntries = SMALL_LIMIT)

        // When
        restartedCache.record(ExposureCacheEntry(fakeKey + 1, fakeValue + 2))

        // Then
        assertThat(restartedCache.contains(entries[0])).isTrue()
        assertThat(restartedCache.contains(entries[2])).isFalse()
    }

    @Test
    fun `M drop the oldest entries and rewrite W waitForLoad() {stored entries over the limit}`() {
        // Given
        val entries = (0..SMALL_LIMIT).map { ExposureCacheEntry(it.toLong(), fakeValue) }
        fakeDataStore.storeValue(
            ExposureCache.STORAGE_KEY,
            ExposureCacheCodec(
                mockInternalLogger
            ).encode(
                ExposureCacheSnapshot(ExposureCache.scopeOf(fakeDatadogContext, fakeCustomExposureEndpoint), entries)
            )
        )
        testedCache = createCache(maxEntries = SMALL_LIMIT)

        // When
        testedCache.waitForLoad(LOAD_TIMEOUT_MS)
        runScheduledWrites()

        // Then
        assertThat(fakeDataStore.writeCount).isEqualTo(1)
        assertThat(storedEntries()).isEqualTo(entries.drop(1))
        assertThat(testedCache.contains(entries.first())).isFalse()
    }

    @Test
    fun `M write nothing before the load W record() {load not complete}`() {
        // Given
        val stored = ExposureCacheEntry(fakeKey, fakeValue)
        createCache().record(stored)
        runScheduledWrites()
        fakeDataStore.deferOperations = true
        testedCache = createCache()
        val recorded = listOf(ExposureCacheEntry(fakeKey + 1, fakeValue), ExposureCacheEntry(fakeKey + 2, fakeValue))
        recorded.forEach { testedCache.record(it) }
        val writesBeforeLoad = fakeDataStore.writeCount
        val scheduledBeforeLoad = scheduledWrites.size

        // When
        fakeDataStore.runPendingOperations()
        runScheduledWrites()
        fakeDataStore.runPendingOperations()

        // Then
        assertThat(scheduledBeforeLoad).isZero()
        assertThat(fakeDataStore.writeCount - writesBeforeLoad).isEqualTo(1)
        assertThat(storedEntries()).isEqualTo(listOf(stored) + recorded)
    }

    @Test
    fun `M prefer the entry recorded while loading W record() {stored entry with another value}`() {
        // Given
        val stored = ExposureCacheEntry(fakeKey, fakeValue)
        val recorded = ExposureCacheEntry(fakeKey, fakeValue + 1)
        createCache().record(stored)
        runScheduledWrites()
        fakeDataStore.deferOperations = true
        testedCache = createCache()
        testedCache.record(recorded)

        // When
        fakeDataStore.runPendingOperations()

        // Then
        assertThat(testedCache.contains(recorded)).isTrue()
        assertThat(testedCache.contains(stored)).isFalse()
    }

    @Test
    fun `M write the changes in one write W record() {changes before the write runs}`(forge: Forge) {
        // Given
        testedCache.waitForLoad(LOAD_TIMEOUT_MS)
        fakeDataStore.deferOperations = true
        val entries = forge.aList(size = forge.anInt(2, 10)) { ExposureCacheEntry(aLong(), aLong()) }
            .distinctBy { it.key }
        testedCache.record(entries.first())
        runScheduledWrites()
        entries.drop(1).forEach { testedCache.record(it) }

        // When
        fakeDataStore.runPendingOperations()

        // Then
        assertThat(fakeDataStore.writeCount).isEqualTo(1)
        assertThat(storedEntries()).isEqualTo(entries)
        // The datastore could drop the queued write, so the later changes schedule another one.
        verify(mockWriteExecutor, times(2)).schedule(any<Runnable>(), any(), any())
    }

    @Test
    fun `M write nothing W record() {repeat}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()

        // When
        testedCache.record(entry)
        runScheduledWrites()

        // Then
        assertThat(fakeDataStore.writeCount).isEqualTo(1)
    }

    @Test
    fun `M ignore the stored data W record() {stored data is not readable}`(@StringForgery fakeData: String) {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        fakeDataStore.storeValue(ExposureCache.STORAGE_KEY, fakeData)

        // When
        val isRepeat = testedCache.record(entry)
        runScheduledWrites()

        // Then
        assertThat(isRepeat).isFalse()
        assertThat(storedEntries()).containsExactly(entry)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            ExposureCacheCodec.READ_FAILED_MESSAGE,
            throwableClass = JsonParseException::class.java
        )
    }

    @Test
    fun `M load no entry W waitForLoad() {datastore read fails}`(@Mock mockDataStore: DataStoreHandler) {
        // Given
        whenever(mockFlagsFeatureScope.dataStore) doReturn mockDataStore
        whenever(mockDataStore.value(any(), isNull(), any<DataStoreReadCallback<ExposureCacheSnapshot>>(), any()))
            .doAnswer { it.getArgument<DataStoreReadCallback<ExposureCacheSnapshot>>(2).onFailure() }

        // When
        val isLoaded = testedCache.waitForLoad(LOAD_TIMEOUT_MS)

        // Then
        assertThat(isLoaded).isTrue()
        assertThat(testedCache.record(ExposureCacheEntry(fakeKey, fakeValue))).isFalse()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            ExposureCacheCodec.READ_FAILED_MESSAGE
        )
    }

    @Test
    fun `M keep entries in memory W record() {no Flags feature}`() {
        // Given
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null
        val entry = ExposureCacheEntry(fakeKey, fakeValue)

        // When
        val first = testedCache.record(entry)
        val second = testedCache.record(entry)
        testedCache.stop()

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        assertThat(fakeDataStore.writeCount).isZero()
        verify(mockSdkCore, never()).createScheduledExecutorService(any())
    }

    @Test
    fun `M load once W record() {several calls}`(forge: Forge) {
        // When
        repeat(forge.anInt(2, 10)) { testedCache.record(ExposureCacheEntry(forge.aLong(), forge.aLong())) }

        // Then
        verify(mockFlagsFeatureScope).withContext(eq(emptySet()), any())
    }

    // endregion

    // region Delayed write

    @Test
    fun `M write once, 1 s after the first change W record() {several changes}`(forge: Forge) {
        // Given
        testedCache.waitForLoad(LOAD_TIMEOUT_MS)
        val entries = forge.aList(size = forge.anInt(2, 10)) { ExposureCacheEntry(aLong(), aLong()) }
            .distinctBy { it.key }

        // When
        entries.forEach { testedCache.record(it) }
        val writesBeforeDelay = fakeDataStore.writeCount
        runScheduledWrites()

        // Then
        // Like the iOS SDK's cache, every change in that second shares one write.
        verify(mockWriteExecutor).schedule(any<Runnable>(), eq(IOS_WRITE_DELAY_MS), eq(TimeUnit.MILLISECONDS))
        assertThat(writesBeforeDelay).isZero()
        assertThat(fakeDataStore.writeCount).isEqualTo(1)
        assertThat(storedEntries()).isEqualTo(entries)
    }

    @Test
    fun `M schedule another write W record() {change after the write}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        val otherEntry = ExposureCacheEntry(fakeKey + 1, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()

        // When
        testedCache.record(otherEntry)
        runScheduledWrites()

        // Then
        verify(mockWriteExecutor, times(2)).schedule(any<Runnable>(), any(), any())
        assertThat(fakeDataStore.writeCount).isEqualTo(2)
        assertThat(storedEntries()).containsExactly(entry, otherEntry)
    }

    @Test
    fun `M create the write executor once W record() {two writes}`() {
        // Given
        testedCache.record(ExposureCacheEntry(fakeKey, fakeValue))
        runScheduledWrites()

        // When
        testedCache.record(ExposureCacheEntry(fakeKey + 1, fakeValue))

        // Then
        verify(mockSdkCore).createScheduledExecutorService(ExposureCache.WRITE_EXECUTOR_NAME)
    }

    @Test
    fun `M create no executor W contains() and waitForLoad()`() {
        // When
        testedCache.waitForLoad(LOAD_TIMEOUT_MS)
        testedCache.contains(ExposureCacheEntry(fakeKey, fakeValue))

        // Then
        verify(mockSdkCore, never()).createScheduledExecutorService(any())
    }

    @Test
    fun `M schedule the write again W record() {executor rejected the write}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        val otherEntry = ExposureCacheEntry(fakeKey + 1, fakeValue)
        doThrow(RejectedExecutionException()).doAnswer(captureWrite)
            .whenever(mockWriteExecutor).schedule(any<Runnable>(), any(), any())
        testedCache.record(entry)

        // When
        testedCache.record(otherEntry)
        runScheduledWrites()

        // Then
        assertThat(storedEntries()).containsExactly(entry, otherEntry)
    }

    @Test
    fun `M write the changes W record() {earlier write dropped by the datastore}`() {
        // Given
        val dropped = ExposureCacheEntry(fakeKey, fakeValue)
        val recorded = ExposureCacheEntry(fakeKey + 1, fakeValue)
        testedCache.record(dropped)
        fakeDataStore.dropsOperations = true
        runScheduledWrites()
        fakeDataStore.dropsOperations = false

        // When
        testedCache.record(recorded)
        runScheduledWrites()

        // Then
        assertThat(storedEntries()).containsExactly(dropped, recorded)
    }

    @Test
    fun `M write the changes again W delayed write runs {datastore write failed}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        fakeDataStore.failsWrites = true
        runNextScheduledWrite()
        fakeDataStore.failsWrites = false

        // When
        runScheduledWrites()

        // Then
        assertThat(storedEntries()).containsExactly(entry)
    }

    @Test
    fun `M double the delay of each retry, up to 1 min W delayed write runs {datastore writes keep failing}`(
        @IntForgery(min = 8, max = 16) fakeFailureCount: Int
    ) {
        // Given
        testedCache.record(ExposureCacheEntry(fakeKey, fakeValue))
        fakeDataStore.failsWrites = true

        // When
        repeat(fakeFailureCount) { runNextScheduledWrite() }

        // Then
        argumentCaptor<Long> {
            verify(mockWriteExecutor, times(fakeFailureCount + 1))
                .schedule(any<Runnable>(), capture(), eq(TimeUnit.MILLISECONDS))
            assertThat(allValues.take(4)).containsExactly(1_000L, 2_000L, 4_000L, 8_000L)
            assertThat(allValues).isSorted
            assertThat(allValues.last()).isEqualTo(MAX_RETRY_DELAY_MS)
        }
    }

    @Test
    fun `M write 1 s after the change W record() {write succeeded after a failure}`() {
        // Given
        testedCache.record(ExposureCacheEntry(fakeKey, fakeValue))
        fakeDataStore.failsWrites = true
        runNextScheduledWrite()
        fakeDataStore.failsWrites = false
        runNextScheduledWrite()

        // When
        testedCache.record(ExposureCacheEntry(fakeKey + 1, fakeValue))

        // Then
        argumentCaptor<Long> {
            verify(mockWriteExecutor, times(3)).schedule(any<Runnable>(), capture(), eq(TimeUnit.MILLISECONDS))
            assertThat(allValues).containsExactly(1_000L, 2_000L, 1_000L)
        }
    }

    // endregion

    // region stop

    @Test
    fun `M write at once and shut the executor down W stop() {unwritten changes}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)

        // When
        testedCache.stop()

        // Then
        verify(mockWriteExecutor).shutdownNow()
        assertThat(fakeDataStore.writeCount).isEqualTo(1)
        assertThat(storedEntries()).containsExactly(entry)
    }

    @Test
    fun `M write with the Flags feature of the load W stop() {feature removed from the SDK core}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        // The SDK core removes a feature before it stops it.
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn null

        // When
        testedCache.stop()

        // Then
        assertThat(storedEntries()).containsExactly(entry)
    }

    @Test
    fun `M write nothing W stop() {changes already written}`() {
        // Given
        testedCache.record(ExposureCacheEntry(fakeKey, fakeValue))
        runScheduledWrites()

        // When
        testedCache.stop()

        // Then
        assertThat(fakeDataStore.writeCount).isEqualTo(1)
    }

    @Test
    fun `M keep the stored entries W stop() {load not complete}`() {
        // Given
        val stored = ExposureCacheEntry(fakeKey, fakeValue)
        createCache().record(stored)
        runScheduledWrites()
        fakeDataStore.deferOperations = true
        testedCache = createCache()
        testedCache.record(ExposureCacheEntry(fakeKey + 1, fakeValue))

        // When
        testedCache.stop()
        fakeDataStore.runPendingOperations()

        // Then
        // A write before the load would replace the stored entries. The entries recorded while loading are lost.
        assertThat(scheduledWrites).isEmpty()
        assertThat(storedEntries()).containsExactly(stored)
    }

    @Test
    fun `M answer but write nothing W record() {after stop}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.waitForLoad(LOAD_TIMEOUT_MS)
        testedCache.stop()

        // When
        val first = testedCache.record(entry)
        val second = testedCache.record(entry)

        // Then
        assertThat(first).isFalse()
        assertThat(second).isTrue()
        assertThat(fakeDataStore.writeCount).isZero()
        verify(mockSdkCore, never()).createScheduledExecutorService(any())
    }

    // endregion

    // region Tracking consent

    @Test
    fun `M write only under granted consent W record() {consent pending, then granted}`() {
        // Given
        fakeDatadogContext = fakeDatadogContext.copy(trackingConsent = TrackingConsent.PENDING)
        testedCache = createCache()
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()
        testedCache.stop()
        val writesWhilePending = fakeDataStore.writeCount
        testedCache = createCache()
        testedCache.record(entry)

        // When
        testedCache.onConsentUpdated(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        runScheduledWrites()

        // Then
        // The SDK can still delete the events of pending consent.
        assertThat(writesWhilePending).isZero()
        assertThat(storedEntries()).containsExactly(entry)
    }

    @Test
    fun `M keep the changes unwritten W delayed write runs {consent no longer granted}`() {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        testedCache.onConsentUpdated(TrackingConsent.GRANTED, TrackingConsent.PENDING)
        runScheduledWrites()
        val writesWhilePending = fakeDataStore.writeCount

        // When
        testedCache.onConsentUpdated(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        runScheduledWrites()

        // Then
        assertThat(writesWhilePending).isZero()
        assertThat(storedEntries()).containsExactly(entry)
    }

    @Test
    fun `M report a new exposure W record() {consent changes from NOT_GRANTED}`(forge: Forge) {
        // Given
        val sent = ExposureCacheEntry(fakeKey, fakeValue)
        val dropped = ExposureCacheEntry(fakeKey + 1, fakeValue)
        testedCache.record(sent)
        testedCache.onConsentUpdated(TrackingConsent.GRANTED, TrackingConsent.NOT_GRANTED)
        val isRepeatWhileDenied = testedCache.record(sent)
        testedCache.record(dropped)

        // When
        testedCache.onConsentUpdated(
            TrackingConsent.NOT_GRANTED,
            forge.anElementFrom(TrackingConsent.PENDING, TrackingConsent.GRANTED)
        )

        // Then
        // Like the client's cache, it checks exposures under every consent.
        assertThat(isRepeatWhileDenied).isTrue()
        assertThat(testedCache.record(sent)).isFalse()
        // The SDK dropped the exposure event of this one.
        assertThat(testedCache.record(dropped)).isFalse()
        assertThat(testedCache.record(dropped)).isTrue()
    }

    @Test
    fun `M forget the exposures of a denial W record() {after a restart}`() {
        // Given
        val sent = ExposureCacheEntry(fakeKey, fakeValue)
        val dropped = ExposureCacheEntry(fakeKey + 1, fakeValue)
        testedCache.record(sent)
        runScheduledWrites()
        testedCache.onConsentUpdated(TrackingConsent.GRANTED, TrackingConsent.NOT_GRANTED)
        testedCache.record(dropped)
        runScheduledWrites()
        testedCache.stop()
        val storedBeforeRestart = storedEntries()
        val restartedCache = createCache()

        // When
        val isSentRepeat = restartedCache.record(sent)
        val isDroppedRepeat = restartedCache.record(dropped)

        // Then
        assertThat(storedBeforeRestart).containsExactly(sent)
        assertThat(isSentRepeat).isTrue()
        assertThat(isDroppedRepeat).isFalse()
    }

    @Test
    fun `M keep the reported consent W load completes {consent changed during the load}`() {
        // Given
        fakeDataStore.deferOperations = true
        testedCache.record(ExposureCacheEntry(fakeKey, fakeValue))
        testedCache.onConsentUpdated(TrackingConsent.GRANTED, TrackingConsent.NOT_GRANTED)

        // When
        fakeDataStore.runPendingOperations()
        runScheduledWrites()
        testedCache.stop()
        fakeDataStore.runPendingOperations()

        // Then
        assertThat(fakeDataStore.writeCount).isZero()
    }

    // endregion

    // region clearAllData

    @Test
    fun `M not write the cleared entries back W record() {after clearAllData()}`() {
        // Given
        val cleared = ExposureCacheEntry(fakeKey, fakeValue)
        val recorded = ExposureCacheEntry(fakeKey + 1, fakeValue)
        testedCache.record(cleared)
        runScheduledWrites()

        // When
        testedCache.clearAllData()
        // The SDK core deletes the persisted entries after the feature's clear.
        fakeDataStore.clearAllData()
        testedCache.record(recorded)
        runScheduledWrites()

        // Then
        assertThat(storedEntries()).containsExactly(recorded)
        assertThat(testedCache.record(cleared)).isFalse()
    }

    @Test
    fun `M drop the persisted entries of a load in progress W clearAllData()`() {
        // Given
        val persisted = ExposureCacheEntry(fakeKey, fakeValue)
        val recorded = ExposureCacheEntry(fakeKey + 1, fakeValue)
        createCache().record(persisted)
        runScheduledWrites()
        fakeDataStore.deferOperations = true
        testedCache = createCache()
        testedCache.record(recorded)

        // When
        testedCache.clearAllData()
        fakeDataStore.runPendingOperations()

        // Then
        assertThat(testedCache.contains(persisted)).isFalse()
        assertThat(testedCache.contains(recorded)).isFalse()
    }

    @Test
    fun `M write the entries recorded after the clear W clearAllData() {earlier write queued}`() {
        // Given
        val cleared = ExposureCacheEntry(fakeKey, fakeValue)
        val recorded = ExposureCacheEntry(fakeKey + 1, fakeValue)
        testedCache.record(cleared)
        fakeDataStore.deferOperations = true
        runScheduledWrites()

        // When
        testedCache.clearAllData()
        // The SDK core deletes the persisted entries after the feature's clear, so after the queued write.
        fakeDataStore.clearAllData()
        testedCache.record(recorded)
        fakeDataStore.runPendingOperations()
        runScheduledWrites()
        fakeDataStore.runPendingOperations()

        // Then
        assertThat(storedEntries()).containsExactly(recorded)
    }

    // endregion

    // region Scope

    @Test
    fun `M report a new exposure W record() {stored for another site, token, env, service or source}`(
        forge: Forge
    ) {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()
        val suffix = forge.anAlphabeticalString()
        fakeDatadogContext = forge.anElementFrom(
            fakeDatadogContext.copy(
                site = forge.aValueFrom(DatadogSite::class.java, exclude = listOf(fakeDatadogContext.site))
            ),
            fakeDatadogContext.copy(clientToken = fakeDatadogContext.clientToken + suffix),
            fakeDatadogContext.copy(env = fakeDatadogContext.env + suffix),
            fakeDatadogContext.copy(service = fakeDatadogContext.service + suffix),
            fakeDatadogContext.copy(source = fakeDatadogContext.source + suffix)
        )
        val otherScopeCache = createCache()

        // When
        val isRepeat = otherScopeCache.record(entry)

        // Then
        assertThat(isRepeat).isFalse()
    }

    @Test
    fun `M report a new exposure W record() {stored for another custom exposure endpoint}`(
        @StringForgery fakeOtherEndpoint: String
    ) {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()
        val otherScopeCache = ExposureCache(mockSdkCore, fakeOtherEndpoint + fakeCustomExposureEndpoint)

        // When
        val isRepeat = otherScopeCache.record(entry)

        // Then
        assertThat(isRepeat).isFalse()
    }

    @Test
    fun `M report a repeat W record() {stored for the same scope, other context fields}`(
        @Forgery fakeOtherContext: DatadogContext
    ) {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()
        fakeDatadogContext = fakeOtherContext.copy(
            site = fakeDatadogContext.site,
            clientToken = fakeDatadogContext.clientToken,
            env = fakeDatadogContext.env,
            service = fakeDatadogContext.service,
            source = fakeDatadogContext.source
        )
        val sameScopeCache = createCache()

        // When
        val isRepeat = sameScopeCache.record(entry)

        // Then
        assertThat(isRepeat).isTrue()
    }

    @Test
    fun `M replace the entries of another scope W record() {other scope wrote last}`(
        @StringForgery fakeSuffix: String
    ) {
        // Given
        val entry = ExposureCacheEntry(fakeKey, fakeValue)
        testedCache.record(entry)
        runScheduledWrites()
        val originalContext = fakeDatadogContext
        fakeDatadogContext = fakeDatadogContext.copy(clientToken = fakeDatadogContext.clientToken + fakeSuffix)
        createCache().record(ExposureCacheEntry(fakeKey + 1, fakeValue))
        runScheduledWrites()
        fakeDatadogContext = originalContext

        // When
        val isRepeat = createCache().record(entry)

        // Then
        assertThat(isRepeat).isFalse()
    }

    // endregion

    // region waitForLoad

    @Test
    fun `M return false W waitForLoad() {load not complete}`() {
        // Given
        fakeDataStore.deferOperations = true

        // When
        val isLoaded = testedCache.waitForLoad(0L)

        // Then
        assertThat(isLoaded).isFalse()
    }

    @Test
    fun `M return false and keep the interrupt W waitForLoad() {interrupted thread}`() {
        // Given
        fakeDataStore.deferOperations = true
        Thread.currentThread().interrupt()

        // When
        val isLoaded = testedCache.waitForLoad(LOAD_TIMEOUT_MS)

        // Then
        assertThat(isLoaded).isFalse()
        assertThat(Thread.interrupted()).isTrue()
    }

    @Test
    fun `M read the datastore again W waitForLoad() {earlier read dropped}`() {
        // Given
        fakeDataStore.dropsOperations = true
        testedCache.contains(ExposureCacheEntry(fakeKey, fakeValue))
        fakeDataStore.dropsOperations = false

        // When
        val isLoaded = testedCache.waitForLoad(LOAD_TIMEOUT_MS)

        // Then
        assertThat(isLoaded).isTrue()
    }

    @Test
    fun `M load the stored entries W record() {wait timed out on a dropped read}`() {
        // Given
        val stored = ExposureCacheEntry(fakeKey, fakeValue)
        createCache().record(stored)
        runScheduledWrites()
        testedCache = createCache()
        fakeDataStore.dropsOperations = true
        val isLoadedInTime = testedCache.waitForLoad(0L)
        fakeDataStore.dropsOperations = false

        // When
        val isRepeat = testedCache.record(stored)

        // Then
        assertThat(isLoadedInTime).isFalse()
        assertThat(isRepeat).isTrue()
    }

    @Test
    fun `M not restore the cleared entries W clearAllData() {second read completes after it}`(
        @Mock mockDataStore: DataStoreHandler
    ) {
        // Given
        val stored = ExposureCacheEntry(fakeKey, fakeValue)
        val storedContent = DataStoreContent(
            versionCode = 0,
            data = ExposureCacheSnapshot(
                ExposureCache.scopeOf(fakeDatadogContext, fakeCustomExposureEndpoint),
                listOf(stored)
            )
        )
        val readCallbacks = mutableListOf<DataStoreReadCallback<ExposureCacheSnapshot>>()
        whenever(mockFlagsFeatureScope.dataStore) doReturn mockDataStore
        whenever(mockDataStore.value(any(), isNull(), any<DataStoreReadCallback<ExposureCacheSnapshot>>(), any()))
            .doAnswer {
                readCallbacks.add(it.getArgument(2))
                Unit
            }
        testedCache.contains(stored)
        testedCache.waitForLoad(0L)
        readCallbacks.first().onSuccess(storedContent)

        // When
        testedCache.clearAllData()
        readCallbacks.last().onSuccess(storedContent)

        // Then
        assertThat(readCallbacks).hasSize(2)
        assertThat(testedCache.contains(stored)).isFalse()
    }

    // endregion

    private fun createCache(maxEntries: Int = ExposureCache.MAX_ENTRIES) =
        ExposureCache(mockSdkCore, fakeCustomExposureEndpoint, maxEntries)

    /** Runs the delayed writes, as if their delay passed. */
    private fun runScheduledWrites() {
        while (scheduledWrites.isNotEmpty()) {
            scheduledWrites.removeAt(0).run()
        }
    }

    /** Runs the next delayed write, but not the writes it schedules. */
    private fun runNextScheduledWrite() {
        scheduledWrites.removeAt(0).run()
    }

    private fun storedEntries(): List<ExposureCacheEntry> {
        val stored = checkNotNull(fakeDataStore.storedValue(ExposureCache.STORAGE_KEY)) { "Expected stored exposures" }
        val snapshot = checkNotNull(ExposureCacheCodec(mockInternalLogger).deserialize(stored)) {
            "Expected readable exposures"
        }
        return snapshot.entries
    }

    private companion object {
        const val BROWSER_LIMIT = 50_000
        const val IOS_WRITE_DELAY_MS = 1_000L
        const val MAX_RETRY_DELAY_MS = 60_000L
        const val SMALL_LIMIT = 3
        const val LOAD_TIMEOUT_MS = 1_000L
    }
}
