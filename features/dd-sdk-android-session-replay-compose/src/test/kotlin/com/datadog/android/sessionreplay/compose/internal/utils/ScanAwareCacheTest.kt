/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

import com.datadog.android.sessionreplay.compose.test.elmyr.SessionReplayComposeForgeConfigurator
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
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

    @LongForgery(min = 0L, max = 1_000_000_000_000L)
    private var fakeNowNs: Long = 0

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

    @Test
    fun `M cache the new screen W put() { values of the screen that was left were not read for a while }`() {
        // Given
        val testedCache = cacheOf(slots = 3)
        val fakeOldItems = List(3) { Item(fakeItemSize) }
        fakeOldItems.forEachIndexed { key, item -> testedCache.put(key, item) }
        repeat(2) { fakeOldItems.indices.forEach { key -> testedCache.get(key) } }
        fakeNowNs += ScanAwareCache.PROTECTION_TIME_NS
        val fakeNewItem = Item(fakeItemSize)

        // When
        val result = testedCache.put(10, fakeNewItem)

        // Then
        assertThat(result).isTrue()
        assertThat(removedItems).containsExactly(fakeOldItems[0])
        assertThat(testedCache.get(10)).isSameAs(fakeNewItem)
    }

    @Test
    fun `M not cache the new screen W put() { values of the screen that was left were read lately }`() {
        // Given
        val testedCache = cacheOf(slots = 3)
        List(3) { Item(fakeItemSize) }.forEachIndexed { key, item -> testedCache.put(key, item) }
        repeat(2) { (0 until 3).forEach { key -> testedCache.get(key) } }
        fakeNowNs += ScanAwareCache.PROTECTION_TIME_NS - 1

        // When
        val result = testedCache.put(10, Item(fakeItemSize))

        // Then
        assertThat(result).isFalse()
        assertThat(removedItems).isEmpty()
    }

    @Test
    fun `M keep protecting values W put() { reads keep coming }`() {
        // Given
        val testedCache = cacheOf(slots = 3)
        List(3) { Item(fakeItemSize) }.forEachIndexed { key, item -> testedCache.put(key, item) }
        // Every capture reads each value again, a little later than the one before.
        repeat(10) {
            fakeNowNs += ScanAwareCache.PROTECTION_TIME_NS / 2
            (0 until 3).forEach { key -> testedCache.get(key) }
        }

        // When
        val result = testedCache.put(10, Item(fakeItemSize))

        // Then
        assertThat(result).isFalse()
        assertThat(removedItems).isEmpty()
    }

    @Test
    fun `M keep serving cached values W get() { scans over more values than fit, time passing }`() {
        // Given
        val testedCache = cacheOf(slots = 3)

        // When
        val hitsPerScan = List(5) {
            fakeNowNs += CAPTURE_INTERVAL_NS
            (0 until 5).count { key ->
                (testedCache.get(key) != null).also { cached ->
                    if (!cached) testedCache.put(key, Item(fakeItemSize))
                }
            }
        }

        // Then
        assertThat(hitsPerScan).containsExactly(0, 3, 3, 3, 3)
    }

    @Test
    fun `M cache the new screen once protection ends W get() { repeated captures of entirely different values }`() {
        // Given
        val testedCache = cacheOf(slots = 3)
        val fakeOldItems = List(3) { Item(fakeItemSize) }
        fakeOldItems.forEachIndexed { key, item -> testedCache.put(key, item) }
        repeat(3) {
            fakeNowNs += CAPTURE_INTERVAL_NS
            fakeOldItems.indices.forEach { key -> testedCache.get(key) }
        }

        // When
        val hitsPerCapture = List(40) {
            fakeNowNs += CAPTURE_INTERVAL_NS
            (10 until 13).count { key ->
                (testedCache.get(key) != null).also { cached ->
                    if (!cached) testedCache.put(key, Item(fakeItemSize))
                }
            }
        }

        // Then
        val firstHit = hitsPerCapture.indexOfFirst { it > 0 }
        assertThat((firstHit + 1) * CAPTURE_INTERVAL_NS).isBetween(
            ScanAwareCache.PROTECTION_TIME_NS,
            ScanAwareCache.PROTECTION_TIME_NS + 3 * CAPTURE_INTERVAL_NS
        )
        assertThat(hitsPerCapture.take(firstHit)).containsOnly(0)
        assertThat(hitsPerCapture.drop(firstHit)).containsOnly(3)
        assertThat(removedItems).containsExactlyInAnyOrderElementsOf(fakeOldItems)
    }

    @Test
    fun `M serve every cached value W get() { captures inside the protection time, new value first }`() {
        // Given
        val testedCache = cacheOf(slots = 3)

        // When
        val hitsPerCapture = List(6) { capture ->
            fakeNowNs += ScanAwareCache.PROTECTION_TIME_NS - 1
            captureStartingWithNewValue(testedCache, newKey = 100 + capture)
        }

        // Then
        assertThat(hitsPerCapture.takeLast(4)).containsOnly(3)
    }

    @Test
    fun `M serve fewer cached values W get() { captures beyond the protection time, new value first }`() {
        // Given
        val testedCache = cacheOf(slots = 3)

        // When
        val hitsPerCapture = List(6) { capture ->
            fakeNowNs += ScanAwareCache.PROTECTION_TIME_NS
            captureStartingWithNewValue(testedCache, newKey = 100 + capture)
        }

        // Then
        assertThat(hitsPerCapture.takeLast(4).sum()).isLessThan(3 * 4)
    }

    private fun captureStartingWithNewValue(testedCache: ScanAwareCache<Int, Item>, newKey: Int): Int {
        if (testedCache.get(newKey) == null) testedCache.put(newKey, Item(fakeItemSize))
        return (0 until 5).count { key ->
            (testedCache.get(key) != null).also { cached ->
                if (!cached) testedCache.put(key, Item(fakeItemSize))
            }
        }
    }

    private fun cacheOf(slots: Int) = ScanAwareCache<Int, Item>(
        maxSize = slots * fakeItemSize,
        sizeOf = { it.size },
        onRemoved = { removedItems.add(it) },
        monotonicNanos = { fakeNowNs }
    )

    private class Item(val size: Int)

    private companion object {
        // Captures are debounced by 64 ms.
        const val CAPTURE_INTERVAL_NS = 64_000_000L
    }
}
