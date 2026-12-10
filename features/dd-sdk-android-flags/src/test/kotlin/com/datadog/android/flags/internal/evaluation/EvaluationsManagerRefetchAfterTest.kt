/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.evaluation

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.context.DatadogContext
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureScope
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.core.persistence.datastore.DataStoreContent
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.FlagsContextSupersededException
import com.datadog.android.flags.internal.FlagsStateManager
import com.datadog.android.flags.internal.model.FlagsStateEntry
import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsReader
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResponse
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResult
import com.datadog.android.flags.internal.repository.AgeLimit
import com.datadog.android.flags.internal.repository.DefaultFlagsRepository
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.internal.repository.FlagsReuse
import com.datadog.android.flags.internal.repository.net.PrecomputeMapper
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
import com.datadog.android.flags.model.ResolutionReason
import com.datadog.android.flags.utils.forge.ForgeConfigurator
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.json.JSONObject
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.isA
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ExecutorService

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class EvaluationsManagerRefetchAfterTest {

    @Mock
    lateinit var mockSdkCore: InternalSdkCore

    @Mock
    lateinit var mockExecutorService: ExecutorService

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockDataStore: DataStoreHandler

    @Mock
    lateinit var mockAssignmentsReader: PrecomputedAssignmentsReader

    @Mock
    lateinit var mockPrecomputeMapper: PrecomputeMapper

    @Mock
    lateinit var mockFlagsStateManager: FlagsStateManager

    @Mock
    lateinit var mockFlagsFeatureScope: FeatureScope

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @Mock
    lateinit var mockCallback: EvaluationContextCallback

    @Forgery
    lateinit var fakeDatadogContext: DatadogContext

    @StringForgery
    lateinit var fakeTargetingKey: String

    @StringForgery
    lateinit var fakeFlagKey: String

    @LongForgery(min = 1_700_000_000_000L, max = 1_800_000_000_000L)
    var fakeNowMs: Long = 0L

    @LongForgery(min = 1_000_000L, max = 1_000_000_000L)
    var fakeElapsedMs: Long = 0L

    private lateinit var fakeContext: EvaluationContext
    private lateinit var fakeFlags: Map<String, PrecomputedFlag>
    private var loadCallback: DataStoreReadCallback<FlagsStateEntry>? = null
    private lateinit var repository: DefaultFlagsRepository

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeContext = EvaluationContext(fakeTargetingKey, mapOf(forge.anAlphabeticalString() to forge.aString()))
        fakeFlags = mapOf(
            fakeFlagKey to PrecomputedFlag(
                variationType = "string",
                variationValue = forge.anAlphabeticalString(),
                doLog = false,
                allocationKey = forge.anAlphabeticalString(),
                variationKey = forge.anAlphabeticalString(),
                extraLogging = JSONObject(),
                reason = ResolutionReason.TARGETING_MATCH.name
            )
        )
        whenever(mockSdkCore.internalLogger) doReturn mockInternalLogger
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doAnswer { fakeNowMs }
        whenever(mockTimeProvider.getDeviceElapsedRealtimeMillis()) doAnswer { fakeElapsedMs }
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doReturn fakeDatadogContext
        whenever(mockExecutorService.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        doAnswer {
            loadCallback = it.getArgument(2)
            null
        }.whenever(mockDataStore).value<FlagsStateEntry>(any(), anyOrNull(), any(), any())
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>())) doReturn
            PrecomputedAssignmentsResponse(RESPONSE_JSON, null)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())) doReturn
            PrecomputedAssignmentsResponse(RESPONSE_JSON, null)
        whenever(mockPrecomputeMapper.map(eq(RESPONSE_JSON), anyOrNull())) doReturn PrecomputedAssignments(fakeFlags)
        whenever(mockPrecomputeMapper.map(eq(RESPONSE_JSON), anyOrNull(), eq(true))) doReturn
            PrecomputedAssignments(fakeFlags)
    }

    // region reuse

    @Test
    fun `M send a request each time W updateEvaluationsForContext() {default refetchAfter}`() {
        // Given
        val testedManager = createManager(refetchAfterMs = 0L)
        loadPersisted(ageMs = 1L)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(2)
    }

    @Test
    fun `M use persisted flags without a request W updateEvaluationsForContext() {younger than refetchAfter}`(
        @LongForgery(min = 0L, max = REFETCH_AFTER_MS - 1L) fakeAgeMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        verifyRequests(0)
        verify(mockCallback).onSuccess()
        inOrder(mockFlagsStateManager) {
            verify(mockFlagsStateManager).updateState(FlagsClientState.Reconciling)
            verify(mockFlagsStateManager).updateState(FlagsClientState.Ready)
        }
        val snapshot = checkNotNull(repository.getEvaluationSnapshot(fakeFlagKey))
        assertThat(checkNotNull(snapshot.flag).reason).isEqualTo(ResolutionReason.CACHED.name)
        assertThat(snapshot.context).isEqualTo(fakeContext)
    }

    @Test
    fun `M use flags in memory without a request W updateEvaluationsForContext() {same context}`(
        @LongForgery(min = 0L, max = REFETCH_AFTER_MS - 1L) fakeAgeMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = null)
        testedManager.updateEvaluationsForContext(fakeContext)
        advanceClocks(fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        verifyRequests(1)
        verify(mockCallback).onSuccess()
        argumentCaptor<FlagsClientState> {
            verify(mockFlagsStateManager, times(4)).updateState(capture())
            assertThat(allValues).containsExactly(
                FlagsClientState.Reconciling,
                FlagsClientState.Ready,
                FlagsClientState.Reconciling,
                FlagsClientState.Ready
            )
        }
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags at refetchAfter}`(
        @LongForgery(min = REFETCH_AFTER_MS, max = REFETCH_AFTER_MS * 10) fakeAgeMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
        verify(mockFlagsStateManager).updateState(FlagsClientState.Ready)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {flags in memory reach refetchAfter}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = null)
        testedManager.updateEvaluationsForContext(fakeContext)
        advanceClocks(REFETCH_AFTER_MS)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(2)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {different context}`(forge: Forge) {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = 1L)
        val otherContext = fakeContext.copy(attributes = fakeContext.attributes + (forge.aString() to forge.aString()))

        // When
        testedManager.updateEvaluationsForContext(otherContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags without a request time}`(
        @LongForgery(max = 1L) fakeStoredAtMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = FlagsStateEntry(fakeContext, fakeFlags, fakeStoredAtMs, assignmentAuthorized = false))

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted request time in the future}`(
        @LongForgery(min = 1L, max = 86_400_000L) fakeAheadMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = -fakeAheadMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {device clock behind, flags in memory}`(
        @LongForgery(min = 0L, max = REFETCH_AFTER_MS - 1L) fakeDeviceAdvanceMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = null)
        testedManager.updateEvaluationsForContext(fakeContext)
        fakeElapsedMs += REFETCH_AFTER_MS
        fakeNowMs += fakeDeviceAdvanceMs

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(2)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {device clock set back after the persisted load}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = 1L)
        fakeElapsedMs += REFETCH_AFTER_MS

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags past staleAfter}`(
        @LongForgery(min = 1L, max = REFETCH_AFTER_MS - 1L) fakeStaleAfterMs: Long
    ) {
        // Given
        val testedManager = createManager(staleAfterMs = fakeStaleAfterMs)
        loadPersisted(ageMs = fakeStaleAfterMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags past expireAfter}`(
        @LongForgery(min = 1L, max = REFETCH_AFTER_MS - 1L) fakeExpireAfterMs: Long
    ) {
        // Given
        val testedManager = createManager(expireAfterMs = fakeExpireAfterMs)
        loadPersisted(ageMs = fakeExpireAfterMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M use stored flags until staleAfter W updateEvaluationsForContext() {refetchAfter Long MAX_VALUE}`(
        @LongForgery(min = 2L, max = 86_400_000L) fakeStaleAfterMs: Long
    ) {
        // Given
        val testedManager = createManager(refetchAfterMs = Long.MAX_VALUE, staleAfterMs = fakeStaleAfterMs)
        loadPersisted(ageMs = fakeStaleAfterMs - 1L)
        testedManager.updateEvaluationsForContext(fakeContext)
        advanceClocks(1L)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags not loaded}`() {
        // Given
        val testedManager = createManager()

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
        mockInternalLogger.verifyReuseMiss("cache_read_timeout", ageMs = null)
    }

    @Test
    fun `M count the age from the request W updateEvaluationsForContext() {slow response}`(
        @LongForgery(min = 1L, max = REFETCH_AFTER_MS - 1L) fakeResponseDurationMs: Long
    ) {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = null)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>())) doAnswer {
            advanceClocks(fakeResponseDurationMs)
            PrecomputedAssignmentsResponse(RESPONSE_JSON, null)
        }
        testedManager.updateEvaluationsForContext(fakeContext)
        advanceClocks(REFETCH_AFTER_MS - fakeResponseDurationMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(2)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {flags no longer reusable at the check under the lock}`() {
        // Given
        val testedManager = createManager(
            wrapRepository = { delegate ->
                var calls = 0
                object : FlagsRepository by delegate {
                    override fun reusableFlags(context: EvaluationContext, refetchAfterMs: Long): FlagsReuse =
                        if (calls++ == 0) FlagsReuse.Hit(0L) else delegate.reusableFlags(context, refetchAfterMs)
                }
            }
        )
        loadPersisted(entry = null)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M cancel the initialization timeout W updateEvaluationsForContext() {stored flags reused}`(
        @LongForgery(min = 1L, max = 60_000L) fakeTimeoutMs: Long
    ) {
        // Given
        var cancelled = false
        val testedManager = createManager(
            initializationTimeoutMs = fakeTimeoutMs,
            initializationTimeoutScheduler = { _, _ -> { cancelled = true } }
        )
        loadPersisted(ageMs = 1L)

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        verifyRequests(0)
        assertThat(cancelled).isTrue()
        verify(mockCallback).onSuccess()
        verify(mockCallback, never()).onFailure(any())
    }

    @Test
    fun `M complete as superseded W updateEvaluationsForContext() {newer request before the check under the lock}`(
        forge: Forge
    ) {
        // Given
        lateinit var testedManager: EvaluationsManager
        val newerContext = fakeContext.copy(attributes = fakeContext.attributes + (forge.aString() to forge.aString()))
        testedManager = createManager(
            experimentationOptOut = ExperimentationOptOut(ExperimentationOptOutMode.IMMEDIATE),
            wrapRepository = { delegate ->
                var calls = 0
                object : FlagsRepository by delegate {
                    override fun reusableFlags(context: EvaluationContext, refetchAfterMs: Long): FlagsReuse {
                        if (calls++ == 0) testedManager.prepare(newerContext)
                        return delegate.reusableFlags(context, refetchAfterMs)
                    }
                }
            }
        )
        loadPersisted(ageMs = 1L)

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        verifyRequests(0)
        verify(mockCallback).onFailure(isA<FlagsContextSupersededException>())
    }

    // endregion

    // region assignment authorization

    @Test
    fun `M send a request W updateEvaluationsForContext() {context with an assignment token}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = 1L)
        val tokenContext = fakeContext.copy(attributes = fakeContext.attributes + (TOKEN_ATTRIBUTE to TOKEN))

        // When
        testedManager.updateEvaluationsForContext(tokenContext)

        // Then
        verify(mockAssignmentsReader).readPrecomputedFlags(eq(fakeContext), any(), isA<Diagnostics>(), eq(TOKEN))
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {flags received with an assignment token}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = null)
        val tokenContext = fakeContext.copy(attributes = fakeContext.attributes + (TOKEN_ATTRIBUTE to TOKEN))
        testedManager.updateEvaluationsForContext(tokenContext)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
        mockInternalLogger.verifyReuseMiss("assignment_token", ageMs = 0L)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags received with an assignment token}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = FlagsStateEntry(fakeContext, fakeFlags, fakeNowMs - 1L, assignmentAuthorized = true))

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags without the token marker}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(entry = FlagsStateEntry(fakeContext, fakeFlags, fakeNowMs - 1L))

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {flags kept after an authorization rejection}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = 1L)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())) doReturn
            PrecomputedAssignmentsResult.AuthorizationRejected
        val tokenContext = fakeContext.copy(attributes = fakeContext.attributes + (TOKEN_ATTRIBUTE to TOKEN))
        testedManager.updateEvaluationsForContext(tokenContext)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {persisted flags load after an authorization rejection}`() {
        // Given
        val testedManager = createManager()
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())) doReturn
            PrecomputedAssignmentsResult.AuthorizationRejected
        val tokenContext = fakeContext.copy(attributes = fakeContext.attributes + (TOKEN_ATTRIBUTE to TOKEN))
        testedManager.updateEvaluationsForContext(tokenContext)
        loadPersisted(ageMs = 1L)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
    }

    @Test
    fun `M send a request after a restart W updateEvaluationsForContext() {flags received with an assignment token}`() {
        // Given
        createManager().apply {
            loadPersisted(entry = null)
            updateEvaluationsForContext(
                fakeContext.copy(attributes = fakeContext.attributes + (TOKEN_ATTRIBUTE to TOKEN))
            )
        }
        val savedEntry = argumentCaptor<FlagsStateEntry> {
            verify(mockDataStore).setValue(any(), capture(), any(), anyOrNull(), any())
        }.lastValue
        val testedManager = createManager()
        loadPersisted(entry = savedEntry)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        assertThat(savedEntry.assignmentAuthorized).isTrue()
        verifyRequests(1)
    }

    // endregion

    // region logs

    @Test
    fun `M log the reuse W updateEvaluationsForContext() {younger than refetchAfter}`() {
        // Given
        val testedManager = createManager()
        loadPersisted(ageMs = 1L)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            "Stored flags replace the request: ageMs=1, refetchAfterMs=$REFETCH_AFTER_MS",
            mode = atLeastOnce()
        )
    }

    // endregion

    private fun createManager(
        refetchAfterMs: Long = REFETCH_AFTER_MS,
        staleAfterMs: Long? = null,
        expireAfterMs: Long? = null,
        initializationTimeoutMs: Long? = null,
        initializationTimeoutScheduler: InitializationTimeoutScheduler = InitializationTimeoutScheduler { _, _ -> {} },
        experimentationOptOut: ExperimentationOptOut = ExperimentationOptOut(),
        wrapRepository: (FlagsRepository) -> FlagsRepository = { it }
    ): EvaluationsManager {
        repository = DefaultFlagsRepository(
            featureSdkCore = mockSdkCore,
            instanceName = fakeTargetingKey,
            dataStore = mockDataStore,
            flagSelection = null,
            persistenceLoadTimeoutMs = 0L,
            expireAfter = AgeLimit(expireAfterMs) { fakeElapsedMs },
            staleAfter = AgeLimit(staleAfterMs) { fakeElapsedMs }
        )
        return EvaluationsManager(
            sdkCore = mockSdkCore,
            executorService = mockExecutorService,
            internalLogger = mockInternalLogger,
            flagsRepository = wrapRepository(repository),
            assignmentsReader = mockAssignmentsReader,
            precomputeMapper = mockPrecomputeMapper,
            flagStateManager = mockFlagsStateManager,
            initializationTimeoutMs = initializationTimeoutMs,
            initializationTimeoutScheduler = initializationTimeoutScheduler,
            experimentationOptOut = experimentationOptOut,
            expireAfterMs = expireAfterMs,
            staleAfterMs = staleAfterMs,
            refetchAfterMs = refetchAfterMs
        )
    }

    private fun loadPersisted(ageMs: Long) {
        loadPersisted(FlagsStateEntry(fakeContext, fakeFlags, fakeNowMs - ageMs, assignmentAuthorized = false))
    }

    private fun loadPersisted(entry: FlagsStateEntry?) {
        checkNotNull(loadCallback).onSuccess(entry?.let { DataStoreContent(0, it) })
    }

    private fun advanceClocks(durationMs: Long) {
        fakeNowMs += durationMs
        fakeElapsedMs += durationMs
    }

    private fun verifyRequests(count: Int) {
        verify(mockAssignmentsReader, times(count)).readPrecomputedFlags(any(), any(), isA<Diagnostics>())
        if (count == 0) {
            verify(mockAssignmentsReader, never()).readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())
        }
    }

    private fun InternalLogger.verifyReuseMiss(reason: String, ageMs: Long?) {
        verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            "Stored flags do not replace the request: reason=$reason, ageMs=$ageMs, refetchAfterMs=$REFETCH_AFTER_MS",
            mode = atLeastOnce()
        )
    }

    companion object {
        private const val REFETCH_AFTER_MS = 60_000L
        private const val RESPONSE_JSON = "{\"data\": {\"attributes\": {\"flags\": {}}}}"
        private const val TOKEN_ATTRIBUTE = AssignmentAuthorization.ATTRIBUTE
        private const val TOKEN = "header.payload.signature"
    }
}
