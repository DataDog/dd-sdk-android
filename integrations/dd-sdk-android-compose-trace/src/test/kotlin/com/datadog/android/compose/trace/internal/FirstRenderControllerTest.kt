/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import com.datadog.android.api.InternalLogger
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.RumMonitor
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.operations.FailureReason
import com.datadog.android.trace.api.span.DatadogSpan
import com.datadog.android.trace.api.span.DatadogSpanBuilder
import com.datadog.android.trace.api.span.DatadogSpanContext
import com.datadog.android.trace.api.trace.DatadogTraceId
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.android.utils.verifyLog
import com.datadog.tools.unit.forge.BaseConfigurator
import fr.xgouchet.elmyr.Forge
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
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalRumApi::class)
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(BaseConfigurator::class)
internal class FirstRenderControllerTest {

    @Mock
    lateinit var mockRumMonitor: RumMonitor

    @Mock
    lateinit var mockTracer: DatadogTracer

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockTimeProvider: TimeProvider

    @StringForgery
    lateinit var fakeScreenName: String

    @StringForgery(regex = "[0-9a-f]{32}")
    lateinit var fakeTraceIdHex: String

    @LongForgery(min = 1L)
    var fakeSpanId: Long = 0L

    @LongForgery(min = 1_000_000_000L, max = 2_000_000_000L)
    var fakeAnchorTimeMs: Long = 0L

    @LongForgery(min = 1_000_000_000L, max = 500_000_000_000L)
    var fakeAnchorNs: Long = 0L

