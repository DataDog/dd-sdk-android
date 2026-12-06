/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(SessionReplayComposeForgeConfigurator::class)
internal class ScanAwareCacheTest {

    private val removedItems = mutableListOf<Item>()

    @IntForgery(min = 1, max = 1000)
    private var fakeItemSize: Int = 0

    @Test
    fun `M return the value W get() { value was put }`() {
        // Given
        val testedCache = cacheOf(slots = 2)
        val fakeItem = Item(fakeItemSize)
        testedCache.put(0, fakeItem)

        // When
        val result = testedCache.get(0)

        // Then
        assertThat(result).isSameAs(fakeItem)
    }

    @Test
    fun `M return null W get() { unknown key }`() {
        // Given
        val testedCache = cacheOf(slots = 2)

        // When
        val result = testedCache.get(0)

        // Then
        assertThat(result).isNull()
    }

    @Test
    fun `M evict the least recently used value of an earlier scan W put() { cache full }`() {
        // Given
        val testedCache = cacheOf(slots = 3)
        val fakeItems = List(3) { Item(fakeItemSize) }
        fakeItems.forEachIndexed { key, item -> testedCache.put(key, item) }
        // Reading a value again ends the scan, which leaves the two other values free to evict.
        testedCache.get(2)
        val fakeNewItem = Item(fakeItemSize)

        // When
        val result = testedCache.put(3, fakeNewItem)

        // Then
        assertThat(result).isTrue()
        assertThat(removedItems).containsExactly(fakeItems[0])
        assertThat(testedCache.get(0)).isNull()
        assertThat(testedCache.get(1)).isSameAs(fakeItems[1])
        assertThat(testedCache.get(2)).isSameAs(fakeItems[2])
        assertThat(testedCache.get(3)).isSameAs(fakeNewItem)
    }

    @Test
    fun `M not cache the value W put() { cache full of values read during this scan }`() {
        // Given
        val testedCache = cacheOf(slots = 2)
        val fakeItems = List(2) { Item(fakeItemSize) }
        fakeItems.forEachIndexed { key, item -> testedCache.put(key, item) }

        // When
        val result = testedCache.put(2, Item(fakeItemSize))

        // Then
        assertThat(result).isFalse()
        assertThat(removedItems).isEmpty()
        assertThat(testedCache.get(0)).isSameAs(fakeItems[0])
        assertThat(testedCache.get(1)).isSameAs(fakeItems[1])
        assertThat(testedCache.get(2)).isNull()
    }

    @Test
    fun `M evict nothing W put() { values that may be evicted do not free enough room }`() {
        // Given
        val testedCache = cacheOf(slots = 2)
        val fakeItems = List(2) { Item(fakeItemSize) }
        fakeItems.forEachIndexed { key, item -> testedCache.put(key, item) }
        testedCache.get(0)

        // When
        val result = testedCache.put(2, Item(3 * fakeItemSize))

        // Then
        assertThat(result).isFalse()
        assertThat(removedItems).isEmpty()
        assertThat(testedCache.get(1)).isSameAs(fakeItems[1])
    }

    @Test
    fun `M replace the value and notify W put() { same key }`() {
        // Given
        val testedCache = cacheOf(slots = 2)
        val fakeItem = Item(fakeItemSize)
        val fakeReplacement = Item(fakeItemSize)
        testedCache.put(0, fakeItem)

        // When
        val replaced = testedCache.put(0, fakeReplacement)
        val other = testedCache.put(1, Item(fakeItemSize))

        // Then
        assertThat(replaced).isTrue()
        assertThat(other).isTrue()
        assertThat(removedItems).containsExactly(fakeItem)
        assertThat(testedCache.get(0)).isSameAs(fakeReplacement)
    }

    @Test
    fun `M keep serving cached values W get() { scans over more values than fit }`() {
        // Given
        val testedCache = cacheOf(slots = 3)

        // When
        val hitsPerScan = List(3) {
            (0 until 5).count { key ->
                (testedCache.get(key) != null).also { cached ->
                    if (!cached) testedCache.put(key, Item(fakeItemSize))
                }
            }
        }

        // Then
        assertThat(hitsPerScan).containsExactly(0, 3, 3)
    }

    @Test
    fun `M evict least recently used values first, even ones read during this scan W trimToSize()`() {
        // Given
        val testedCache = cacheOf(slots = 4)
        val fakeItems = List(4) { Item(fakeItemSize) }
        fakeItems.forEachIndexed { key, item -> testedCache.put(key, item) }

        // When
        testedCache.trimToSize(2 * fakeItemSize)

        // Then
        assertThat(removedItems).containsExactly(fakeItems[0], fakeItems[1])
        assertThat(testedCache.get(0)).isNull()
        assertThat(testedCache.get(1)).isNull()
        assertThat(testedCache.get(2)).isSameAs(fakeItems[2])
        assertThat(testedCache.get(3)).isSameAs(fakeItems[3])
    }

    @Test
    fun `M evict every value W trimToSize() { zero }`() {
        // Given
        val testedCache = cacheOf(slots = 3)
        val fakeItems = List(3) { Item(fakeItemSize) }
        fakeItems.forEachIndexed { key, item -> testedCache.put(key, item) }

        // When
        testedCache.trimToSize(0)

        // Then
        assertThat(removedItems).containsExactlyInAnyOrderElementsOf(fakeItems)
        assertThat(fakeItems.indices.map { testedCache.get(it) }).containsOnlyNulls()
    }

    @Test
    fun `M keep every value W trimToSize() { cache already small enough }`() {
        // Given
        val testedCache = cacheOf(slots = 2)
        val fakeItems = List(2) { Item(fakeItemSize) }
        fakeItems.forEachIndexed { key, item -> testedCache.put(key, item) }

        // When
        testedCache.trimToSize(2 * fakeItemSize)

        // Then
        assertThat(removedItems).isEmpty()
        assertThat(testedCache.get(0)).isSameAs(fakeItems[0])
    }

    private fun cacheOf(slots: Int) = ScanAwareCache<Int, Item>(
        maxSize = slots * fakeItemSize,
        sizeOf = { it.size },
        onRemoved = { removedItems.add(it) }
    )

    private class Item(val size: Int)
}
