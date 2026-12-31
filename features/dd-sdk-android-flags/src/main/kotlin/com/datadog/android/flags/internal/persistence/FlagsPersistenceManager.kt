/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.persistence

import com.datadog.android.api.InternalLogger
import com.datadog.android.api.storage.datastore.DataStoreHandler
import com.datadog.android.api.storage.datastore.DataStoreReadCallback
import com.datadog.android.api.storage.datastore.DataStoreWriteCallback
import com.datadog.android.core.persistence.datastore.DataStoreContent
import com.datadog.android.flags.ExperimentationOptOutMode
import com.datadog.android.flags.internal.diagnostics.FlagsDebugEvent
import com.datadog.android.flags.internal.diagnostics.FlagsDebugField
import com.datadog.android.flags.internal.diagnostics.FlagsDebugLogger
import com.datadog.android.flags.internal.diagnostics.NoOpFlagsDebugLogger
import com.datadog.android.flags.internal.model.FlagKeyObfuscation
import com.datadog.android.flags.internal.model.FlagsStateEntry
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.selection.CanonicalFlagSelection
import com.datadog.android.flags.model.EvaluationContext

internal class FlagsPersistenceManager(
    private val dataStore: DataStoreHandler,
    instanceName: String,
    private val flagSelection: CanonicalFlagSelection?,
    private val internalLogger: InternalLogger,
    experimentationOptOutMode: ExperimentationOptOutMode = ExperimentationOptOutMode.DISABLED,
    private val responseSigningCacheScope: String? = null,
    observeSigning: Boolean = false,
    private val debugLogger: FlagsDebugLogger = NoOpFlagsDebugLogger(),
    onStateLoaded: (FlagsStateEntry?) -> Unit
) {
    private val serializer = FlagsStateSerializer(internalLogger)
    private val deserializer = FlagsStateDeserializer(internalLogger)

    // SDK versions without flag selection read only the unselected key for their opt-out mode and ignore the
    // flagSelection field, so selected state uses its own key and is never read by them as a full configuration.
    private val unselectedStateKey =
        stateKey(instanceName, experimentationOptOutMode, selected = false, observeSigning = observeSigning)
    private val selectedStateKey =
        stateKey(instanceName, experimentationOptOutMode, selected = true, observeSigning = observeSigning)
    private val flagsStateKey: String = if (flagSelection == null) unselectedStateKey else selectedStateKey
    private val staleStateKey: String = if (flagSelection == null) selectedStateKey else unselectedStateKey

    init {
        // One persisted state per instance: changing to or from a selection discards the other key's state.
        dataStore.removeValue(staleStateKey)
        loadFlagsState(onStateLoaded)
    }

    internal fun saveFlagsState(
        context: EvaluationContext,
        flags: Map<String, PrecomputedFlag>,
        currentTimestamp: Long,
        callback: DataStoreWriteCallback? = null,
        obfuscation: FlagKeyObfuscation? = null,
        observeFullEvaluationData: Boolean = false
    ) {
        val entry = FlagsStateEntry(
            evaluationContext = context,
            flags = flags,
            lastUpdateTimestamp = currentTimestamp,
            obfuscation = obfuscation,
            observeFullEvaluationData = observeFullEvaluationData,
            flagSelection = flagSelection,
            responseSigningCacheScope = responseSigningCacheScope
        )

        dataStore.setValue(
            key = flagsStateKey,
            data = entry,
            serializer = serializer,
            callback = callback
        )
    }

    private fun loadFlagsState(onStateLoaded: (FlagsStateEntry?) -> Unit) {
        dataStore.value(
            key = flagsStateKey,
            deserializer = deserializer,
            callback = object : DataStoreReadCallback<FlagsStateEntry> {
                override fun onSuccess(dataStoreContent: DataStoreContent<FlagsStateEntry>?) {
                    val loadedState = dataStoreContent?.data
                    if (loadedState == null) {
                        debugLogger.event(FlagsDebugEvent.CACHE_READ_COMPLETED) {
                            mapOf(FlagsDebugField.CACHE to DEBUG_CACHE_NAME, "outcome" to "miss")
                        }
                    }
                    onStateLoaded(loadedState)
                }

                override fun onFailure() {
                    internalLogger.log(
                        InternalLogger.Level.WARN,
                        InternalLogger.Target.MAINTAINER,
                        { "No persisted flags state found or failed to load" }
                    )
                    debugLogger.event(FlagsDebugEvent.CACHE_READ_FAILED) {
                        mapOf(FlagsDebugField.CACHE to DEBUG_CACHE_NAME)
                    }
                    onStateLoaded(null)
                }
            }
        )
    }

    companion object {
        internal const val DEBUG_CACHE_NAME = "assignments"

        // The OBSERVE namespace comes before "state-", so no client name can produce an OBSERVE key.
        internal fun stateKey(
            instanceName: String,
            mode: ExperimentationOptOutMode,
            selected: Boolean,
            observeSigning: Boolean = false
        ): String {
            val selection = if (selected) "selection-" else ""
            val modePart = when (mode) {
                ExperimentationOptOutMode.DISABLED -> ""
                ExperimentationOptOutMode.IMMEDIATE -> "immediate-v1-"
                ExperimentationOptOutMode.FUTURE_EXPERIMENTS_ONLY -> "future-v1-"
            }
            val signingPart = if (observeSigning) OBSERVE_SIGNING_NAMESPACE else ""
            return "flags-$selection$modePart${signingPart}state-$instanceName"
        }

        private const val OBSERVE_SIGNING_NAMESPACE = "signing-v1-observe-"
    }
}
