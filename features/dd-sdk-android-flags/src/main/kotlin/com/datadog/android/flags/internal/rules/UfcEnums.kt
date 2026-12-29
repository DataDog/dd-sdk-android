/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

// Protobuf enums are open: a value unknown to this SDK version is kept, so each enum wraps its raw value.

/** `VariationType`. */
@JvmInline
internal value class UfcVariationType(val value: Int) {
    internal companion object {
        val UNSPECIFIED: UfcVariationType = UfcVariationType(0)
        val STRING: UfcVariationType = UfcVariationType(1)
        val INTEGER: UfcVariationType = UfcVariationType(2)
        val NUMERIC: UfcVariationType = UfcVariationType(3)
        val BOOLEAN: UfcVariationType = UfcVariationType(4)
        val JSON: UfcVariationType = UfcVariationType(5)
    }
}

/** `NumericComparator`. */
@JvmInline
internal value class UfcNumericComparator(val value: Int) {
    internal companion object {
        val UNSPECIFIED: UfcNumericComparator = UfcNumericComparator(0)
        val LESS_THAN: UfcNumericComparator = UfcNumericComparator(1)
        val LESS_THAN_OR_EQUAL: UfcNumericComparator = UfcNumericComparator(2)
        val GREATER_THAN: UfcNumericComparator = UfcNumericComparator(3)
        val GREATER_THAN_OR_EQUAL: UfcNumericComparator = UfcNumericComparator(4)
    }
}

/** `StringComparator`. */
@JvmInline
internal value class UfcStringComparator(val value: Int) {
    internal companion object {
        val UNSPECIFIED: UfcStringComparator = UfcStringComparator(0)
        val STARTS_WITH: UfcStringComparator = UfcStringComparator(1)
        val ENDS_WITH: UfcStringComparator = UfcStringComparator(2)
        val CONTAINS: UfcStringComparator = UfcStringComparator(3)
    }
}

/** `Sha256StringComparator`. */
@JvmInline
internal value class UfcSha256StringComparator(val value: Int) {
    internal companion object {
        val UNSPECIFIED: UfcSha256StringComparator = UfcSha256StringComparator(0)
        val STARTS_WITH: UfcSha256StringComparator = UfcSha256StringComparator(1)
        val ENDS_WITH: UfcSha256StringComparator = UfcSha256StringComparator(2)
    }
}

/** `VersionComparator`. */
@JvmInline
internal value class UfcVersionComparator(val value: Int) {
    internal companion object {
        val UNSPECIFIED: UfcVersionComparator = UfcVersionComparator(0)
        val EQUAL: UfcVersionComparator = UfcVersionComparator(1)
        val NOT_EQUAL: UfcVersionComparator = UfcVersionComparator(2)
        val LESS_THAN: UfcVersionComparator = UfcVersionComparator(3)
        val LESS_THAN_OR_EQUAL: UfcVersionComparator = UfcVersionComparator(4)
        val GREATER_THAN: UfcVersionComparator = UfcVersionComparator(5)
        val GREATER_THAN_OR_EQUAL: UfcVersionComparator = UfcVersionComparator(6)
    }
}

/** `Reason`. */
@JvmInline
internal value class UfcReason(val value: Int) {
    internal companion object {
        val UNSPECIFIED: UfcReason = UfcReason(0)
        val TARGETING_MATCH: UfcReason = UfcReason(1)
        val SPLIT: UfcReason = UfcReason(2)
        val STATIC: UfcReason = UfcReason(3)
        val DEFAULT: UfcReason = UfcReason(4)
    }
}
