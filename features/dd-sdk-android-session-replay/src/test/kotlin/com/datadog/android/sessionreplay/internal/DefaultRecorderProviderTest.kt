/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal

import android.app.Application
import android.content.res.Resources
import android.graphics.drawable.Drawable
import android.util.DisplayMetrics
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.internal.sessionreplay.composition.CapturedWireframe
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.ImagePrivacy
import com.datadog.android.sessionreplay.SessionReplayInternalCallback
import com.datadog.android.sessionreplay.TextAndInputPrivacy
import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.internal.composition.AndroidCapturedSnapshotProducer
import com.datadog.android.sessionreplay.internal.composition.AndroidWindowTraversal
import com.datadog.android.sessionreplay.internal.composition.CaptureGenerationContext
import com.datadog.android.sessionreplay.internal.composition.CompositionPipelineFactory
import com.datadog.android.sessionreplay.internal.composition.DefaultCapturedIdentityFactory
import com.datadog.android.sessionreplay.internal.composition.WindowWalkResult
import com.datadog.android.sessionreplay.internal.composition.buildWindow
import com.datadog.android.sessionreplay.internal.embedded.EmbeddedContentSlotRegistry
import com.datadog.android.sessionreplay.internal.recorder.Recorder
import com.datadog.android.sessionreplay.internal.recorder.SessionReplayRecorder
import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.RecordWriter
import com.datadog.android.sessionreplay.internal.storage.ResourcesWriter
import com.datadog.android.sessionreplay.internal.utils.RumContextProvider
import com.datadog.android.sessionreplay.utils.DefaultColorStringFormatter
import com.datadog.android.sessionreplay.utils.DrawableToColorMapper
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.mockito.Mock
import org.mockito.Mockito.mockConstruction
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class DefaultRecorderProviderTest {

    @Mock
    lateinit var mockSdkCore: FeatureSdkCore

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Mock
    lateinit var mockApplication: Application

    private var compositionPipelineConstructions = 0

    @BeforeEach
    fun `set up`(
        @StringForgery fakePackageName: String
    ) {
        whenever(mockSdkCore.internalLogger).thenReturn(mockInternalLogger)
        whenever(mockSdkCore.timeProvider).thenReturn(mock())
        whenever(mockSdkCore.createSingleThreadExecutorService(any())).thenReturn(mock())
        whenever(mockSdkCore.createScheduledExecutorService(any())).thenReturn(mock())
        whenever(mockApplication.packageName).thenReturn(fakePackageName)
        compositionPipelineConstructions = 0
    }

    @Test
    fun `M share one scheduled executor W provideSessionReplayRecorder { composition pipeline }`() {
        // Given
        val sdkCore = mock<FeatureSdkCore>()
        whenever(sdkCore.timeProvider).thenReturn(mock())
        whenever(sdkCore.internalLogger).thenReturn(mock())
        whenever(sdkCore.createSingleThreadExecutorService(any())).thenReturn(mock())
        whenever(sdkCore.createScheduledExecutorService(any())).thenReturn(mock())
        val provider = DefaultRecorderProvider(
            sdkCore = sdkCore,
            textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
            imagePrivacy = ImagePrivacy.MASK_ALL,
            touchPrivacyManager = mock<TouchPrivacyManager>(),
            customMappers = emptyList(),
            customOptionSelectorDetectors = emptyList(),
            customDrawableMappers = emptyList(),
            dynamicOptimizationEnabled = false,
            adaptiveCaptureSchedulingEnabled = false,
            internalCallback = mock<SessionReplayInternalCallback>(),
            heatmapsEnabled = false,
            compositionTreeRecordingEnabled = true
        )

        // When
        provider.provideSessionReplayRecorder(
            resourceDataStoreManager = mock<ResourceDataStoreManager>(),
            resourceWriter = mock<ResourcesWriter>(),
            recordWriter = mock<RecordWriter>(),
            rumContextProvider = mock<RumContextProvider>(),
            application = mock<Application>(),
            embeddedContentSlotRegistry = mock<EmbeddedContentSlotRegistry>()
        )

        // Then - a second, unshared scheduler would mean a second permanent background thread with
        // no shutdown hook of its own (see PixelFallbackSnapshotProcessor's KDoc)
        verify(sdkCore, times(1)).createScheduledExecutorService(any())
    }

    @Test
    fun `M create only legacy recorder W provideSessionReplayRecorder { flag disabled }`() {
        // Given
        val testedProvider = createProvider(
            heatmapsEnabled = false,
            compositionTreeRecordingEnabled = false
        )

        // When
        val result = testedProvider.provideRecorder()

        // Then
        assertThat(result).isInstanceOf(SessionReplayRecorder::class.java)
        assertThat(compositionPipelineConstructions).isZero()
    }

    @Test
    fun `M create only composition recorder W provideSessionReplayRecorder { flag enabled }`() {
        // Given
        val mockCompositionRecorder = mock<Recorder>()
        val testedProvider = createProvider(
            heatmapsEnabled = false,
            compositionTreeRecordingEnabled = true,
            compositionRecorder = mockCompositionRecorder
        )

        // When
        val result = testedProvider.provideRecorder()

        // Then
        assertThat(result).isSameAs(mockCompositionRecorder)
        assertThat(compositionPipelineConstructions).isEqualTo(1)
    }

    @Test
    fun `M pass the recording collaborators to the factory W provideSessionReplayRecorder { flag enabled }`() {
        // Given
        val mockRecordWriter = mock<RecordWriter>()
        val mockRumContextProvider = mock<RumContextProvider>()
        var factoryArguments: Triple<RecordWriter, RumContextProvider, Application>? = null
        val testedProvider = createProvider(
            heatmapsEnabled = false,
            compositionTreeRecordingEnabled = true,
            compositionPipelineFactory = { _, _, recordWriter, rumContextProvider, application, _, _ ->
                factoryArguments = Triple(recordWriter, rumContextProvider, application)
                mock()
            }
        )

        // When
        testedProvider.provideRecorder(
            recordWriter = mockRecordWriter,
            rumContextProvider = mockRumContextProvider
        )

        // Then
        assertThat(factoryArguments)
            .isEqualTo(Triple(mockRecordWriter, mockRumContextProvider, mockApplication))
    }

    @ParameterizedTest
    @CsvSource(
        "false, 0",
        "true, 0",
        "false, 1",
        "true, 1",
        "false, 128",
        "true, 128",
        "false, 255",
        "true, 255"
    )
    fun `M capture custom drawable backgrounds W provideSessionReplayRecorder { composition enabled }`(
        fakeTextView: Boolean,
        fakeAlpha: Int,
        @IntForgery fakeRgb: Int,
        @StringForgery fakeViewId: String
    ) {
        // Given: exercise transparent, minimally visible, translucent, and opaque custom colors.
        val fakeColor = (fakeRgb and 0x00ffffff) or (fakeAlpha shl 24)
        // Only the configured extension understands this drawable.
        val fakeDrawable: Drawable = mock()
        val mockDrawableMapper: DrawableToColorMapper = mock()
        whenever(mockDrawableMapper.mapDrawableToColor(fakeDrawable, mockInternalLogger)).thenReturn(fakeColor)
        val mockView: View = if (fakeTextView) mock<TextView>() else mock<ViewGroup>()
        if (mockView is TextView) whenever(mockView.compoundDrawables).thenReturn(arrayOfNulls(4))
        val stubResources: Resources = mock()
        whenever(stubResources.displayMetrics).thenReturn(DisplayMetrics().apply { density = 1f })
        whenever(mockView.resources).thenReturn(stubResources)
        whenever(mockView.isShown).thenReturn(true)
        whenever(mockView.width).thenReturn(100)
        whenever(mockView.height).thenReturn(100)
        whenever(mockView.background).thenReturn(fakeDrawable)
        val traversals = mutableListOf<AndroidWindowTraversal>()

        // Keep the provider and factory wiring real, then exercise the traversal they give the producer.
        mockConstruction(AndroidCapturedSnapshotProducer::class.java) { _, context ->
            traversals += context.arguments().filterIsInstance<AndroidWindowTraversal>().single()
        }.use {
            val testedProvider = DefaultRecorderProvider(
                sdkCore = mockSdkCore,
                textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
                imagePrivacy = ImagePrivacy.MASK_ALL,
                touchPrivacyManager = mock(),
                customMappers = emptyList(),
                customOptionSelectorDetectors = emptyList(),
                customDrawableMappers = listOf(mockDrawableMapper),
                dynamicOptimizationEnabled = false,
                adaptiveCaptureSchedulingEnabled = false,
                internalCallback = mock(),
                heatmapsEnabled = false,
                compositionTreeRecordingEnabled = true
            )
            val fakeIdentityFactory = DefaultCapturedIdentityFactory(RumViewIdentityScope(fakeViewId))
            val fakeContext = CaptureGenerationContext(1L, 0L, Long.MAX_VALUE, { 0L })

            // When
            testedProvider.provideRecorder()
            val result = traversals.single().traverseWindow(
                mockView,
                fakeIdentityFactory.window("window"),
                fakeIdentityFactory,
                fakeContext
            ).buildWindow(fakeContext)

            // Then: both mappers retain visible custom colors and omit fully transparent backgrounds.
            val snapshot = result as WindowWalkResult.Present
            val backgrounds = snapshot.wireframes.filterIsInstance<CapturedWireframe.Shape>()
            if (fakeAlpha == 0) {
                assertThat(backgrounds).isEmpty()
            } else {
                assertThat(backgrounds).hasSize(1)
                assertThat(backgrounds.single().style?.backgroundColor)
                    .isEqualTo(DefaultColorStringFormatter.formatColorAsHexString(fakeColor))
            }
            verify(mockDrawableMapper, atLeastOnce()).mapDrawableToColor(fakeDrawable, mockInternalLogger)
        }
    }

    @Test
    fun `M not log warning W provideSessionReplayRecorder { heatmaps and composition recording enabled }`() {
        // Given
        val testedProvider = createProvider(
            heatmapsEnabled = true,
            compositionTreeRecordingEnabled = true
        )

        // When
        testedProvider.provideRecorder()

        // Then
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M not log warning W provideSessionReplayRecorder { heatmaps enabled, composition disabled }`() {
        // Given
        val testedProvider = createProvider(
            heatmapsEnabled = true,
            compositionTreeRecordingEnabled = false
        )

        // When
        testedProvider.provideRecorder()

        // Then
        verifyNoInteractions(mockInternalLogger)
    }

    private fun createProvider(
        heatmapsEnabled: Boolean,
        compositionTreeRecordingEnabled: Boolean,
        compositionRecorder: Recorder = mock(),
        compositionPipelineFactory: CompositionPipelineFactory = CompositionPipelineFactory { _, _, _, _, _, _, _ ->
            compositionPipelineConstructions++
            compositionRecorder
        }
    ) = DefaultRecorderProvider(
        sdkCore = mockSdkCore,
        textAndInputPrivacy = TextAndInputPrivacy.MASK_ALL,
        imagePrivacy = ImagePrivacy.MASK_ALL,
        touchPrivacyManager = mock<TouchPrivacyManager>(),
        customMappers = emptyList(),
        customOptionSelectorDetectors = emptyList(),
        customDrawableMappers = emptyList(),
        dynamicOptimizationEnabled = false,
        adaptiveCaptureSchedulingEnabled = false,
        internalCallback = mock<SessionReplayInternalCallback>(),
        heatmapsEnabled = heatmapsEnabled,
        compositionTreeRecordingEnabled = compositionTreeRecordingEnabled,
        compositionPipelineFactory = compositionPipelineFactory
    )

    private fun DefaultRecorderProvider.provideRecorder(
        recordWriter: RecordWriter = mock(),
        rumContextProvider: RumContextProvider = mock()
    ): Recorder = provideSessionReplayRecorder(
        resourceDataStoreManager = mock<ResourceDataStoreManager>(),
        resourceWriter = mock<ResourcesWriter>(),
        recordWriter = recordWriter,
        rumContextProvider = rumContextProvider,
        application = mockApplication,
        embeddedContentSlotRegistry = mock<EmbeddedContentSlotRegistry>()
    )
}
