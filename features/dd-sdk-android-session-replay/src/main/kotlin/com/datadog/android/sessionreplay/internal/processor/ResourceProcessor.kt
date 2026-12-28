/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.processor

import com.datadog.android.sessionreplay.internal.resources.ResourceDataStoreManager
import com.datadog.android.sessionreplay.internal.storage.ResourcesWriter
import com.datadog.tools.annotation.NoOpImplementation

@NoOpImplementation
internal fun interface ResourceProcessor {
    fun process(identifier: String, data: ByteArray, mimeType: String?)
}

internal interface ImageResourceProcessor : ResourceProcessor {
    fun processImage(identifier: String, data: ByteArray, mimeType: String?, onResult: (Boolean) -> Unit)
}

internal fun ResourceProcessor.processImage(
    identifier: String,
    data: ByteArray,
    mimeType: String?,
    onResult: (Boolean) -> Unit
) {
    if (this is ImageResourceProcessor) processImage(identifier, data, mimeType, onResult) else onResult(false)
}

internal interface AdmittingResourceProcessor : ResourceProcessor {
    fun tryProcess(identifier: String, data: ByteArray, mimeType: String?, onReady: () -> Unit): Boolean
}

internal fun ResourceProcessor.tryProcess(
    identifier: String,
    data: ByteArray,
    mimeType: String?,
    onReady: () -> Unit
): Boolean {
    if (this is AdmittingResourceProcessor) return tryProcess(identifier, data, mimeType, onReady)
    process(identifier, data, mimeType)
    return true
}

internal class DefaultResourceProcessor(
    private val resourceDataStoreManager: ResourceDataStoreManager,
    private val resourcesWriter: ResourcesWriter
) : ImageResourceProcessor, AdmittingResourceProcessor {

    override fun process(identifier: String, data: ByteArray, mimeType: String?) {
        process(identifier, data, mimeType, image = false, onResult = {})
    }

    override fun tryProcess(identifier: String, data: ByteArray, mimeType: String?, onReady: () -> Unit): Boolean {
        if (resourceDataStoreManager.isPreviouslySentResource(identifier)) return true
        return resourcesWriter.tryWrite(EnrichedResource(data, identifier, mimeType), onResult = {
            if (it) resourceDataStoreManager.markResourceAsSentIfNew(identifier)
        }, onReady)
    }

    override fun processImage(identifier: String, data: ByteArray, mimeType: String?, onResult: (Boolean) -> Unit) {
        process(identifier, data, mimeType, image = true, onResult)
    }

    private fun process(
        identifier: String,
        data: ByteArray,
        mimeType: String?,
        image: Boolean,
        onResult: (Boolean) -> Unit
    ) {
        if (resourceDataStoreManager.isPreviouslySentResource(identifier)) {
            onResult(true)
            return
        }
        val resource = EnrichedResource(data, identifier, mimeType)
        val complete: (Boolean) -> Unit = { success ->
            try {
                if (success) resourceDataStoreManager.markResourceAsSentIfNew(identifier)
            } finally {
                onResult(success)
            }
        }
        if (image) resourcesWriter.writeImage(resource, complete) else resourcesWriter.write(resource, complete)
    }
}
