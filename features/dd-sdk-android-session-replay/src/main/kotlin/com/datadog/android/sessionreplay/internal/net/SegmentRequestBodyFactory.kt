/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.google.gson.JsonArray
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.OutputStream

internal class SegmentRequestBodyFactory(
    private val compressor: BytesCompressor = BytesCompressor()
) {

    @Suppress("UnsafeThirdPartyFunctionCall") // Caught in the caller
    fun create(serializedSegments: List<SerializedSegment>): RequestBody {
        val multipartBody = MultipartBody.Builder().setType(MultipartBody.FORM)
        val metadata = JsonArray()
        serializedSegments.forEachIndexed { index, serializedSegment ->
            val compressedSegment = compressor.compressStream { outputStream ->
                writeSegment(serializedSegment, outputStream)
            }
            val segmentAsJson = serializedSegment.segment.toJson().asJsonObject.apply {
                addProperty(COMPRESSED_SEGMENT_SIZE_FORM_KEY, compressedSegment.data.size)
                addProperty(RAW_SEGMENT_SIZE_FORM_KEY, compressedSegment.rawSize)
            }
            multipartBody.addFormDataPart(
                name = SEGMENT_DATA_FORM_KEY,
                filename = "${BINARY_FILENAME_PREFIX}$index",
                body = compressedSegment.data.toRequestBodyWithBoundedWrites(CONTENT_TYPE_BINARY_TYPE)
            )
            metadata.add(segmentAsJson)
        }

        multipartBody.addFormDataPart(
            name = EVENT_NAME_FORM_KEY,
            filename = BLOB_FILENAME,
            body = metadata.toString().toRequestBody(CONTENT_TYPE_JSON_TYPE)
        )

        return multipartBody.build()
    }

    /**
     * Copies the serialized records as they are into the segment JSON, since parsing them would
     * take a lot of memory.
     */
    @Suppress("UnsafeThirdPartyFunctionCall") // Caught in the caller
    private fun writeSegment(serializedSegment: SerializedSegment, outputStream: OutputStream) {
        val segmentWithoutRecords = serializedSegment.segment.toJson().asJsonObject.apply {
            remove(BatchesToSegmentsMapper.RECORDS_KEY)
        }
        val segmentStart = segmentWithoutRecords.toString().removeSuffix("}") +
            ",\"${BatchesToSegmentsMapper.RECORDS_KEY}\":["
        outputStream.write(segmentStart.toByteArray(Charsets.UTF_8))
        serializedSegment.records.forEachIndexed { index, record ->
            if (index > 0) outputStream.write(','.code)
            outputStream.write(record.source, record.startIndex, record.endIndex - record.startIndex)
        }
        // because of the way the compressed segments are concatenated in order to be
        // decompressed when retrieved by the player,
        // we need to add a new line at the end of each segment
        outputStream.write("]}\n".toByteArray(Charsets.UTF_8))
    }

    companion object {
        internal const val BINARY_FILENAME_PREFIX = "file"
        internal const val BLOB_FILENAME = "blob"
        internal const val EVENT_NAME_FORM_KEY = "event"
        internal const val RAW_SEGMENT_SIZE_FORM_KEY = "raw_segment_size"
        internal const val COMPRESSED_SEGMENT_SIZE_FORM_KEY = "compressed_segment_size"
        internal const val SEGMENT_DATA_FORM_KEY = "segment"
        internal val CONTENT_TYPE_BINARY_TYPE = "application/octet-stream".toMediaTypeOrNull()
        internal val CONTENT_TYPE_JSON_TYPE = "application/json".toMediaTypeOrNull()
    }
}
