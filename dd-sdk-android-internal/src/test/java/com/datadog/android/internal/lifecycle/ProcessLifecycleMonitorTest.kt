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
import org.mockito.kotlin.any
import org.mockito.kotlin.clearInvocations
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.inOrder
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever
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

    private val postedRunnables = mutableListOf<Runnable>()
    private val registeredCallbacks = mutableListOf<Application.ActivityLifecycleCallbacks>()

    @BeforeEach
    fun `set up`() {
        doAnswer {
            registeredCallbacks += it.getArgument<Application.ActivityLifecycleCallbacks>(0)
            Unit
        }.whenever(mockApplication).registerActivityLifecycleCallbacks(any())
        doAnswer {
            registeredCallbacks -= it.getArgument<Application.ActivityLifecycleCallbacks>(0)
            Unit
        }.whenever(mockApplication).unregisterActivityLifecycleCallbacks(any())
        testedMonitor = ProcessLifecycleMonitor(
            mockApplication,
            postOnMainThread = { postedRunnables += it },
            isOnMainThread = { true }
        )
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
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity1) }

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M call onStarted once W onActivityStarted() {several activities}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity1) }
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity2) }
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity3) }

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
        dispatchLifecycleEvent { it.onActivityPaused(mockActivity1) }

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
        dispatchLifecycleEvent { it.onActivityStopped(mockActivity1) }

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
        dispatchLifecycleEvent { it.onActivityResumed(mockActivity1) }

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
        dispatchLifecycleEvent { it.onActivityResumed(mockActivity1) }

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
    fun `M keep the known activity resumed W pauseAndStop() {unknown activity, late subscriber}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity2)
        testedMonitor.addCallback(mockOtherCallback)

        // When
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockOtherCallback) {
            verify(mockOtherCallback).onStarted()
            verify(mockOtherCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M keep the known activity resumed W pauseAndStop() {unknown activity, restarted subscriber}`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity2)
        testedMonitor.removeCallback(mockCallback)
        testedMonitor.addCallback(mockOtherCallback)

        // When
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockOtherCallback) {
            verify(mockOtherCallback).onStarted()
            verify(mockOtherCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M keep known activity visible W onActivityStopped() {unknown activity, missed start}`() {
        // Given
        dispatchLifecycleEvent { it.onActivityResumed(mockActivity2) }
        dispatchLifecycleEvent { it.onActivityPaused(mockActivity2) }
        testedMonitor.addCallback(mockCallback)

        // When
        dispatchLifecycleEvent { it.onActivityStopped(mockActivity1) }

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M report background W pauseAndStop() {known activity after unmatched callbacks}`() {
        // Given
        startAndResume(mockActivity2)
        testedMonitor.addCallback(mockCallback)
        pauseAndStop(mockActivity1)
        clearInvocations(mockCallback)

        // When
        pauseAndStop(mockActivity2)

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onPaused()
            verify(mockCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    // endregion

    // region addCallback / removeCallback

    @Test
    fun `M track distinct equal resumed activities W pauseAndStop() + addCallback()`() {
        // Given
        val fakeActivity1 = EqualActivity()
        val fakeActivity2 = EqualActivity()
        testedMonitor.addCallback(mockCallback)
        startAndResume(fakeActivity1)
        startAndResume(fakeActivity2)

        // When
        pauseAndStop(fakeActivity1)
        testedMonitor.addCallback(mockOtherCallback)
        pauseAndStop(fakeActivity2)

        // Then
        inOrder(mockCallback, mockOtherCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockOtherCallback).onStarted()
            verify(mockOtherCallback).onResumed()
            verify(mockCallback).onPaused()
            verify(mockOtherCallback).onPaused()
            verify(mockCallback).onStopped()
            verify(mockOtherCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M track distinct equal visible activities W onActivityStopped() + addCallback()`() {
        // Given
        val fakeActivity1 = EqualActivity()
        val fakeActivity2 = EqualActivity()
        startAndResume(fakeActivity1)
        startAndResume(fakeActivity2)
        dispatchLifecycleEvent { it.onActivityPaused(fakeActivity1) }
        dispatchLifecycleEvent { it.onActivityPaused(fakeActivity2) }
        testedMonitor.addCallback(mockCallback)

        // When
        dispatchLifecycleEvent { it.onActivityStopped(fakeActivity1) }
        testedMonitor.addCallback(mockOtherCallback)
        dispatchLifecycleEvent { it.onActivityStopped(fakeActivity2) }

        // Then
        inOrder(mockCallback, mockOtherCallback) {
            verify(mockCallback).onStarted()
            verify(mockOtherCallback).onStarted()
            verify(mockCallback).onStopped()
            verify(mockOtherCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M replay foreground W addCallback() {remaining activity shares a hash code}`() {
        // Given
        val fakeActivity1 = HashCollisionActivity()
        val fakeActivity2 = HashCollisionActivity()
        startAndResume(fakeActivity1)
        startAndResume(fakeActivity2)
        pauseAndStop(fakeActivity1)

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
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity1) }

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
        testedMonitor = ProcessLifecycleMonitor(
            mockApplication,
            postOnMainThread = { postedRunnables += it },
            isOnMainThread = { false }
        )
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
        testedMonitor = ProcessLifecycleMonitor(
            mockApplication,
            postOnMainThread = { postedRunnables += it },
            isOnMainThread = { false }
        )
        startAndResume(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)
        dispatchLifecycleEvent { it.onActivityPaused(mockActivity1) }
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
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity1) }

        // Then
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M ignore previous replay W removeCallback() + addCallback() {same callback}`() {
        // Given
        testedMonitor = ProcessLifecycleMonitor(
            mockApplication,
            postOnMainThread = { postedRunnables += it },
            isOnMainThread = { false }
        )
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity1) }
        testedMonitor.addCallback(mockCallback)
        val previousReplay = postedRunnables.single()

        // When
        testedMonitor.removeCallback(mockCallback)
        testedMonitor.addCallback(mockCallback)
        previousReplay.run()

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
        dispatchLifecycleEvent { it.onActivityStarted(mockActivity1) }

        // Then
        verifyNoInteractions(mockCallback)
        verify(mockOtherCallback).onStarted()
        verifyNoMoreInteractions(mockOtherCallback)
    }

    // endregion

    @Test
    fun `M preserve registration order W startAndResume() + pauseAndStop()`(
        @Mock mockBeforeSdk: Application.ActivityLifecycleCallbacks,
        @Mock mockBetweenSubscribers: Application.ActivityLifecycleCallbacks,
        @Mock mockAfterSdk: Application.ActivityLifecycleCallbacks
    ) {
        // Given
        mockApplication.registerActivityLifecycleCallbacks(mockBeforeSdk)
        testedMonitor.addCallback(mockCallback)
        mockApplication.registerActivityLifecycleCallbacks(mockBetweenSubscribers)
        testedMonitor.addCallback(mockOtherCallback)
        mockApplication.registerActivityLifecycleCallbacks(mockAfterSdk)

        // When
        startAndResume(mockActivity1)
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockBeforeSdk, mockCallback, mockBetweenSubscribers, mockOtherCallback, mockAfterSdk) {
            verify(mockBeforeSdk).onActivityStarted(mockActivity1)
            verify(mockCallback).onStarted()
            verify(mockBetweenSubscribers).onActivityStarted(mockActivity1)
            verify(mockOtherCallback).onStarted()
            verify(mockAfterSdk).onActivityStarted(mockActivity1)
            verify(mockBeforeSdk).onActivityResumed(mockActivity1)
            verify(mockCallback).onResumed()
            verify(mockBetweenSubscribers).onActivityResumed(mockActivity1)
            verify(mockOtherCallback).onResumed()
            verify(mockAfterSdk).onActivityResumed(mockActivity1)
            verify(mockBeforeSdk).onActivityPaused(mockActivity1)
            verify(mockCallback).onPaused()
            verify(mockBetweenSubscribers).onActivityPaused(mockActivity1)
            verify(mockOtherCallback).onPaused()
            verify(mockAfterSdk).onActivityPaused(mockActivity1)
            verify(mockBeforeSdk).onActivityStopped(mockActivity1)
            verify(mockCallback).onStopped()
            verify(mockBetweenSubscribers).onActivityStopped(mockActivity1)
            verify(mockOtherCallback).onStopped()
            verify(mockAfterSdk).onActivityStopped(mockActivity1)
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M only record state W onActivityStarted() {tracker callback}`() {
        // Given
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.onActivityStarted(mockActivity1)

        // Then
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M unregister the subscriber W removeCallback()`() {
        // Given
        testedMonitor.addCallback(mockCallback)
        val registration = registeredCallbacks.single()

        // When
        testedMonitor.removeCallback(mockCallback)

        // Then
        verify(mockApplication).unregisterActivityLifecycleCallbacks(registration)
    }

    @Test
    fun `M unregister a removed subscriber W addCallback() {removed before registration finishes}`() {
        // Given
        doAnswer {
            testedMonitor.removeCallback(mockCallback)
            registeredCallbacks += it.getArgument<Application.ActivityLifecycleCallbacks>(0)
            Unit
        }.whenever(mockApplication).registerActivityLifecycleCallbacks(any())

        // When
        testedMonitor.addCallback(mockCallback)
        startAndResume(mockActivity1)
        postedRunnables.forEach { it.run() }

        // Then
        assertThat(registeredCallbacks).isEmpty()
        verifyNoInteractions(mockCallback)
    }

    @Test
    fun `M catch up again W addCallback() {during dispatch before the tracker}`(
        @Mock mockEarlierProviderCallback: Application.ActivityLifecycleCallbacks
    ) {
        // Given
        doAnswer { testedMonitor.addCallback(mockCallback) }
            .whenever(mockEarlierProviderCallback).onActivityStarted(mockActivity1)
        val snapshot = listOf(mockEarlierProviderCallback, testedMonitor)

        // When
        snapshot.forEach { it.onActivityStarted(mockActivity1) }
        postedRunnables.forEach { it.run() }

        // Then
        verify(mockCallback).onStarted()
        verifyNoMoreInteractions(mockCallback)
    }

    @Test
    fun `M not replay twice W addCallback() {main thread and deferred reconciliation}`() {
        // Given
        startAndResume(mockActivity1)

        // When
        testedMonitor.addCallback(mockCallback)
        postedRunnables.forEach { it.run() }

        // Then
        inOrder(mockCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M catch up after restart W removeCallback() + addCallback()`() {
        // Given
        startAndResume(mockActivity1)
        testedMonitor.addCallback(mockCallback)

        // When
        testedMonitor.removeCallback(mockCallback)
        testedMonitor.addCallback(mockOtherCallback)
        pauseAndStop(mockActivity1)

        // Then
        inOrder(mockCallback, mockOtherCallback) {
            verify(mockCallback).onStarted()
            verify(mockCallback).onResumed()
            verify(mockOtherCallback).onStarted()
            verify(mockOtherCallback).onResumed()
            verify(mockOtherCallback).onPaused()
            verify(mockOtherCallback).onStopped()
            verifyNoMoreInteractions()
        }
    }

    @Test
    fun `M keep hash and set removal stable W clear() {identity reference}`() {
        // Given
        val reference = ProcessLifecycleMonitor.ActivityReference(mockActivity1)
        val references = hashSetOf(reference)
        val identityHash = System.identityHashCode(mockActivity1)

        // When
        reference.clear()
        val removed = references.remove(reference)

        // Then
        assertThat(reference.hashCode()).isEqualTo(identityHash)
        assertThat(reference.equals(reference)).isTrue()
        assertThat(removed).isTrue()
        assertThat(references).isEmpty()
    }

    @Test
    fun `M keep cleared collision keys distinct W clear() {identity reference}`() {
        // Given
        val first = ProcessLifecycleMonitor.ActivityReference(mockActivity1)
        val second = ProcessLifecycleMonitor.ActivityReference(mockActivity1)

        // When
        first.clear()
        second.clear()
        val references = hashSetOf(first, second)

        // Then
        assertThat(first.hashCode()).isEqualTo(second.hashCode())
        assertThat(first.equals(second)).isFalse()
        assertThat(references).hasSize(2)
    }

    // region getOrRegister

    @Test
    fun `M register the monitor on the application W getOrRegister()`() {
        // When
        val monitor = ProcessLifecycleMonitor.getOrRegister(mockApplication)

        // Then
        verify(mockApplication).registerActivityLifecycleCallbacks(monitor)
    }

    @Test
    fun `M return the installed monitor W getOrRegister() twice`() {
        // Given
        val monitor = ProcessLifecycleMonitor.getOrRegister(mockApplication)

        // When
        val result = ProcessLifecycleMonitor.getOrRegister(mockApplication)

        // Then
        assertThat(result).isSameAs(monitor)
        verify(mockApplication).registerActivityLifecycleCallbacks(monitor)
        verifyNoMoreInteractions(mockApplication)
    }

    @Test
    fun `M detach old tracker W clearInstalledMonitor() + getOrRegister()`() {
        // Given
        val previous = ProcessLifecycleMonitor.getOrRegister(mockApplication)
        clearInvocations(mockApplication)

        // When
        ProcessLifecycleMonitor.clearInstalledMonitor()
        ProcessLifecycleMonitor.clearInstalledMonitor()
        val current = ProcessLifecycleMonitor.getOrRegister(mockApplication)

        // Then
        assertThat(current).isNotSameAs(previous)
        assertThat(registeredCallbacks).containsExactly(current)
        inOrder(mockApplication) {
            verify(mockApplication).unregisterActivityLifecycleCallbacks(previous)
            verify(mockApplication).registerActivityLifecycleCallbacks(current)
            verifyNoMoreInteractions()
        }
    }

    // endregion

    private fun dispatchLifecycleEvent(action: (Application.ActivityLifecycleCallbacks) -> Unit) {
        val snapshot = listOf(testedMonitor) + registeredCallbacks.toList()
        snapshot.forEach { action(it) }
    }

    private fun startAndResume(activity: Activity) {
        dispatchLifecycleEvent { it.onActivityStarted(activity) }
        dispatchLifecycleEvent { it.onActivityResumed(activity) }
    }

    private fun pauseAndStop(activity: Activity) {
        dispatchLifecycleEvent { it.onActivityPaused(activity) }
        dispatchLifecycleEvent { it.onActivityStopped(activity) }
    }

    private fun navigate(from: Activity, to: Activity) {
        dispatchLifecycleEvent { it.onActivityPaused(from) }
        startAndResume(to)
        dispatchLifecycleEvent { it.onActivityStopped(from) }
    }

    private class EqualActivity : Activity() {
        override fun equals(other: Any?): Boolean = other is EqualActivity

        override fun hashCode(): Int = 0
    }

    private class HashCollisionActivity : Activity() {
        override fun equals(other: Any?): Boolean = this === other

        override fun hashCode(): Int = 0
    }
}
