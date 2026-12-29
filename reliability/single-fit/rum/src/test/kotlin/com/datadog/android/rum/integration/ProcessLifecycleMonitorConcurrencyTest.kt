/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.integration

import android.app.Activity
import android.app.Application
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

@ExtendWith(MockitoExtension::class)
@MockitoSettings(strictness = Strictness.LENIENT)
internal class ProcessLifecycleMonitorConcurrencyTest {

    @Mock
    lateinit var mockApplication: Application

    @Mock
    lateinit var mockActivity: Activity

    @Mock
    lateinit var mockHostCallbacks: Application.ActivityLifecycleCallbacks

    private lateinit var testedMonitor: ProcessLifecycleMonitor
    private lateinit var callbackThread: Thread
    private val workers = Executors.newFixedThreadPool(2)
    private val registrations = CopyOnWriteArrayList<Application.ActivityLifecycleCallbacks>()
    private val replays = ConcurrentLinkedQueue<Runnable>()
    private val releases = mutableListOf<CountDownLatch>()

    @BeforeEach
    fun setUp() {
        callbackThread = Thread.currentThread()
        doAnswer {
            registrations.add(it.getArgument(0))
            Unit
        }
            .whenever(mockApplication).registerActivityLifecycleCallbacks(any())
        doAnswer {
            registrations.remove(it.getArgument<Application.ActivityLifecycleCallbacks>(0))
            Unit
        }
            .whenever(mockApplication).unregisterActivityLifecycleCallbacks(any())
        testedMonitor = ProcessLifecycleMonitor(
            mockApplication,
            postOnMainThread = { replays.add(it) },
            isOnMainThread = { Thread.currentThread() === callbackThread }
        )
        registrations.add(testedMonitor)
    }

