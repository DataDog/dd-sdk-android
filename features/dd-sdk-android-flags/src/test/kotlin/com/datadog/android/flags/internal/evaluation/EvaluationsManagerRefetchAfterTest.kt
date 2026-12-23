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
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.flags.EvaluationContextCallback
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.FlagsContextSupersededException
import com.datadog.android.flags.internal.FlagsStateManager
import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.datadog.android.flags.internal.model.PrecomputedAssignmentsRequest.Diagnostics
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsReader
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResponse
import com.datadog.android.flags.internal.net.PrecomputedAssignmentsResult
import com.datadog.android.flags.internal.repository.FlagsInstallation
import com.datadog.android.flags.internal.repository.FlagsRepository
import com.datadog.android.flags.internal.repository.FlagsReuse
import com.datadog.android.flags.internal.repository.net.PrecomputeMapper
import com.datadog.android.flags.model.EvaluationContext
import com.datadog.android.flags.model.FlagsClientState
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
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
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
    lateinit var mockFlagsRepository: FlagsRepository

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

    @Forgery
    lateinit var fakeContext: EvaluationContext

    @StringForgery
    lateinit var fakeToken: String

    @LongForgery(min = 0L, max = REFETCH_AFTER_MS - 1L)
    var fakeAgeMs: Long = 0L

    private lateinit var tokenContext: EvaluationContext

    @BeforeEach
    fun `set up`() {
        tokenContext = fakeContext.copy(
            attributes = fakeContext.attributes + (AssignmentAuthorization.ATTRIBUTE to fakeToken)
        )
        whenever(mockSdkCore.timeProvider) doReturn mockTimeProvider
        whenever(mockSdkCore.getFeature(Feature.FLAGS_FEATURE_NAME)) doReturn mockFlagsFeatureScope
        whenever(mockSdkCore.getDatadogContext(setOf(Feature.RUM_FEATURE_NAME))) doReturn fakeDatadogContext
        whenever(mockExecutorService.execute(any())) doAnswer { it.getArgument<Runnable>(0).run() }
        whenever(
            mockFlagsRepository.installFlagsAndContext(any(), any(), anyOrNull(), any(), anyOrNull(), any())
        ) doReturn FlagsInstallation { onInstalled -> onInstalled() }
        whenever(mockFlagsRepository.reusableFlags(any(), any())) doReturn
            FlagsReuse.Miss(FlagsReuse.Reason.NO_ELIGIBLE_CONFIGURATION)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>())) doReturn
            PrecomputedAssignmentsResponse(RESPONSE_JSON, null)
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())) doReturn
            PrecomputedAssignmentsResponse(RESPONSE_JSON, null)
        whenever(mockPrecomputeMapper.map(eq(RESPONSE_JSON), anyOrNull())) doReturn PrecomputedAssignments(emptyMap())
        whenever(mockPrecomputeMapper.map(eq(RESPONSE_JSON), anyOrNull(), eq(true))) doReturn
            PrecomputedAssignments(emptyMap())
    }

    // region reuse

    @Test
    fun `M send a request without a reuse check W updateEvaluationsForContext() {default refetchAfter}`() {
        // Given
        val testedManager = createManager(refetchAfterMs = 0L)
        whenever(mockFlagsRepository.reusableFlags(any(), any())) doReturn FlagsReuse.Hit(fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verify(mockFlagsRepository, never()).reusableFlags(any(), any())
        verifyRequests(1)
    }

    @Test
    fun `M use the stored flags without a request W updateEvaluationsForContext() {reuse hit}`() {
        // Given
        val testedManager = createManager()
        whenever(mockFlagsRepository.reusableFlags(fakeContext, REFETCH_AFTER_MS)) doReturn FlagsReuse.Hit(fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        verifyRequests(0)
        verify(mockFlagsRepository, times(2)).reusableFlags(fakeContext, REFETCH_AFTER_MS)
        verify(mockFlagsRepository, never()).installFlagsAndContext(
            any(),
            any(),
            anyOrNull(),
            any(),
            anyOrNull(),
            any()
        )
        verify(mockCallback).onSuccess()
        inOrder(mockFlagsStateManager) {
            verify(mockFlagsStateManager).updateState(FlagsClientState.Reconciling)
            verify(mockFlagsStateManager).updateState(FlagsClientState.Ready)
        }
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            "Stored flags replace the request: ageMs=$fakeAgeMs, refetchAfterMs=$REFETCH_AFTER_MS",
            mode = atLeastOnce()
        )
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {reuse miss}`(forge: Forge) {
        // Given
        val fakeReason = forge.aValueFrom(FlagsReuse.Reason::class.java)
        val fakeMissAgeMs = forge.aNullable { aLong(min = 0L) }
        val testedManager = createManager()
        whenever(mockFlagsRepository.reusableFlags(fakeContext, REFETCH_AFTER_MS)) doReturn
            FlagsReuse.Miss(fakeReason, fakeMissAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
        mockInternalLogger.verifyReuseMiss(fakeReason.value, fakeMissAgeMs)
    }

    @Test
    fun `M send a request W updateEvaluationsForContext() {reuse miss at the check under the lock}`() {
        // Given
        val testedManager = createManager()
        whenever(mockFlagsRepository.reusableFlags(fakeContext, REFETCH_AFTER_MS))
            .doReturn(FlagsReuse.Hit(fakeAgeMs), FlagsReuse.Miss(FlagsReuse.Reason.TOO_OLD, REFETCH_AFTER_MS))

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verifyRequests(1)
        mockInternalLogger.verifyReuseMiss(FlagsReuse.Reason.TOO_OLD.value, REFETCH_AFTER_MS)
    }

    @Test
    fun `M cancel the initialization timeout W updateEvaluationsForContext() {reuse hit}`(
        @LongForgery(min = 1L, max = 60_000L) fakeTimeoutMs: Long
    ) {
        // Given
        var cancelled = false
        val testedManager = createManager(
            initializationTimeoutMs = fakeTimeoutMs,
            initializationTimeoutScheduler = { _, _ -> { cancelled = true } }
        )
        whenever(mockFlagsRepository.reusableFlags(fakeContext, REFETCH_AFTER_MS)) doReturn FlagsReuse.Hit(fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        assertThat(cancelled).isTrue()
        verify(mockCallback).onSuccess()
        verify(mockCallback, never()).onFailure(any())
    }

    @Test
    fun `M complete as superseded W updateEvaluationsForContext() {newer request before the check under the lock}`(
        @Forgery fakeNewerContext: EvaluationContext
    ) {
        // Given
        val testedManager = createManager(
            experimentationOptOut = ExperimentationOptOut(ExperimentationOptOutMode.IMMEDIATE)
        )
        var calls = 0
        whenever(mockFlagsRepository.reusableFlags(fakeContext, REFETCH_AFTER_MS)) doAnswer {
            if (calls++ == 0) testedManager.prepare(fakeNewerContext)
            FlagsReuse.Hit(fakeAgeMs)
        }

        // When
        testedManager.updateEvaluationsForContext(fakeContext, mockCallback)

        // Then
        verifyRequests(0)
        verify(mockCallback).onFailure(isA<FlagsContextSupersededException>())
    }

    // endregion

    // region assignment authorization

    @Test
    fun `M send a request without a reuse check W updateEvaluationsForContext() {assignment token}`() {
        // Given
        val testedManager = createManager()
        whenever(mockFlagsRepository.reusableFlags(any(), any())) doReturn FlagsReuse.Hit(fakeAgeMs)

        // When
        testedManager.updateEvaluationsForContext(tokenContext)

        // Then
        verify(mockFlagsRepository, never()).reusableFlags(any(), any())
        verify(mockAssignmentsReader).readPrecomputedFlags(eq(fakeContext), any(), isA<Diagnostics>(), eq(fakeToken))
        mockInternalLogger.verifyReuseMiss(FlagsReuse.Reason.ASSIGNMENT_TOKEN.value, ageMs = null)
    }

    @Test
    fun `M mark the flags W updateEvaluationsForContext() {response to a request with an assignment token}`() {
        // Given
        val testedManager = createManager()

        // When
        testedManager.updateEvaluationsForContext(tokenContext)

        // Then
        verify(mockFlagsRepository).installFlagsAndContext(
            eq(fakeContext),
            any(),
            anyOrNull(),
            any(),
            anyOrNull(),
            eq(true)
        )
    }

    @Test
    fun `M not mark the flags W updateEvaluationsForContext() {response to a request without a token}`() {
        // Given
        val testedManager = createManager()

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verify(mockFlagsRepository).installFlagsAndContext(
            eq(fakeContext),
            any(),
            anyOrNull(),
            any(),
            anyOrNull(),
            eq(false)
        )
    }

    @Test
    fun `M exclude the flags after the fallback reads them W updateEvaluationsForContext() {rejection}`() {
        // Given
        val testedManager = createManager()
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())) doReturn
            PrecomputedAssignmentsResult.AuthorizationRejected

        // When
        testedManager.updateEvaluationsForContext(tokenContext)

        // Then
        inOrder(mockFlagsRepository) {
            verify(mockFlagsRepository).getAssignmentsSnapshot()
            verify(mockFlagsRepository).excludeFromReuse()
        }
    }

    @Test
    fun `M not exclude the flags W updateEvaluationsForContext() {failure without a rejection}`() {
        // Given
        val testedManager = createManager()
        whenever(mockAssignmentsReader.readPrecomputedFlags(any(), any(), isA<Diagnostics>())) doReturn null

        // When
        testedManager.updateEvaluationsForContext(fakeContext)

        // Then
        verify(mockFlagsRepository, never()).excludeFromReuse()
    }

    // endregion

    private fun createManager(
        refetchAfterMs: Long = REFETCH_AFTER_MS,
        initializationTimeoutMs: Long? = null,
        initializationTimeoutScheduler: InitializationTimeoutScheduler = InitializationTimeoutScheduler { _, _ -> {} },
        experimentationOptOut: ExperimentationOptOut = ExperimentationOptOut()
    ) = EvaluationsManager(
        sdkCore = mockSdkCore,
        executorService = mockExecutorService,
        internalLogger = mockInternalLogger,
        flagsRepository = mockFlagsRepository,
        assignmentsReader = mockAssignmentsReader,
        precomputeMapper = mockPrecomputeMapper,
        flagStateManager = mockFlagsStateManager,
        initializationTimeoutMs = initializationTimeoutMs,
        initializationTimeoutScheduler = initializationTimeoutScheduler,
        experimentationOptOut = experimentationOptOut,
        refetchAfterMs = refetchAfterMs
    )

    private fun verifyRequests(count: Int) {
        verify(mockAssignmentsReader, times(count)).readPrecomputedFlags(any(), any(), isA<Diagnostics>())
        verify(mockAssignmentsReader, never()).readPrecomputedFlags(any(), any(), isA<Diagnostics>(), any())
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
    }
}
