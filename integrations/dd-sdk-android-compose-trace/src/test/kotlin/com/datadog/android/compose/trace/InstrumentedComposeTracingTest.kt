/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.getOrNull
import com.datadog.android.api.InternalLogger
import com.datadog.android.compose.trace.internal.DatadogComposeTagPropertyKey
import com.datadog.android.compose.trace.internal.FirstRenderController
import com.datadog.android.compose.trace.internal.LocalDatadogFirstRender
import com.datadog.android.internal.compose.ComposeTag
import com.datadog.android.internal.time.TimeProvider
import com.datadog.android.rum.RumMonitor
import com.datadog.android.trace.ExperimentalTraceApi
import com.datadog.android.trace.api.span.DatadogSpan
import com.datadog.android.trace.api.span.DatadogSpanBuilder
import com.datadog.android.trace.api.span.DatadogSpanContext
import com.datadog.android.trace.api.trace.DatadogTraceId
import com.datadog.android.trace.api.tracer.DatadogTracer
import com.datadog.tools.unit.forge.BaseConfigurator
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
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import kotlin.coroutines.EmptyCoroutineContext

@OptIn(ExperimentalTraceApi::class)
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(BaseConfigurator::class)
internal class InstrumentedComposeTracingTest {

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

    private val createdSpans = mutableListOf<CapturedSpan>()
    private lateinit var controller: FirstRenderController

    @BeforeEach
    fun `set up`() {
        createdSpans.clear()
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()) doReturn fakeAnchorNs
        whenever(mockTimeProvider.getDeviceTimestampMillis()) doReturn fakeAnchorTimeMs
        whenever(mockTracer.buildSpan(any())) doAnswer { invocation ->
            createSpanBuilderMock(invocation.getArgument(0))
        }

