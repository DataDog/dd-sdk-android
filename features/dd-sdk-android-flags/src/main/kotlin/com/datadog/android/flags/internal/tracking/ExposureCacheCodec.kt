/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.tracking

import com.datadog.android.api.InternalLogger
import com.datadog.android.core.internal.persistence.Deserializer
import com.datadog.android.flags.internal.model.ExposureCacheState
import com.google.gson.JsonParseException

/**
 * The persisted exposures of an [ExposureCache].
 *
 * @param scope identifies the Datadog configuration that the exposures were sent for.
 * @param entries the exposures, least recently used first.
 */
internal class ExposureCacheSnapshot(val scope: String, val entries: List<ExposureCacheEntry>)

/** Writes and reads an [ExposureCacheSnapshot] as an [ExposureCacheState]. */
internal class ExposureCacheCodec(
    private val internalLogger: InternalLogger
) : Deserializer<String, ExposureCacheSnapshot> {

    fun encode(snapshot: ExposureCacheSnapshot): String = ExposureCacheState(
        scope = snapshot.scope,
        entries = snapshot.entries.map { it.encode() }
    ).toJson().toString()

    /** Returns null for unreadable data. Like the browser SDK, it skips the entries that are not hashes. */
    override fun deserialize(model: String): ExposureCacheSnapshot? = try {
        val state = ExposureCacheState.fromJson(model)
        ExposureCacheSnapshot(state.scope, state.entries.mapNotNull { ExposureCacheEntry.decode(it) })
    } catch (e: JsonParseException) {
        logReadFailure(e)
        null
    } catch (e: UnsupportedOperationException) {
        // Gson throws it when an entry is an object instead of a string.
        logReadFailure(e)
        null
    }

    private fun logReadFailure(throwable: Throwable) {
        internalLogger.log(
            InternalLogger.Level.WARN,
            InternalLogger.Target.MAINTAINER,
            { READ_FAILED_MESSAGE },
            throwable
        )
    }

    internal companion object {
        internal const val READ_FAILED_MESSAGE = "Failed to read the persisted flag exposures; they are ignored"
    }
}
