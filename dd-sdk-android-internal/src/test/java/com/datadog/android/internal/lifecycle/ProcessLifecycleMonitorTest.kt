/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.internal.lifecycle

import android.app.Activity
import android.app.Application
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.quality.Strictness

@Extensions(
    ExtendWith(MockitoExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ProcessLifecycleMonitorTest {

    private lateinit var testedMonitor: ProcessLifecycleMonitor

    @Mock
    lateinit var mockCallback: ProcessLifecycleMonitor.Callback

    @Mock
    lateinit var mockOtherCallback: ProcessLifecycleMonitor.Callback

    @Mock
    lateinit var mockActivity1: Activity

    @Mock
    lateinit var mockActivity2: Activity

    @Mock
    lateinit var mockActivity3: Activity

    @Mock
    lateinit var mockApplication: Application

    @Mock
    lateinit var mockOtherApplication: Application

    private val postedRunnables = mutableListOf<Runnable>()

    @BeforeEach
    fun `set up`() {
        testedMonitor = ProcessLifecycleMonitor(runOnMainThread = { it.run() })
    }

    @AfterEach
    fun `tear down`() {
        ProcessLifecycleMonitor.clearInstalledMonitor()
    }

    // region Process transitions

    @Test
    fun `M call onStarted W onActivityStarted()`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.onActivityStarted(mockActivity1)

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M call onStarted once W onActivityStarted() {several activities}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.onActivityStarted(mockActivity1)
        testedMonitor.onActivityStarted(mockActivity2)
        testedMonitor.onActivityStarted(mockActivity3)

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M call onStarted and onResumed W startAndResume()`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        startAndResume(mockActivity1)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onResumed once W startAndResume() {several activities}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        startAndResume(mockActivity1)
        startAndResume(mockActivity2)
        startAndResume(mockActivity3)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onPaused W onActivityPaused()`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity1)

        // When
        testedMonitor.onActivityPaused(mockActivity1)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onPaused and onStopped W pauseAndStop()`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity1)

        // When
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onPaused and onStopped once W pauseAndStop() {several activities}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity1)
        startAndResume(mockActivity2)
        startAndResume(mockActivity3)

        // When
        pauseAndStop(mockActivity1)
        pauseAndStop(mockActivity2)
        pauseAndStop(mockActivity3)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onPaused and onResumed only W navigate()`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity1)

        // When
        navigate(from = mockActivity1, to = mockActivity2)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M not call onStopped W onActivityStopped() {activity not paused}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity1)

        // When
        testedMonitor.onActivityStopped(mockActivity1)

        // Then
        verify(mockCallback).onStarted()
        verify(mockCallback).onResumed()
        verifyNoMoreInteractions(mockCallback)
    }

    // endregion

    // region Activities started before the monitor

    @Test
    fun `M not call any callback W pauseAndStop() {activity not started}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        pauseAndStop(mockActivity1)

        // Then
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M call onStarted and onResumed W navigate() {from an activity started before the monitor}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        navigate(from = mockActivity1, to = mockActivity2)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onPaused and onStopped W pauseAndStop() {after navigate() from an earlier activity}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        navigate(from = mockActivity1, to = mockActivity2)

        // When
        pauseAndStop(mockActivity2)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onStarted and onResumed W onActivityResumed() {activity started before the monitor}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.onActivityResumed(mockActivity1)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onPaused and onStopped W pauseAndStop() {activity started before the monitor}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        testedMonitor.onActivityResumed(mockActivity1)

        // When
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    // endregion

    // region addCallback / removeCallback

    @Test
    fun `M call onStarted and onResumed W addCallback() {activity resumed}`() {
        // Given
        startAndResume(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M call onStarted W addCallback() {activity started, not resumed}`() {
        // Given
        testedMonitor.onActivityStarted(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M not call any callback W addCallback() {activity stopped}`() {
        // Given
        startAndResume(mockActivity1)
        pauseAndStop(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)

        // Then
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M call onPaused and onStopped W addCallback() + pauseAndStop() {activity resumed}`() {
        // Given
        startAndResume(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M deliver the current state on the main thread W addCallback()`() {
        // Given
        testedMonitor = ProcessLifecycleMonitor(runOnMainThread = { postedRunnables += it })
        startAndResume(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)

        // Then
        verifyNoInteractions(mockCallback)
        postedRunnables.forEach { it.run() }
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M deliver each event once W addCallback() + onActivityPaused() {before the main thread delivery}`() {
        // Given
        testedMonitor = ProcessLifecycleMonitor(runOnMainThread = { postedRunnables += it })
        startAndResume(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)
        testedMonitor.onActivityPaused(mockActivity1)
        postedRunnables.forEach { it.run() }

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M not call any callback W removeCallback() + onActivityStarted()`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.removeCallback(mockCallback)
        testedMonitor.onActivityStarted(mockActivity1)

        // Then
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M not deliver the current state W removeCallback() {before the main thread delivery}`() {
        // Given
        testedMonitor = ProcessLifecycleMonitor(runOnMainThread = { postedRunnables += it })
        testedMonitor.onActivityStarted(mockActivity1)
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.removeCallback(mockCallback)
        postedRunnables.forEach { it.run() }

        // Then
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M keep calling the other callback W removeCallback() + onActivityStarted() {two callbacks}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        testedMonitor.addCallback(mockOtherCallback)

        // When
        testedMonitor.removeCallback(mockCallback)
        testedMonitor.onActivityStarted(mockActivity1)

        // Then
        verifyNoInteractions(mockCallback)
        verify(mockOtherCallback).onStarted()
        verifyNoMoreInteractions(mockOtherCallback)
    }

    // endregion

    // region install

    @Test
    fun `M register the monitor on the application W install()`() {
        // When
        val monitor = ProcessLifecycleMonitor.install(mockApplication)

        // Then
        verify(mockApplication).registerActivityLifecycleCallbacks(monitor)
    }

    @Test
    fun `M return the installed monitor W install() twice`() {
        // Given
        val monitor = ProcessLifecycleMonitor.install(mockApplication)

        // When
        val result = ProcessLifecycleMonitor.install(mockOtherApplication)

        // Then
        assertThat(result).isSameAs(monitor)
        verifyNoInteractions(mockOtherApplication)
    }

    // endregion

    private fun startAndResume(activity: Activity) {
        testedMonitor.onActivityStarted(activity)
        testedMonitor.onActivityResumed(activity)
    }

    private fun pauseAndStop(activity: Activity) {
        testedMonitor.onActivityPaused(activity)
        testedMonitor.onActivityStopped(activity)
    }

    private fun navigate(from: Activity, to: Activity) {
        testedMonitor.onActivityPaused(from)
        startAndResume(to)
        testedMonitor.onActivityStopped(from)
    }
}
