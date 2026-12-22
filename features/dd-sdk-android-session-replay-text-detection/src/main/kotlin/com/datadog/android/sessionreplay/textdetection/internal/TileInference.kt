/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import android.content.res.AssetManager
import org.tensorflow.lite.Interpreter
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

internal const val TILE_W = 384
internal const val TILE_H = 160
internal const val CHANNELS = 3
internal const val FLOAT_BYTES = 4

// A direct buffer in the byte order of the device, which is what LiteRT reads and writes. The callers are made by the
// detector's finder factory, which resolves a failure to Unavailable.
@Suppress("UnsafeThirdPartyFunctionCall")
internal fun directBuffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

// Runs [block] on this resource and closes the resource if the block throws, so that one that was made but never
// handed on is not left open until the finalizer finds it. Closing is the cleanup of a failure that is on its way out.
@Suppress("UnsafeThirdPartyFunctionCall")
internal inline fun <T : AutoCloseable, R> T.closeOnFailure(block: (T) -> R): R {
    var succeeded = false
    try {
        return block(this).also { succeeded = true }
    } finally {
        if (!succeeded) close()
    }
}

private const val READ_CHUNK_BYTES = 16 * 1024
private const val MODEL_ASSET_PATH = "com/datadog/android/sessionreplay/textdetection/db_text_detection.tflite"

/**
 * Maps the model read-only from the APK, keeping the mapping valid after its file descriptors close.
 * Compressed assets and failed mappings retain the streaming loader, so custom APK compression does not
 * disable text detection. A failure of that fallback reaches the detector's finder factory.
 */
@Suppress("UnsafeThirdPartyFunctionCall") // The detector handles failures when it creates the finder.
internal fun loadModelBuffer(assetManager: AssetManager): ByteBuffer = try {
    assetManager.openFd(MODEL_ASSET_PATH).use { descriptor ->
        descriptor.createInputStream().use { stream ->
            stream.channel.map(FileChannel.MapMode.READ_ONLY, descriptor.startOffset, descriptor.declaredLength)
        }
    }
} catch (@Suppress("SwallowedException") e: IOException) {
    assetManager.open(MODEL_ASSET_PATH).use { readIntoDirectBuffer(it, it.available()) }
}

/**
 * Reads [stream] to its end into a direct buffer that holds exactly its bytes, in chunks, so that no array of the
 * whole content is made on the Java heap, where it would stay as garbage until the next collection. [sizeHint] is
 * what the caller expects the stream to hold: a buffer of that size is filled without growing, one that turns out too
 * small is grown, and one that turns out too large is copied once into a buffer of the right size, as LiteRT reads
 * the whole capacity of a model buffer. The buffer is returned rewound. Does not close [stream]. A failure to read
 * reaches the caller, which is the detector's finder factory, where it resolves to Unavailable.
 */
@Suppress("UnsafeThirdPartyFunctionCall")
internal fun readIntoDirectBuffer(stream: InputStream, sizeHint: Int): ByteBuffer {
    val chunk = ByteArray(READ_CHUNK_BYTES)
    var buffer = directBuffer(maxOf(sizeHint, READ_CHUNK_BYTES))
    while (true) {
        val read = stream.read(chunk)
        if (read < 0) break
        if (buffer.remaining() < read) {
            val bigger = directBuffer(maxOf(buffer.capacity() * 2, buffer.position() + read))
            buffer.flip()
            buffer = bigger.put(buffer)
        }
        buffer.put(chunk, 0, read)
    }
    if (buffer.position() == buffer.capacity()) return buffer.also { it.rewind() }
    val exact = directBuffer(buffer.position())
    buffer.flip()
    return exact.put(buffer).also { it.rewind() }
}

/** One forward pass of the text detection network over a tile. */
internal interface TileInference : AutoCloseable {

    /**
     * Runs the network on [input], [TILE_W] x [TILE_H] x [CHANNELS] floats, and writes [TILE_W] x [TILE_H] text
     * probabilities to [output]. Both are direct buffers.
     */
    fun run(input: ByteBuffer, output: ByteBuffer)
}

/**
 * [TileInference] on LiteRT, one thread, with the text detection model that the artifact ships as an Android asset:
 * the PP-OCRv3 text detection network of PaddleOCR, under the Apache License 2.0, taken from the ONNX file of the
 * OpenCV Zoo, converted to TFLite with onnx2tf 2.6.9 and rewritten with float32 weights, as the CPU kernels of LiteRT
 * cannot prepare float16 ones. Making it loads LiteRT's native library, which fails with an [UnsatisfiedLinkError] on
 * a device that cannot run it.
 */
internal class LiteRtTileInference private constructor(
    private val interpreter: Interpreter,
    // The interpreter reads the model for as long as it lives, so it is kept reachable here.
    @Suppress("UnusedPrivateProperty") private val model: ByteBuffer
) : TileInference {

    override fun run(input: ByteBuffer, output: ByteBuffer) {
        interpreter.run(input, output)
    }

    @Suppress("UnsafeThirdPartyFunctionCall") // The detector closes it quietly.
    override fun close() {
        interpreter.close()
    }

    internal companion object {
        @Suppress("UnsafeThirdPartyFunctionCall") // The failures are handled by the detector that makes this.
        fun load(assetManager: AssetManager): LiteRtTileInference {
            val model = loadModelBuffer(assetManager)
            return Interpreter(model, Interpreter.Options().setNumThreads(1)).closeOnFailure { interpreter ->
                interpreter.resizeInput(0, intArrayOf(1, TILE_H, TILE_W, CHANNELS))
                interpreter.allocateTensors()
                LiteRtTileInference(interpreter, model)
            }
        }
    }
}
