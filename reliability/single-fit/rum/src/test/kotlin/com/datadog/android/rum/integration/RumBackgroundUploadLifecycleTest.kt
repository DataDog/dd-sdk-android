/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.datadog.android.rum.integration

import android.app.Activity
import android.app.Application
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkManager
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.core.UploadWorker
import com.datadog.android.core.internal.lifecycle.ProcessLifecycleCallback
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum.configuration.VitalsUpdateFrequency
import com.datadog.android.rum.integration.tests.assertj.hasRumEvent
import com.datadog.android.rum.integration.tests.elmyr.RumIntegrationForgeConfigurator
import com.datadog.android.rum.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.MockedStatic
import org.mockito.Mockito
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import com.datadog.android.tests.assertj.StubEventsAssert.Companion.assertThat as assertThatEvents

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(RumIntegrationForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class RumBackgroundUploadLifecycleTest {

    @Mock
    lateinit var mockApplication: Application

    @Mock
    lateinit var mockActivity: Activity

    @Mock
    lateinit var mockHostCallbacks: Application.ActivityLifecycleCallbacks

    @Mock
    lateinit var mockWorkManager: WorkManager

    @Mock
    lateinit var mockOperation: Operation

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @StringForgery
    lateinit var fakeApplicationId: String

    @StringForgery
    lateinit var fakeViewName: String

    private lateinit var stubSdkCore: StubSDKCore
    private lateinit var testedProcessMonitor: ProcessLifecycleMonitor
    private lateinit var testedUploadCallback: ProcessLifecycleCallback
    private lateinit var workManagerMethods: MockedStatic<WorkManager>
    private val registeredCallbacks = mutableListOf<Application.ActivityLifecycleCallbacks>()
    private var fakeWorkManagerInitialized = false
    private var fakeHostUsesWorkManager = true

    @BeforeEach
    fun setUp(forge: Forge) {
        ProcessLifecycleMonitor.clearInstalledMonitor()
        stubSdkCore = StubSDKCore(forge, mockContext = mockApplication)
        val callbacks = registeredCallbacks
        doAnswer {
            callbacks.add(it.getArgument(0))
            Unit
        }
            .whenever(mockApplication).registerActivityLifecycleCallbacks(any())
        doAnswer {
            callbacks.remove(it.getArgument<Application.ActivityLifecycleCallbacks>(0))
            Unit
        }
            .whenever(mockApplication).unregisterActivityLifecycleCallbacks(any())
        workManagerMethods = Mockito.mockStatic(WorkManager::class.java)
        workManagerMethods.`when`<Boolean> { WorkManager.isInitialized() }.thenAnswer { fakeWorkManagerInitialized }
        workManagerMethods.`when`<WorkManager> { WorkManager.getInstance(mockApplication) }.thenAnswer {
            fakeWorkManagerInitialized = true
            mockWorkManager
        }
        whenever(mockWorkManager.enqueueUniqueWork(any(), any(), any<OneTimeWorkRequest>())) doReturn mockOperation
        doAnswer {
            if (fakeHostUsesWorkManager) WorkManager.getInstance(mockApplication)
            Unit
        }.whenever(mockHostCallbacks).onActivityStopped(mockActivity)

        testedProcessMonitor = ProcessLifecycleMonitor.install(mockApplication)
        mockApplication.registerActivityLifecycleCallbacks(mockHostCallbacks)
        // StubSDKCore omits Core's Android lifecycle hook; attach its real upload callback here.
        testedUploadCallback = ProcessLifecycleCallback(mockApplication, stubSdkCore.name, mockInternalLogger)
        testedProcessMonitor.addCallback(testedUploadCallback)
        Rum.enable(
            RumConfiguration.Builder(fakeApplicationId)
                .setSessionSampleRate(100f)
                .useViewTrackingStrategy(null)
                .disableUserInteractionTracking()
                .trackLongTasks(0)
                .trackNonFatalAnrs(false)
                .setVitalsUpdateFrequency(VitalsUpdateFrequency.NEVER)
                .setSlowFramesConfiguration(null)
                .build(),
            stubSdkCore
        )
        doAnswer {
            GlobalRumMonitor.get(stubSdkCore).stopView(mockActivity)
        }.whenever(mockHostCallbacks).onActivityPaused(mockActivity)
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity) }
        dispatchLifecycleEvent { it.onActivityResumed(mockActivity) }
        GlobalRumMonitor.get(stubSdkCore).startView(mockActivity, fakeViewName)
    }

    @AfterEach
    fun tearDown() {
        try {
            if (::stubSdkCore.isInitialized) stubSdkCore.close()
            if (::testedUploadCallback.isInitialized) testedProcessMonitor.removeCallback(testedUploadCallback)
            mockApplication.unregisterActivityLifecycleCallbacks(mockHostCallbacks)
        } finally {
            registeredCallbacks.clear()
            clearInvocations(mockApplication)
            ProcessLifecycleMonitor.clearInstalledMonitor()
            if (::workManagerMethods.isInitialized) workManagerMethods.close()
        }
    }

    @Test
    fun `M schedule RUM background upload W pauseAndStop() {host initializes WorkManager}`() {
        // When
        pauseAndStop()

        // Then
        verifyUploadRequest()
        assertRumViewClosed()
    }

    @Test
    fun `M schedule RUM background upload W pauseAndStop() {WorkManager already initialized}`() {
        // Given
        WorkManager.getInstance(mockApplication)

        // When
        pauseAndStop()

        // Then
        verifyUploadRequest()
        assertRumViewClosed()
    }

    @Test
    fun `M leave WorkManager uninitialized W pauseAndStop() {host does not use WorkManager}`() {
        // Given
        fakeHostUsesWorkManager = false

        // When
        pauseAndStop()

        // Then
        assertThat(WorkManager.isInitialized()).isFalse()
        verifyNoInteractions(mockWorkManager)
        assertRumViewClosed()
    }

    private fun dispatchLifecycleEvent(action: (Application.ActivityLifecycleCallbacks) -> Unit) {
        registeredCallbacks.toList().forEach { action(it) }
    }

    private fun pauseAndStop() {
        dispatchLifecycleEvent { it.onActivityPaused(mockActivity) }
        dispatchLifecycleEvent { it.onActivityStopped(mockActivity) }
    }

    private fun verifyUploadRequest() {
        argumentCaptor<OneTimeWorkRequest> {
            verify(mockWorkManager).enqueueUniqueWork(
                eq("DatadogUploadWorker"),
                eq(ExistingWorkPolicy.REPLACE),
                capture()
            )
            assertThat(firstValue.workSpec.workerClassName).isEqualTo(UploadWorker::class.java.name)
            assertThat(firstValue.tags).contains("DatadogBackgroundUpload/${stubSdkCore.name}")
        }
    }

    private fun assertRumViewClosed() {
        val events = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThatEvents(events).hasRumEvent(index = events.lastIndex) { hasViewIsActive(false) }
    }

    companion object {
        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> = listOf(mainLooper)
    }
}
