/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.utils

/**
 * A cache bounded by size, for values that a scan reads in the same order every time, such as the snapshots of the
 * icons of a screen at every capture. When a scan reads more values than fit, evicting the least recently used one
 * evicts the value the next scan needs first, so none of them is ever found. So a value read during the current scan
 * is not evicted, and a value that cannot fit without evicting one is not cached. A scan ends when a value read
 * during it is read again.
 * A value is only protected for [PROTECTION_TIME_NS] after it was read. Once a screen is left nothing reads its values
 * again, so they would otherwise keep the next screen out of the cache for good.
 *
 * Not thread safe.
 */
internal class ScanAwareCache<K : Any, V : Any>(
    private val maxSize: Int,
    private val sizeOf: (V) -> Int,
    private val onRemoved: (V) -> Unit,
    private val monotonicNanos: () -> Long = { systemNanoTime() }
) {
    private val entries = HashMap<K, Entry<K, V>>()
    private var totalSize = 0
    private var scan = 0L
    private var clock = 0L

    fun get(key: K): V? {
        val entry = entries[key] ?: return null
        if (entry.scan == scan) {
            scan++
        }
        entry.scan = scan
        entry.lastUsed = ++clock
        entry.readAtNanos = monotonicNanos()
        return entry.value
    }

    /**
     * Replaces any value cached for [key].
     * @return false when the value was not cached, because making room needs the eviction of values read during
     * the current scan or the value is larger than the cache
     */
    fun put(key: K, value: V): Boolean {
        remove(key)
        val size = sizeOf(value)
        if (!makeRoom(size)) {
            return false
        }
        entries[key] = Entry(key, value, size, scan, ++clock, monotonicNanos())
        totalSize += size
        return true
    }

    /**
     * Evicts the least recently used values, including the ones read during the current scan, until the cache
     * holds at most [size].
     */
    fun trimToSize(size: Int) {
        while (totalSize > size) {
            val victim = leastRecentlyUsed(evictableOnly = false) ?: break
            remove(victim.key)
        }
    }

    private fun makeRoom(size: Int): Boolean {
        val missing = totalSize + size - maxSize
        return missing <= 0 || evict(missing)
    }

    // Evicts nothing unless the values that may be evicted free enough room.
    private fun evict(missing: Int): Boolean {
        if (evictableSize() < missing) {
            return false
        }
        var freed = 0
        while (freed < missing) {
            val victim = leastRecentlyUsed(evictableOnly = true) ?: break
            remove(victim.key)
            freed += victim.size
        }
        return freed >= missing
    }

    private fun evictableSize(): Int {
        val now = monotonicNanos()
        var evictableSize = 0
        for (entry in entries.values) {
            if (!isProtected(entry, now)) {
                evictableSize += entry.size
            }
        }
        return evictableSize
    }

    private fun leastRecentlyUsed(evictableOnly: Boolean): Entry<K, V>? {
        val now = monotonicNanos()
        var victim: Entry<K, V>? = null
        for (entry in entries.values) {
            val mayEvict = !evictableOnly || !isProtected(entry, now)
            if (mayEvict && (victim == null || entry.lastUsed < victim.lastUsed)) {
                victim = entry
            }
        }
        return victim
    }

    private fun isProtected(entry: Entry<K, V>, now: Long): Boolean =
        entry.scan == scan && now - entry.readAtNanos < PROTECTION_TIME_NS

    private fun remove(key: K) {
        val entry = entries.remove(key) ?: return
        totalSize -= entry.size
        onRemoved(entry.value)
    }

    private class Entry<K, V>(
        val key: K,
        val value: V,
        val size: Int,
        var scan: Long,
        var lastUsed: Long,
        var readAtNanos: Long
    )

    internal companion object {
        // Captures are at least 64 ms apart while the screen changes, so this keeps the values of a screen that is
        // shown through slow captures, and still releases a screen that was left within a couple of seconds.
        const val PROTECTION_TIME_NS = 2_000_000_000L
    }
}

// The cache takes its time as a parameter, so tests control it. Nothing in the Compose module has a TimeProvider to
// pass it.
@Suppress("PreferTimeProvider")
private fun systemNanoTime(): Long = System.nanoTime()
