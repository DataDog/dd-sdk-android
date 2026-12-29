/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.rules

/**
 * Decodes a message that has a list, when the bytes can split it over many occurrences of its field. protobuf merges
 * each occurrence into the earlier ones, so each occurrence merges into one builder: its lists grow without a copy,
 * and the decode time stays linear. A copy of the lists at each occurrence would make it quadratic.
 */
internal interface UfcBuilder<out T> {

    /** Reads the fields of one occurrence of the message: a later scalar wins, and a list appends. */
    fun merge(reader: UfcReader)

    /** Returns the message, with its own copy of the lists: a later [merge] does not change it. */
    fun build(): T
}
