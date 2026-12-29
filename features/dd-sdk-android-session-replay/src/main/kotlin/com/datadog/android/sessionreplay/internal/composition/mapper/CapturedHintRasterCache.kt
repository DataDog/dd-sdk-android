/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.composition.mapper

import android.graphics.Bitmap
import androidx.annotation.WorkerThread
import com.datadog.android.internal.sessionreplay.composition.CapturedIdentity
import com.datadog.android.internal.sessionreplay.composition.RumViewIdentityScope
import com.datadog.android.sessionreplay.internal.composition.CaptureWorkToken

/** Construction-worker cache of immutable owned glyph pixels, never Views or unfiltered text. */
internal class CapturedHintRasterCache(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    private val maxEntries = maxEntries.coerceAtLeast(1)
    private val entries = linkedMapOf<CapturedIdentity, Entry>()
    private var scope: RumViewIdentityScope? = null
    private var bytes = 0L
    private var accessSequence = 0L

    @WorkerThread
    @Suppress("ReturnCount") // Expiry, hits and bounded admission all avoid unnecessary raster work.
    fun resolve(
        owner: CapturedIdentity,
        key: Any,
        keyBytes: Long,
        token: CaptureWorkToken,
        render: () -> Bitmap?
    ): Bitmap? {
        if (!token.isValid()) return null
        if (scope != owner.scope) {
            entries.clear()
            bytes = 0L
            accessSequence = 0L
            scope = owner.scope
        }
        val access = ++accessSequence
        val previous = entries.remove(owner)
        if (previous != null) {
            bytes -= previous.bytes
            if (previous.key == key) {
                entries[owner] = previous.copy(lastAccess = access)
                bytes += previous.bytes
                return if (token.isValid()) previous.bitmap else null
            }
        }
        val bitmap = render() ?: return null
        if (!token.isValid()) return null
        val weight = bitmap.allocationByteCount.toLong() + keyBytes.coerceAtLeast(0L)
        if (weight > maxBytes) return bitmap
        while (entries.size >= maxEntries || bytes + weight > maxBytes) {
            val oldest = entries.entries.firstOrNull() ?: return bitmap
            // Protect a recently used working set: plain LRU thrashes for fixed-order N+1 hints.
            // Owners absent from that working set age out, including after navigation/replacement.
            if (access - oldest.value.lastAccess <= entries.size) return bitmap
            entries.remove(oldest.key)
            bytes -= oldest.value.bytes
        }
        entries[owner] = Entry(key, bitmap, weight, access)
        bytes += weight
        return bitmap
    }

    private data class Entry(val key: Any, val bitmap: Bitmap, val bytes: Long, val lastAccess: Long)

    private companion object {
        const val DEFAULT_MAX_BYTES = 8L * 1024 * 1024
        const val DEFAULT_MAX_ENTRIES = 64
    }
}
