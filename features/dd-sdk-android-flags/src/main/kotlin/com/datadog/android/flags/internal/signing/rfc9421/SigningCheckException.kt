/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.rfc9421

/**
 * A bounded validation failure with its rule code (see [ResponseSigningV1]). It never leaves [ResponseSigningV1]:
 * [ResponseSigningV1.verifyResponse] returns it as [ResponseResult.Rejected].
 */
internal class SigningCheckException(val rule: String, cause: Throwable? = null) :
    IllegalArgumentException("Invalid response signing input: $rule", cause)

@Suppress("ThrowingInternalException") // ResponseSigningV1.verifyResponse catches this bounded validation failure.
internal fun v1Failure(rule: String, cause: Throwable? = null): Nothing = throw SigningCheckException(rule, cause)

internal fun v1Check(condition: Boolean, rule: String) {
    if (!condition) v1Failure(rule)
}
