/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.sessionreplay.forge.ForgeConfigurator
import com.datadog.android.sessionreplay.model.MobileSegment
import com.google.gson.JsonArray
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import okhttp3.MultipartBody
import okhttp3.MultipartBody.Part
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.ByteArrayOutputStream
import java.io.OutputStream

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(ForgeConfigurator::class)
internal class SegmentRequestBodyFactoryTest {

    private lateinit var testedRequestBodyFactory: SegmentRequestBodyFactory

    @Mock
    lateinit var mockCompressor: BytesCompressor

    lateinit var fakeGroupedSegments: List<Pair<MobileSegment, JsonObject>>

    lateinit var fakeCompressedData: List<ByteArray>

    private val capturedRawSegments: MutableList<ByteArray> = mutableListOf()

    @BeforeEach
    fun `set up`(forge: Forge) {
        fakeGroupedSegments = forge.aList(size = forge.anInt(min = 1, max = 10)) {
            val segment = forge.getForgery<MobileSegment>()
            val json = forge.getForgery<JsonObject>()
            Pair(segment, json)
        }
        fakeCompressedData = fakeGroupedSegments.map { forge.aString().toByteArray() }
        capturedRawSegments.clear()
        whenever(mockCompressor.compressStream(any())).thenAnswer { invocation ->
            val writeInput = invocation.getArgument<(OutputStream) -> Unit>(0)
            val rawBuffer = ByteArrayOutputStream()
            writeInput(rawBuffer)
            val rawBytes = rawBuffer.toByteArray()
            val index = capturedRawSegments.size
            capturedRawSegments.add(rawBytes)
            BytesCompressor.CompressedData(
                data = fakeCompressedData[index],
                rawSize = rawBytes.size
            )
        }
        testedRequestBodyFactory = SegmentRequestBodyFactory(mockCompressor)
    }

    @Test
    fun `M return a multipart body W create`() {
        // Given
        val expectedRawSegments = fakeGroupedSegments.map { pair ->
            (pair.second.toString() + "\n").toByteArray()
        }
        val expectedFormMetadata = fakeGroupedSegments
            .mapIndexed { index, pair ->
                pair.first.toJson().asJsonObject.apply {
                    addProperty(
                        SegmentRequestBodyFactory.COMPRESSED_SEGMENT_SIZE_FORM_KEY,
                        fakeCompressedData[index].size
                    )
                    addProperty(
                        SegmentRequestBodyFactory.RAW_SEGMENT_SIZE_FORM_KEY,
                        expectedRawSegments[index].size
                    )
                }
            }.fold(JsonArray()) { acc, element ->
                acc.add(element)
                acc
            }

        // When
        val body = testedRequestBodyFactory.create(fakeGroupedSegments)

        // Then
        assertThat(capturedRawSegments).hasSize(expectedRawSegments.size)
        capturedRawSegments.forEachIndexed { index, rawBytes ->
            assertThat(rawBytes).isEqualTo(expectedRawSegments[index])
        }
        assertThat(body).isInstanceOf(MultipartBody::class.java)
        val multipartBody = body as MultipartBody
        assertThat(multipartBody.type).isEqualTo(MultipartBody.FORM)
        val parts = multipartBody.parts
        val compressedSegmentParts = fakeCompressedData.mapIndexed { index, bytes ->
            Part.createFormData(
                SegmentRequestBodyFactory.SEGMENT_DATA_FORM_KEY,
                "${SegmentRequestBodyFactory.BINARY_FILENAME_PREFIX}$index",
                bytes.toRequestBody(SegmentRequestBodyFactory.CONTENT_TYPE_BINARY_TYPE)
            )
        }
        val metadataPart = Part.createFormData(
            SegmentRequestBodyFactory.EVENT_NAME_FORM_KEY,
            filename = SegmentRequestBodyFactory.BLOB_FILENAME,
            expectedFormMetadata.toString()
                .toRequestBody(SegmentRequestBodyFactory.CONTENT_TYPE_JSON_TYPE)
        )

        assertThat(parts)
            .usingElementComparator { first, second ->
                val headersEval = first.headers == second.headers
                val bodyEval = first.body.toByteArray().contentEquals(second.body.toByteArray())
                if (headersEval && bodyEval) {
                    0
                } else {
                    -1
                }
            }
            .containsExactlyInAnyOrder(
                *compressedSegmentParts.toTypedArray(),
                metadataPart
            )
    }

    @Test
    fun `M stream exact json formatting W create() { multi-flush special characters, nulls, and unicode }`(
        @Forgery fakeSegment: MobileSegment,
        forge: Forge
    ) {
        // Given
        val factoryWithRealCompressor = SegmentRequestBodyFactory(BytesCompressor())
        val specialJson = JsonObject().apply {
            addProperty("html", "<div attr='a&b=c'>hello</div>")
            add("nullable", JsonNull.INSTANCE)
            addProperty("unicode", "こんにちは 🚀 café")
            addProperty("number", -42.5)
            // Exceed both the 8 KiB BufferedWriter buffer and 16 KiB Deflater chunk buffer
            // so mid-stream flushing and multi-byte UTF-8 boundary encoding are exercised.
            add(
                "records",
                JsonArray().apply {
                    repeat(MULTI_FLUSH_RECORD_COUNT) { index ->
                        add(
                            JsonObject().apply {
                                addProperty("index", index)
                                addProperty(
                                    "text",
                                    "<item id='$index'>こんにちは🚀&value=" +
                                        "${forge.anAlphaNumericalString(size = 64)}</item>"
                                )
                                add("optional", JsonNull.INSTANCE)
                            }
                        )
                    }
                }
            )
        }
        val expectedRawBytes = (specialJson.toString() + "\n").toByteArray()

        // When
        val body = factoryWithRealCompressor.create(listOf(Pair(fakeSegment, specialJson)))

        // Then
        assertThat(expectedRawBytes.size).isGreaterThan(MIN_MULTI_FLUSH_BYTES)
        assertThat(body).isInstanceOf(MultipartBody::class.java)
        val multipartBody = body as MultipartBody
        val compressedSegmentBytes = multipartBody.parts[0].body.toByteArray()
        val metadataJson = JsonParser.parseString(
            String(multipartBody.parts[1].body.toByteArray(), Charsets.UTF_8)
        ).asJsonArray[0].asJsonObject

        assertThat(inflateCompressedBytes(compressedSegmentBytes)).isEqualTo(expectedRawBytes)
        assertThat(
            metadataJson.get(SegmentRequestBodyFactory.RAW_SEGMENT_SIZE_FORM_KEY).asInt
        ).isEqualTo(expectedRawBytes.size)
        assertThat(
            metadataJson.get(SegmentRequestBodyFactory.COMPRESSED_SEGMENT_SIZE_FORM_KEY).asInt
        ).isEqualTo(compressedSegmentBytes.size)
    }

    @Test
    fun `M throw W create() { mockCompressor throws }`(@Forgery fakeException: Exception) {
        // Given
        whenever(mockCompressor.compressStream(any())).thenThrow(fakeException)

        // Then
        assertThatThrownBy { testedRequestBodyFactory.create(fakeGroupedSegments) }
            .isEqualTo(fakeException)
    }

    private fun RequestBody.toByteArray(): ByteArray {
        val buffer = Buffer()
        writeTo(buffer)
        return buffer.readByteArray()
    }

    companion object {
        private const val MULTI_FLUSH_RECORD_COUNT = 250
        private const val MIN_MULTI_FLUSH_BYTES = 16 * 1024
    }
}
