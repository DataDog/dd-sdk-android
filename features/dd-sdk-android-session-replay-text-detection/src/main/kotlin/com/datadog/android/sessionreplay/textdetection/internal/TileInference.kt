/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.textdetection.internal

import org.tensorflow.lite.Interpreter
import java.nio.ByteBuffer
import java.nio.ByteOrder

internal const val TILE_W = 384
internal const val TILE_H = 160
internal const val CHANNELS = 3
internal const val FLOAT_BYTES = 4

// A direct buffer in the byte order of the device, which is what LiteRT reads and writes. The callers are made by the
// detector's finder factory, which resolves a failure to Unavailable.
@Suppress("UnsafeThirdPartyFunctionCall")
internal fun directBuffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())

/** One forward pass of the text detection network over a tile. */
internal interface TileInference {

    /**
     * Runs the network on [input], [TILE_W] x [TILE_H] x [CHANNELS] floats, and writes [TILE_W] x [TILE_H] text
     * probabilities to [output]. Both are direct buffers.
     */
    fun run(input: ByteBuffer, output: ByteBuffer)

    fun close()
}

/**
 * [TileInference] on LiteRT, one thread, with the text detection model that the artifact ships as a Java resource:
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
        private const val MODEL_RESOURCE = "/com/datadog/android/sessionreplay/textdetection/db_text_detection.tflite"

        @Suppress("UnsafeThirdPartyFunctionCall") // The failures are handled by the detector that makes this.
        fun load(): LiteRtTileInference {
            val stream = LiteRtTileInference::class.java.getResourceAsStream(MODEL_RESOURCE)
                ?: error("The text detection model is missing from the artifact")
            val bytes = stream.use { it.readBytes() }
            val model = directBuffer(bytes.size)
            model.put(bytes)
            model.rewind()
            val interpreter = Interpreter(model, Interpreter.Options().setNumThreads(1))
            interpreter.resizeInput(0, intArrayOf(1, TILE_H, TILE_W, CHANNELS))
            interpreter.allocateTensors()
            return LiteRtTileInference(interpreter, model)
        }
    }
}