    private lateinit var fakeOperationKey: String
    private val createdSpans = mutableListOf<CapturedSpan>()
    private lateinit var testedController: FirstRenderController

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeOperationKey = forge.getForgery<UUID>().toString()
        createdSpans.clear()

        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()) doReturn fakeAnchorNs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeAnchorTimeMs
        whenever(mockTracer.buildSpan(any())) doAnswer { invocation ->
            val operationName = invocation.getArgument<String>(0)
            createSpanBuilderMock(operationName)
        }

        testedController = FirstRenderController(
            rum = mockRumMonitor,
            tracer = mockTracer,
            internalLogger = mockInternalLogger,
            screenName = fakeScreenName,
            timeProvider = mockTimeProvider,
            operationKey = fakeOperationKey
        )
    }

    @Test
    fun `M not start operation W init before commit`() {
        // Then
        verifyNoInteractions(mockRumMonitor)
    }

    @Test
    fun `M start firstRendered operation once with creation timestamp W onCommit()`(
        @LongForgery(min = 1L, max = 60_000L) fakeElapsedBeforeCommitMs: Long
    ) {
        // Given: clock advances between controller creation and composition commit
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn (fakeAnchorTimeMs + fakeElapsedBeforeCommitMs)

        // When
        testedController.onCommit()
        testedController.onCommit()

        // Then
        verify(mockRumMonitor).startOperation(
            name = FirstRenderController.OPERATION_NAME,
            operationKey = fakeOperationKey,
            attributes = mapOf(RumAttributes.INTERNAL_TIMESTAMP to fakeAnchorTimeMs)
        )
    }

    @Test
    fun `M abandon operation W onDispose() before first draw`() {
        // Given
        testedController.onCommit()

        // When
        testedController.onDispose()
        testedController.onDispose()
        testedController.onFirstRenderComplete(fakeAnchorNs + 5_000_000L)

        // Then
        verify(mockRumMonitor).startOperation(
            name = FirstRenderController.OPERATION_NAME,
            operationKey = fakeOperationKey,
            attributes = mapOf(RumAttributes.INTERNAL_TIMESTAMP to fakeAnchorTimeMs)
        )
        verify(mockRumMonitor).failOperation(
            name = FirstRenderController.OPERATION_NAME,
            operationKey = fakeOperationKey,
            failureReason = FailureReason.ABANDONED
        )
        verify(mockRumMonitor, never()).succeedOperation(any(), anyOrNull(), any())
        verifyNoInteractions(mockTracer)
    }

    @Test
    fun `M do nothing W onDispose() before onCommit()`() {
        // When
        testedController.onDispose()

        // Then
        verifyNoInteractions(mockRumMonitor)
    }

    @Test
    fun `M delegate to TimeProvider W nowNs()`(
        @LongForgery(min = 1L) fakeNowNs: Long
    ) {
        // Given
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()) doReturn fakeNowNs

        // When / Then
        assertThat(testedController.nowNs()).isEqualTo(fakeNowNs)
    }

    @Test
    fun `M emit full span tree and linked RUM resource W onFirstRenderComplete()`(
        @StringForgery fakeTagA: String,
        @StringForgery fakeTagB: String
    ) {
        // Given
        val compAStartNs = fakeAnchorNs + 1_000_000L
        val compAEndNs = fakeAnchorNs + 4_000_000L
        val compBStartNs = fakeAnchorNs + 2_000_000L
        val compBEndNs = fakeAnchorNs + 6_000_000L
        val renderAStartNs = fakeAnchorNs + 7_000_000L
        val renderAEndNs = fakeAnchorNs + 10_000_000L
        val renderBStartNs = fakeAnchorNs + 8_000_000L
        val renderBEndNs = fakeAnchorNs + 12_000_000L
        val firstDrawEndNs = fakeAnchorNs + 15_000_000L

        testedController.recordComposition(fakeTagA, compAStartNs, compAEndNs)
        testedController.recordComposition(fakeTagB, compBStartNs, compBEndNs)
        testedController.onCommit()
        testedController.recordRender(fakeTagA, renderAStartNs, renderAEndNs)
        testedController.recordRender(fakeTagB, renderBStartNs, renderBEndNs)

        // When
        testedController.onFirstRenderComplete(firstDrawEndNs)
        testedController.onDispose()

        // Then
        verify(mockRumMonitor).startOperation(
            name = FirstRenderController.OPERATION_NAME,
            operationKey = fakeOperationKey,
            attributes = mapOf(RumAttributes.INTERNAL_TIMESTAMP to fakeAnchorTimeMs)
        )
        verify(mockRumMonitor).succeedOperation(
            FirstRenderController.OPERATION_NAME,
            fakeOperationKey
        )
        verify(mockRumMonitor, never()).failOperation(any(), anyOrNull(), any(), any())

        assertThat(createdSpans).hasSize(7)

        val root = createdSpans[0]
        assertThat(root.operationName).isEqualTo(FirstRenderController.OP_LOAD)
        assertThat(root.resourceName).isEqualTo(FirstRenderController.RESOURCE_NAME)
        assertThat(root.parentSpan).isNull()
        assertThat(root.startMicros).isEqualTo(expectedMicros(compAStartNs))
        assertThat(root.finishMicros).isEqualTo(expectedMicros(firstDrawEndNs))

        val compositionPhase = createdSpans[1]
        assertThat(compositionPhase.operationName).isEqualTo(FirstRenderController.OP_COMPOSITION)
        assertThat(compositionPhase.resourceName).isEqualTo(FirstRenderController.COMPOSITION_RESOURCE)
        assertThat(compositionPhase.parentSpan).isSameAs(root.span)
        assertThat(compositionPhase.startMicros).isEqualTo(expectedMicros(compAStartNs))
        assertThat(compositionPhase.finishMicros).isEqualTo(expectedMicros(compBEndNs))

        val compSpanA = createdSpans[2]
        assertThat(compSpanA.operationName).isEqualTo(FirstRenderController.OP_COMPOSE)
        assertThat(compSpanA.resourceName).isEqualTo(fakeTagA)
        assertThat(compSpanA.parentSpan).isSameAs(compositionPhase.span)
        assertThat(compSpanA.startMicros).isEqualTo(expectedMicros(compAStartNs))
        assertThat(compSpanA.finishMicros).isEqualTo(expectedMicros(compAEndNs))
        assertThat(compSpanA.tags).containsEntry(FirstRenderController.TAG_PERMANENT_ID, "compose:$fakeTagA")

        val compSpanB = createdSpans[3]
        assertThat(compSpanB.operationName).isEqualTo(FirstRenderController.OP_COMPOSE)
        assertThat(compSpanB.resourceName).isEqualTo(fakeTagB)
        assertThat(compSpanB.parentSpan).isSameAs(compositionPhase.span)
        assertThat(compSpanB.startMicros).isEqualTo(expectedMicros(compBStartNs))
        assertThat(compSpanB.finishMicros).isEqualTo(expectedMicros(compBEndNs))
        assertThat(compSpanB.tags).containsEntry(FirstRenderController.TAG_PERMANENT_ID, "compose:$fakeTagB")

        val renderingPhase = createdSpans[4]
        assertThat(renderingPhase.operationName).isEqualTo(FirstRenderController.OP_RENDERING)
        assertThat(renderingPhase.resourceName).isEqualTo(FirstRenderController.RENDERING_RESOURCE)
        assertThat(renderingPhase.parentSpan).isSameAs(root.span)
        assertThat(renderingPhase.startMicros).isEqualTo(expectedMicros(renderAStartNs))
        assertThat(renderingPhase.finishMicros).isEqualTo(expectedMicros(renderBEndNs))

        val renderSpanA = createdSpans[5]
        assertThat(renderSpanA.operationName).isEqualTo(FirstRenderController.OP_RENDER)
        assertThat(renderSpanA.resourceName).isEqualTo(fakeTagA)
        assertThat(renderSpanA.parentSpan).isSameAs(renderingPhase.span)
        assertThat(renderSpanA.startMicros).isEqualTo(expectedMicros(renderAStartNs))
        assertThat(renderSpanA.finishMicros).isEqualTo(expectedMicros(renderAEndNs))
        assertThat(renderSpanA.tags).containsEntry(FirstRenderController.TAG_PERMANENT_ID, "compose:$fakeTagA")

        val renderSpanB = createdSpans[6]
        assertThat(renderSpanB.operationName).isEqualTo(FirstRenderController.OP_RENDER)
        assertThat(renderSpanB.resourceName).isEqualTo(fakeTagB)
        assertThat(renderSpanB.parentSpan).isSameAs(renderingPhase.span)
        assertThat(renderSpanB.startMicros).isEqualTo(expectedMicros(renderBStartNs))
        assertThat(renderSpanB.finishMicros).isEqualTo(expectedMicros(renderBEndNs))
        assertThat(renderSpanB.tags).containsEntry(FirstRenderController.TAG_PERMANENT_ID, "compose:$fakeTagB")

        verify(mockRumMonitor).startResource(
            key = FirstRenderController.RESOURCE_NAME,
            method = RumResourceMethod.GET,
            url = FirstRenderController.RESOURCE_NAME,
            attributes = mapOf(
                RumAttributes.INTERNAL_TIMESTAMP to expectedMicros(compAStartNs) / MICROS_PER_MILLI
            )
        )
        verify(mockRumMonitor).stopResource(
            key = FirstRenderController.RESOURCE_NAME,
            statusCode = FirstRenderController.RESOURCE_STATUS_CODE_OK,
            size = null,
            kind = RumResourceKind.NATIVE,
            attributes = mapOf(
                RumAttributes.TRACE_ID to fakeTraceIdHex,
                RumAttributes.SPAN_ID to fakeSpanId.toString(),
                RumAttributes.RULE_PSR to FirstRenderController.RESOURCE_TRACE_SAMPLE_RATE
            )
        )

        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            FirstRenderController.RESOURCE_EMITTED_LOG_MESSAGE.format(
                Locale.US,
                FirstRenderController.RESOURCE_NAME,
                fakeTraceIdHex,
                fakeSpanId.toString()
            ),
            mode = times(2)
        )
        mockInternalLogger.verifyLog(
            InternalLogger.Level.DEBUG,
            InternalLogger.Target.MAINTAINER,
            FirstRenderController.FIRST_RENDER_COMPLETE_LOG_MESSAGE.format(
                Locale.US,
                fakeScreenName,
                (firstDrawEndNs - compAStartNs) / NANOS_PER_MILLI,
                2,
                2
            ),
            mode = times(2)
        )
    }

    @Test
    fun `M omit rendering phase W onFirstRenderComplete() { composition intervals only }`(
        @StringForgery fakeTag: String
    ) {
        // Given
        val startNs = fakeAnchorNs + 1_000_000L
        val endNs = fakeAnchorNs + 5_000_000L
        testedController.onCommit()
        testedController.recordComposition(fakeTag, startNs, endNs)

        // When
        testedController.onFirstRenderComplete(endNs)

        // Then
        assertThat(createdSpans.map { it.operationName }).containsExactly(
            FirstRenderController.OP_LOAD,
            FirstRenderController.OP_COMPOSITION,
            FirstRenderController.OP_COMPOSE
        )
    }

    @Test
    fun `M omit composition phase W onFirstRenderComplete() { render intervals only }`(
        @StringForgery fakeTag: String
    ) {
        // Given
        val startNs = fakeAnchorNs + 1_000_000L
        val endNs = fakeAnchorNs + 5_000_000L
        testedController.onCommit()
        testedController.recordRender(fakeTag, startNs, endNs)

        // When
        testedController.onFirstRenderComplete(endNs)

        // Then
        assertThat(createdSpans.map { it.operationName }).containsExactly(
            FirstRenderController.OP_LOAD,
            FirstRenderController.OP_RENDERING,
            FirstRenderController.OP_RENDER
        )
    }

    @Test
    fun `M succeed operation and log warning without spans W onFirstRenderComplete() { no intervals }`() {
        // Given
        testedController.onCommit()

        // When
        testedController.onFirstRenderComplete(fakeAnchorNs + 5_000_000L)

        // Then
        verify(mockRumMonitor).succeedOperation(
            FirstRenderController.OPERATION_NAME,
            fakeOperationKey
        )
        verify(mockRumMonitor, never()).startResource(any(), any(), any(), any())
        verify(mockRumMonitor, never()).stopResource(any(), anyOrNull(), anyOrNull(), any(), any())
        verifyNoInteractions(mockTracer)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.USER,
            FirstRenderController.EMPTY_SCREEN_WARNING_MESSAGE.format(Locale.US, fakeScreenName)
        )
    }

    @Test
    fun `M ignore subsequent recordings and completions W onFirstRenderComplete() twice`(
        @StringForgery fakeTag: String,
        @StringForgery fakeLateTag: String
    ) {
        // Given
        val startNs = fakeAnchorNs + 1_000_000L
        val endNs = fakeAnchorNs + 5_000_000L
        testedController.onCommit()
        testedController.recordComposition(fakeTag, startNs, endNs)

        // When
        testedController.onFirstRenderComplete(endNs)
        testedController.recordComposition(fakeLateTag, endNs + 1_000_000L, endNs + 2_000_000L)
        testedController.recordRender(fakeLateTag, endNs + 2_000_000L, endNs + 3_000_000L)
        testedController.onFirstRenderComplete(endNs + 4_000_000L)

        // Then
        verify(mockRumMonitor).succeedOperation(
            FirstRenderController.OPERATION_NAME,
            fakeOperationKey
        )
        verify(mockRumMonitor).startResource(any(), any(), any(), any())
        verify(mockRumMonitor).stopResource(any(), anyOrNull(), anyOrNull(), any(), any())
        assertThat(createdSpans.map { it.resourceName }).doesNotContain(fakeLateTag)
    }

    private fun expectedMicros(nanoTimeNs: Long): Long =
        fakeAnchorTimeMs * MICROS_PER_MILLI + (nanoTimeNs - fakeAnchorNs) / NANOS_PER_MICRO

    private fun createSpanBuilderMock(operationName: String): DatadogSpanBuilder {
        val mockTraceId = mock<DatadogTraceId> {
            on { toHexString() } doReturn fakeTraceIdHex
        }
        val mockSpanContext = mock<DatadogSpanContext> {
            on { traceId } doReturn mockTraceId
            on { spanId } doReturn fakeSpanId
        }
        val captured = CapturedSpan(
            operationName = operationName,
            span = mock<DatadogSpan> {
                on { context() } doReturn mockSpanContext
            }
        )
        whenever(captured.span.finish(any())) doAnswer { invocation ->
            captured.finishMicros = invocation.getArgument(0)
            Unit
        }

        val builder = mock<DatadogSpanBuilder>()
        whenever(builder.withResourceName(anyOrNull())) doAnswer { invocation ->
            captured.resourceName = invocation.getArgument(0)
            builder
        }
        whenever(builder.withParentSpan(anyOrNull())) doAnswer { invocation ->
            captured.parentSpan = invocation.getArgument(0)
            builder
        }
        whenever(builder.withStartTimestamp(any())) doAnswer { invocation ->
            captured.startMicros = invocation.getArgument(0)
            builder
        }
        whenever(builder.withTag(any(), anyOrNull<Any>())) doAnswer { invocation ->
            captured.tags[invocation.getArgument(0)] = invocation.getArgument(1)
            builder
        }
        whenever(builder.start()) doAnswer {
            createdSpans.add(captured)
            captured.span
        }
        return builder
    }

    private class CapturedSpan(
        val operationName: String,
        val span: DatadogSpan,
        var resourceName: String? = null,
        var parentSpan: DatadogSpan? = null,
        var startMicros: Long? = null,
        var finishMicros: Long? = null,
        val tags: MutableMap<String, Any?> = mutableMapOf()
    )

    companion object {
        private const val MICROS_PER_MILLI = 1_000L
        private const val NANOS_PER_MICRO = 1_000L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
