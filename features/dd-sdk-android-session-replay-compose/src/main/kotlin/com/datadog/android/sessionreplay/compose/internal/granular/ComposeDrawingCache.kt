/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.compose.internal.granular

import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import java.lang.ref.WeakReference

/**
 * Reuses drawing recordings across captures. A recording depends on the draw callback (the [Modifier] instance), the
 * size, density and layout direction it was recorded at, and the snapshot states the callback read. It is reused only
 * while each of those states still holds the value it had at that time, which is when Compose itself would not run the
 * callback again. Modifiers, states and their values are held weakly, so the cache never keeps UI objects alive.
 * Called only on the UI thread.
 */
internal class ComposeDrawingCache(maxEntries: Int = MAX_ENTRIES) {

    internal class Key(
        modifier: Modifier,
        private val width: Int,
        private val height: Int,
        density: Density,
        private val direction: LayoutDirection
    ) {
        // A weak reference to a live modifier and the raw bits of a float cannot throw.
        @Suppress("UnsafeThirdPartyFunctionCall")
        private val modifierRef = WeakReference(modifier)

        @Suppress("UnsafeThirdPartyFunctionCall")
        private val densityBits = density.density.toRawBits()

        @Suppress("UnsafeThirdPartyFunctionCall")
        private val fontScaleBits = density.fontScale.toRawBits()
        private val hash = (
            (
                ((System.identityHashCode(modifier) * HASH_PRIME + width) * HASH_PRIME + height) * HASH_PRIME +
                    densityBits
                ) * HASH_PRIME + fontScaleBits
            ) * HASH_PRIME + direction.ordinal

        override fun hashCode(): Int = hash

        override fun equals(other: Any?): Boolean {
            if (other !is Key) return false
            val modifier = modifierRef.get()
            return modifier != null && modifier === other.modifierRef.get() &&
                width == other.width && height == other.height &&
                densityBits == other.densityBits && fontScaleBits == other.fontScaleBits &&
                direction == other.direction
        }

        private companion object {
            const val HASH_PRIME = 31
        }
    }

    /** The states one recording read; it can be cached only when every object it read is a [State]. */
    internal class Reads {
        val states = ArrayList<State<*>>()

        var cacheable = true
            private set

        @Suppress("UnsafeThirdPartyFunctionCall") // Owned list, at most MAX_STATES entries.
        fun add(read: Any) {
            if (!cacheable) return
            if (read !is State<*>) {
                cacheable = false
            } else if (states.none { it === read }) {
                if (states.size >= MAX_STATES) cacheable = false else states.add(read)
            }
        }
    }

    internal class Entry(val drawing: ResolvedComposeDrawing?, states: List<State<*>>) {
        @Suppress("UnsafeThirdPartyFunctionCall") // Weak references to live states.
        private val stateRefs = states.map { WeakReference<State<*>>(it) }

        @Suppress("UnsafeThirdPartyFunctionCall") // Weak references to live values.
        private val valueRefs = states.map { state -> state.value?.let { WeakReference(it) } }

        /** A state that is gone, or whose value is gone, counts as changed. Reading a state can run application code. */
        @Suppress("ReturnCount")
        fun isCurrent(): Boolean {
            try {
                for (index in stateRefs.indices) {
                    if (!isUnchanged(stateRefs[index].get(), valueRefs[index])) return false
                }
            } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
                return false
            }
            return true
        }

        private fun isUnchanged(state: State<*>?, recorded: WeakReference<Any>?): Boolean = when {
            state == null -> false
            recorded == null -> state.value == null
            else -> recorded.get().let { it != null && it == state.value }
        }
    }

    private class LeastRecentlyUsed(private val maxEntries: Int) :
        LinkedHashMap<Key, Entry>(INITIAL_CAPACITY, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?): Boolean = size > maxEntries
    }

    private val entries = LeastRecentlyUsed(maxEntries)

    /** The recording made for [key], or null when there is none or a state it read has changed. */
    fun get(key: Key): Entry? {
        val entry = entries[key]
        if (entry != null && !entry.isCurrent()) {
            entries.remove(key)
            return null
        }
        return entry
    }

    fun put(key: Key, drawing: ResolvedComposeDrawing?, reads: Reads) {
        if (!reads.cacheable) return
        val entry = try {
            Entry(drawing, reads.states)
        } catch (@Suppress("TooGenericExceptionCaught") _: Exception) {
            return
        }
        entries[key] = entry
    }

    private companion object {
        const val MAX_ENTRIES = 256
        const val MAX_STATES = 16
        const val INITIAL_CAPACITY = 16
        const val LOAD_FACTOR = 0.75f
    }
}