    @AfterEach
    fun tearDown() {
        releases.forEach { it.countDown() }
        workers.shutdownNow()
        assertThat(workers.awaitTermination(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue()
    }

    @Test
    fun `M keep duplicate registrations independent W removeCallback()`() {
        // Given
        val callback = RecordingCallback(callbackThread)
        testedMonitor.addCallback(callback)
        testedMonitor.addCallback(callback)
        dispatch(Event.STARTED)
        dispatch(Event.RESUMED)

        // When
        testedMonitor.removeCallback(callback)
        dispatch(Event.PAUSED)
        dispatch(Event.STOPPED)

        // Then
        assertThat(registrations).hasSize(2)
        assertThat(callback.events).containsExactly(
            Event.STARTED,
            Event.STARTED,
            Event.RESUMED,
            Event.RESUMED,
            Event.PAUSED,
            Event.STOPPED
        )
    }

    @Test
    fun `M distinguish equal callbacks W removeCallback()`() {
        // Given
        val first = RecordingCallback(callbackThread)
        val second = RecordingCallback(callbackThread)
        testedMonitor.addCallback(EqualCallback(first))
        val callback = EqualCallback(second)
        testedMonitor.addCallback(callback)
        dispatch(Event.STARTED)
        dispatch(Event.RESUMED)

        // When
        testedMonitor.removeCallback(callback)
        dispatch(Event.PAUSED)
        dispatch(Event.STOPPED)

        // Then
        assertThat(registrations).hasSize(2)
        assertThat(first.events).containsExactlyElementsOf(Event.entries)
        assertThat(second.events).containsExactly(Event.STARTED, Event.RESUMED)
    }

    @RepeatedTest(8)
    fun `M deliver on main W addCallback() from worker + removeCallback()`() {
        // Given
        dispatch(Event.STARTED)
        dispatch(Event.RESUMED)
        val callback = RecordingCallback(callbackThread)

        // When
        await(workers.submit { testedMonitor.addCallback(callback) })
        val beforeReplay = callback.events.toList()
        drainReplays()
        await(workers.submit { testedMonitor.removeCallback(callback) })
        dispatch(Event.PAUSED)
        dispatch(Event.STOPPED)

        // Then
        assertThat(beforeReplay).isEmpty()
        assertThat(callback.events).containsExactly(Event.STARTED, Event.RESUMED)
        assertThat(registrations).containsExactly(testedMonitor)
    }

    @RepeatedTest(8)
    fun `M unregister removed callbacks W addCallback() {concurrent removal}`() {
        // Given
        val callback = RecordingCallback(callbackThread)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        releases.add(release)
        doAnswer {
            entered.countDown()
            await(release)
            registrations.add(it.getArgument(0))
            Unit
        }.whenever(mockApplication).registerActivityLifecycleCallbacks(any())

        // When
        val registration = workers.submit { testedMonitor.addCallback(callback) }
        try {
            await(entered)
            await(workers.submit { testedMonitor.removeCallback(callback) })
            Event.entries.forEach { dispatch(it) }
        } finally {
            release.countDown()
        }
        await(registration)
        drainReplays()
        Event.entries.forEach { dispatch(it) }

        // Then
        assertThat(callback.events).isEmpty()
        assertThat(registrations).containsExactly(testedMonitor)
    }

    @RepeatedTest(8)
    fun `M ignore old replay W removeCallback() + addCallback() {same callback}`() {
        // Given
        dispatch(Event.STARTED)
        dispatch(Event.RESUMED)
        val callback = RecordingCallback(callbackThread)
        lateinit var beforeNewReplay: List<Event>

        // When
        await(
            workers.submit {
                testedMonitor.addCallback(callback)
                testedMonitor.removeCallback(callback)
                replays.add(Runnable { beforeNewReplay = callback.events.toList() })
                testedMonitor.addCallback(callback)
            }
        )
        drainReplays()
        dispatch(Event.PAUSED)
        dispatch(Event.STOPPED)

        // Then
        assertThat(beforeNewReplay).isEmpty()
        assertThat(callback.events).containsExactlyElementsOf(Event.entries)
    }

    @RepeatedTest(8)
    fun `M preserve host ordering W addCallback() {worker registration}`() {
        // Given
        val order = mutableListOf<String>()
        val first = RecordingCallback(callbackThread) { order.add("first:$it") }
        val second = RecordingCallback(callbackThread) { order.add("second:$it") }
        doAnswer {
            order.add("host:${Event.STARTED}")
            Unit
        }
            .whenever(mockHostCallbacks).onActivityStarted(mockActivity)
        doAnswer {
            order.add("host:${Event.RESUMED}")
            Unit
        }
            .whenever(mockHostCallbacks).onActivityResumed(mockActivity)
        doAnswer {
            order.add("host:${Event.PAUSED}")
            Unit
        }
            .whenever(mockHostCallbacks).onActivityPaused(mockActivity)
        doAnswer {
            order.add("host:${Event.STOPPED}")
            Unit
        }
            .whenever(mockHostCallbacks).onActivityStopped(mockActivity)

        // When
        await(workers.submit { testedMonitor.addCallback(first) })
        mockApplication.registerActivityLifecycleCallbacks(mockHostCallbacks)
        await(workers.submit { testedMonitor.addCallback(second) })
        Event.entries.forEach { dispatch(it) }
        drainReplays()

        // Then
        assertThat(order).containsExactlyElementsOf(
            Event.entries.flatMap { listOf("first:$it", "host:$it", "second:$it") }
        )
    }

    @RepeatedTest(8)
    fun `M preserve lifecycle states W addCallback() + removeCallback() {concurrent transitions}`() {
        // Given
        val observer = RecordingCallback(callbackThread)
        testedMonitor.addCallback(observer)
        val epochs = ConcurrentLinkedQueue<RecordingCallback>()
        val barrier = CyclicBarrier(3)
        val rounds = 32
        val clients = List(2) {
            workers.submit {
                repeat(rounds) {
                    val callback = RecordingCallback(callbackThread)
                    epochs.add(callback)
                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    testedMonitor.addCallback(callback)
                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    testedMonitor.removeCallback(callback)
                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                }
            }
        }

        // When
        repeat(rounds) {
            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            dispatch(Event.STARTED)
            dispatch(Event.RESUMED)
            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            drainReplays()
            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            dispatch(Event.PAUSED)
            dispatch(Event.STOPPED)
            barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
            drainReplays()
        }
        clients.forEach { await(it) }
        testedMonitor.removeCallback(observer)
        val beforeQuiescence = epochs.map { it.events.toList() }
        Event.entries.forEach { dispatch(it) }
        drainReplays()

        // Then
        assertThat(observer.events).containsExactlyElementsOf(List(rounds) { Event.entries }.flatten())
        assertThat(registrations).containsExactly(testedMonitor)
        assertThat(epochs).hasSize(rounds * 2)
        epochs.forEach {
            assertThat(it.events.size).isBetween(2, 4)
            assertThat(it.events).containsExactlyElementsOf(Event.entries.take(it.events.size))
        }
        assertThat(epochs.map { it.events.toList() }).isEqualTo(beforeQuiescence)
    }

    private fun dispatch(event: Event) {
        registrations.toList().forEach {
            when (event) {
                Event.STARTED -> it.onActivityStarted(mockActivity)
                Event.RESUMED -> it.onActivityResumed(mockActivity)
                Event.PAUSED -> it.onActivityPaused(mockActivity)
                Event.STOPPED -> it.onActivityStopped(mockActivity)
            }
        }
    }

    private fun drainReplays() {
        while (true) {
            val replay = replays.poll() ?: return
            replay.run()
        }
    }

    private fun await(future: Future<*>) {
        future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun await(latch: CountDownLatch) {
        assertThat(latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)).isTrue()
    }

    private class RecordingCallback(
        private val expectedThread: Thread,
        private val onEvent: (Event) -> Unit = {}
    ) : ProcessLifecycleMonitor.Callback {
        val events = mutableListOf<Event>()

        override fun onStarted() = record(Event.STARTED)
        override fun onResumed() = record(Event.RESUMED)
        override fun onPaused() = record(Event.PAUSED)
        override fun onStopped() = record(Event.STOPPED)

        private fun record(event: Event) {
            assertThat(Thread.currentThread()).isSameAs(expectedThread)
            events.add(event)
            onEvent(event)
        }
    }

    private class EqualCallback(
        delegate: ProcessLifecycleMonitor.Callback
    ) : ProcessLifecycleMonitor.Callback by delegate {
        override fun equals(other: Any?): Boolean = other is EqualCallback

        override fun hashCode(): Int = 0
    }

    private enum class Event {
        STARTED,
        RESUMED,
        PAUSED,
        STOPPED
    }

    private companion object {
        const val TIMEOUT_SECONDS = 15L
    }
}