        controller = FirstRenderController(
            rum = mockRumMonitor,
            tracer = mockTracer,
            internalLogger = mockInternalLogger,
            screenName = fakeScreenName,
            timeProvider = mockTimeProvider
        )
    }

    @Test
    fun `M record composition span W compositionStart and compositionEnd inside root`(
        @StringForgery fakeTag: String
    ) {
        // Given
        val compStartNs = fakeAnchorNs + 1_000_000L
        val compEndNs = fakeAnchorNs + 4_000_000L
        val firstDrawEndNs = fakeAnchorNs + 6_000_000L
        var capturedStartNs = -1L
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(compStartNs, compEndNs)

        // When
        compose {
            CompositionLocalProvider(LocalDatadogFirstRender provides controller) {
                capturedStartNs = instrumentedDatadogTraceCompositionStart()
                instrumentedDatadogTraceCompositionEnd(fakeTag, capturedStartNs)
            }
        }
        controller.onFirstRenderComplete(firstDrawEndNs)

        // Then
        assertThat(capturedStartNs).isEqualTo(compStartNs)
        val composeSpan = createdSpans.single { it.operationName == FirstRenderController.OP_COMPOSE }
        assertThat(composeSpan.resourceName).isEqualTo(fakeTag)
        assertThat(composeSpan.startMicros).isEqualTo(expectedMicros(compStartNs))
        assertThat(composeSpan.finishMicros).isEqualTo(expectedMicros(compEndNs))
        assertThat(composeSpan.tags).containsEntry(
            FirstRenderController.TAG_PERMANENT_ID,
            ComposeTag.permanentId(fakeTag)
        )
    }

    @Test
    fun `M return zero and no-op W compositionStart and compositionEnd outside root`(
        @StringForgery fakeTag: String
    ) {
        // Given
        var capturedStartNs = -1L

        // When
        compose {
            capturedStartNs = instrumentedDatadogTraceCompositionStart()
            instrumentedDatadogTraceCompositionEnd(fakeTag, capturedStartNs)
            instrumentedDatadogTraceCompositionEnd(fakeTag, fakeAnchorNs + 1_000_000L)
        }

        // Then
        assertThat(capturedStartNs).isZero()
        verifyNoInteractions(mockTracer)
    }

    @Test
    fun `M no-op W compositionEnd called with zero startNs`(
        @StringForgery fakeTag: String
    ) {
        // When
        compose {
            CompositionLocalProvider(LocalDatadogFirstRender provides controller) {
                instrumentedDatadogTraceCompositionEnd(fakeTag, 0L)
            }
        }
        controller.onFirstRenderComplete(fakeAnchorNs + 5_000_000L)

        // Then
        assertThat(createdSpans).isEmpty()
        verifyNoInteractions(mockTracer)
    }

    @Test
    fun `M record composition span W nanoTime readings are negative`(
        @StringForgery fakeTag: String
    ) {
        // Given
        val negativeAnchorNs = -20_000_000L
        val compStartNs = -15_000_000L
        val compEndNs = -10_000_000L
        val firstDrawEndNs = -5_000_000L
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos())
            .thenReturn(negativeAnchorNs, compStartNs, compEndNs)
        val negativeClockController = FirstRenderController(
            rum = mockRumMonitor,
            tracer = mockTracer,
            internalLogger = mockInternalLogger,
            screenName = fakeScreenName,
            timeProvider = mockTimeProvider
        )
        var capturedStartNs = 0L

        // When
        compose {
            CompositionLocalProvider(LocalDatadogFirstRender provides negativeClockController) {
                capturedStartNs = instrumentedDatadogTraceCompositionStart()
                instrumentedDatadogTraceCompositionEnd(fakeTag, capturedStartNs)
            }
        }
        negativeClockController.onFirstRenderComplete(firstDrawEndNs)

        // Then
        assertThat(capturedStartNs).isEqualTo(compStartNs)
        val composeSpan = createdSpans.single { it.operationName == FirstRenderController.OP_COMPOSE }
        assertThat(composeSpan.resourceName).isEqualTo(fakeTag)
        assertThat(composeSpan.startMicros).isEqualTo(
            fakeAnchorTimeMs * MICROS_PER_MILLI + (compStartNs - negativeAnchorNs) / NANOS_PER_MICRO
        )
        assertThat(composeSpan.finishMicros).isEqualTo(
            fakeAnchorTimeMs * MICROS_PER_MILLI + (compEndNs - negativeAnchorNs) / NANOS_PER_MICRO
        )
    }

    @Test
    fun `M record first draw once and attach tag semantics without background W instrumentedDatadogTraceRender()`(
        @StringForgery fakeTag: String
    ) {
        // Given
        val renderStartNs = fakeAnchorNs + 2_000_000L
        val renderEndNs = fakeAnchorNs + 5_000_000L
        val firstDrawEndNs = fakeAnchorNs + 7_000_000L
        whenever(mockTimeProvider.getDeviceElapsedTimeNanos()).thenReturn(renderStartNs, renderEndNs)
        var capturedModifier: Modifier = Modifier

        // When
        compose {
            CompositionLocalProvider(LocalDatadogFirstRender provides controller) {
                capturedModifier = Modifier.instrumentedDatadogTraceRender(fakeTag)
            }
        }
        val elements = collectElements(capturedModifier)
        val semanticsModifier = elements.filterIsInstance<SemanticsModifier>().single()
        val drawNode = extractLastDrawModifierNode(elements)
        val mockDrawScope = mock<ContentDrawScope>()

        with(drawNode) {
            mockDrawScope.draw()
            mockDrawScope.draw()
        }
        controller.onFirstRenderComplete(firstDrawEndNs)

        // Then: tag semantics are attached and no synthetic BackgroundElement is injected
        assertThat(semanticsModifier.semanticsConfiguration.getOrNull(DatadogComposeTagPropertyKey))
            .isEqualTo(fakeTag)
        assertThat(
            elements.any { it::class.java.simpleName == "BackgroundElement" }
        ).isFalse()

        // Then: drawContent ran on both draws, but only the first draw was recorded
        verify(mockDrawScope, times(2)).drawContent()
        val renderSpans = createdSpans.filter { it.operationName == FirstRenderController.OP_RENDER }
        assertThat(renderSpans).hasSize(1)
        val renderSpan = renderSpans.single()
        assertThat(renderSpan.resourceName).isEqualTo(fakeTag)
        assertThat(renderSpan.startMicros).isEqualTo(expectedMicros(renderStartNs))
        assertThat(renderSpan.finishMicros).isEqualTo(expectedMicros(renderEndNs))
        assertThat(renderSpan.tags).containsEntry(
            FirstRenderController.TAG_PERMANENT_ID,
            ComposeTag.permanentId(fakeTag)
        )
    }

    @Test
    fun `M draw content and attach tag semantics without recording W instrumentedDatadogTraceRender() { no root }`(
        @StringForgery fakeTag: String
    ) {
        // Given
        var capturedModifier: Modifier = Modifier

        // When
        compose {
            capturedModifier = Modifier.instrumentedDatadogTraceRender(fakeTag)
        }
        val elements = collectElements(capturedModifier)
        val semanticsModifier = elements.filterIsInstance<SemanticsModifier>().single()
        val drawNode = extractLastDrawModifierNode(elements)
        val mockDrawScope = mock<ContentDrawScope>()

        with(drawNode) {
            mockDrawScope.draw()
        }

        // Then
        assertThat(semanticsModifier.semanticsConfiguration.getOrNull(DatadogComposeTagPropertyKey))
            .isEqualTo(fakeTag)
        assertThat(
            elements.any { it::class.java.simpleName == "BackgroundElement" }
        ).isFalse()
        verify(mockDrawScope).drawContent()
        verifyNoInteractions(mockTracer)
    }

    private fun compose(content: @Composable () -> Unit) {
        val recomposer = Recomposer(EmptyCoroutineContext)
        val composition = Composition(NoOpApplier(), recomposer)
        try {
            composition.setContent(content)
        } finally {
            composition.dispose()
            recomposer.cancel()
        }
    }

    private fun collectElements(modifier: Modifier): List<Modifier.Element> {
        val result = mutableListOf<Modifier.Element>()
        modifier.foldIn(Unit) { _, element ->
            result.add(element)
        }
        return result
    }

    private fun extractLastDrawModifierNode(elements: List<Modifier.Element>): DrawModifierNode {
        return elements
            .filterIsInstance<ModifierNodeElement<*>>()
            .map { it.create() }
            .filterIsInstance<DrawModifierNode>()
            .last()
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
        whenever(builder.withParentSpan(anyOrNull())) doReturn builder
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

    private class NoOpApplier : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    private class CapturedSpan(
        val operationName: String,
        val span: DatadogSpan,
        var resourceName: String? = null,
        var startMicros: Long? = null,
        var finishMicros: Long? = null,
        val tags: MutableMap<String, Any?> = mutableMapOf()
    )

    companion object {
        private const val MICROS_PER_MILLI = 1_000L
        private const val NANOS_PER_MICRO = 1_000L
    }
}
