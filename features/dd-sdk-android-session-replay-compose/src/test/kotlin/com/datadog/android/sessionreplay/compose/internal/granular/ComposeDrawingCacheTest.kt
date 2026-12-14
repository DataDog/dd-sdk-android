/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class ComposeDrawingCacheTest {

    private val fakeModifier: Modifier = Modifier.drawBehind { }
    private val fakeDensity = Density(2f)
    private val fakeDrawing = ResolvedComposeDrawing(emptyList(), emptyList())

    private val testedCache = ComposeDrawingCache(maxEntries = 2)

    @Test
    fun `M return the recording W get() { same key and no state read }`() {
        // Given
        val key = keyOf(fakeModifier)
        testedCache.put(key, fakeDrawing, ComposeDrawingCache.Reads())

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNotNull
        assertThat(result!!.drawing).isSameAs(fakeDrawing)
    }

    @Test
    fun `M return a cached failure W get() { recording was null }`() {
        // Given
        testedCache.put(keyOf(fakeModifier), null, ComposeDrawingCache.Reads())

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNotNull
        assertThat(result!!.drawing).isNull()
    }

    @Test
    fun `M return the recording W get() { read states unchanged }`() {
        // Given
        val state = mutableStateOf(1)
        testedCache.put(keyOf(fakeModifier), fakeDrawing, readsOf { state.value })

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNotNull
    }

    @Test
    fun `M return null W get() { read state changed }`() {
        // Given
        val state = mutableStateOf(1)
        testedCache.put(keyOf(fakeModifier), fakeDrawing, readsOf { state.value })
        state.value = 2

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNull()
        assertThat(testedCache.get(keyOf(fakeModifier))).isNull()
    }

    @Test
    fun `M return null W get() { different size }`() {
        // Given
        testedCache.put(keyOf(fakeModifier, width = 10), fakeDrawing, ComposeDrawingCache.Reads())

        // When
        val result = testedCache.get(keyOf(fakeModifier, width = 11))

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W get() { different modifier instance }`() {
        // Given
        testedCache.put(keyOf(fakeModifier), fakeDrawing, ComposeDrawingCache.Reads())

        // When
        val result = testedCache.get(keyOf(Modifier.drawBehind { }))

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W get() { value of a read derived state changed }`() {
        // Given
        val state = mutableStateOf(1)
        val derived = derivedStateOf { state.value * 2 }
        testedCache.put(keyOf(fakeModifier), fakeDrawing, readsOf { derived.value })
        state.value = 2

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M not store the recording W put() { something that is not a state was read }`() {
        // Given
        val reads = ComposeDrawingCache.Reads()
        reads.add(Any())

        // When
        testedCache.put(keyOf(fakeModifier), fakeDrawing, reads)

        // Then
        assertThat(reads.cacheable).isFalse()
        assertThat(testedCache.get(keyOf(fakeModifier))).isNull()
    }

    @Test
    fun `M return null W get() { different density }`() {
        // Given
        testedCache.put(keyOf(fakeModifier), fakeDrawing, ComposeDrawingCache.Reads())

        // When
        val result = testedCache.get(keyOf(fakeModifier, density = Density(3f)))

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return null W get() { read state became null }`() {
        // Given
        val state = mutableStateOf<String?>("value")
        testedCache.put(keyOf(fakeModifier), fakeDrawing, readsOf { state.value })
        state.value = null

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M return the recording W get() { read state is null and unchanged }`() {
        // Given
        val state = mutableStateOf<String?>(null)
        testedCache.put(keyOf(fakeModifier), fakeDrawing, readsOf { state.value })

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNotNull
    }

    @Test
    fun `M return null W get() { reading a state throws }`() {
        // Given
        val state = FakeState()
        val reads = ComposeDrawingCache.Reads()
        reads.add(state)
        testedCache.put(keyOf(fakeModifier), fakeDrawing, reads)
        state.fails = true

        // When
        val result = testedCache.get(keyOf(fakeModifier))

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M not store the recording W put() { reading a state throws }`() {
        // Given
        val state = FakeState().apply { fails = true }
        val reads = ComposeDrawingCache.Reads()
        reads.add(state)

        // When
        testedCache.put(keyOf(fakeModifier), fakeDrawing, reads)

        // Then
        state.fails = false
        assertThat(testedCache.get(keyOf(fakeModifier))).isNull()
    }

    @Test
    fun `M evict the least recently used entry W put() { beyond the maximum }`() {
        // Given
        val first = Modifier.drawBehind { }
        val second = Modifier.drawBehind { }
        val third = Modifier.drawBehind { }
        testedCache.put(keyOf(first), fakeDrawing, ComposeDrawingCache.Reads())
        testedCache.put(keyOf(second), fakeDrawing, ComposeDrawingCache.Reads())
        testedCache.get(keyOf(first))

        // When
        testedCache.put(keyOf(third), fakeDrawing, ComposeDrawingCache.Reads())

        // Then
        assertThat(testedCache.get(keyOf(first))).isNotNull
        assertThat(testedCache.get(keyOf(second))).isNull()
        assertThat(testedCache.get(keyOf(third))).isNotNull
    }

    private fun keyOf(modifier: Modifier, width: Int = 10, density: Density = fakeDensity) =
        ComposeDrawingCache.Key(modifier, width, 20, density, LayoutDirection.Ltr)

    private fun readsOf(block: () -> Unit): ComposeDrawingCache.Reads {
        val reads = ComposeDrawingCache.Reads()
        Snapshot.observe(readObserver = { reads.add(it) }) { block() }
        return reads
    }

    private class FakeState : State<Int> {
        var fails = false

        override val value: Int
            get() = if (fails) error("fake") else 1
    }
}
