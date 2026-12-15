/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import org.junit.jupiter.api.Assertions

// The verifier tests are shared with libdd-rc-mobile-spike, where they use JUnit 4.
// These functions keep the JUnit 4 argument order (message first) on top of JUnit 5.

internal fun assertEquals(expected: Any?, actual: Any?) = Assertions.assertEquals(expected, actual)
internal fun assertEquals(
    message: String,
    expected: Any?,
    actual: Any?
) = Assertions.assertEquals(expected, actual, message)
internal fun assertTrue(condition: Boolean) = Assertions.assertTrue(condition)
internal fun assertTrue(message: String, condition: Boolean) = Assertions.assertTrue(condition, message)
internal fun assertFalse(message: String, condition: Boolean) = Assertions.assertFalse(condition, message)
internal fun assertArrayEquals(expected: ByteArray, actual: ByteArray) = Assertions.assertArrayEquals(expected, actual)
internal fun fail(message: String): Nothing = Assertions.fail(message)
