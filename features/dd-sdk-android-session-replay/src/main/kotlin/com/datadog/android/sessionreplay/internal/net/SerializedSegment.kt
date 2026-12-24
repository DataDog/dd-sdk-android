/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.internal.net

import com.datadog.android.sessionreplay.internal.utils.SessionReplayRumContext
import com.datadog.android.sessionreplay.model.MobileSegment

/**
 * A segment whose records are kept in their serialized form.
 * @property segment the segment properties, without the records.
 * @property records the records of the segment, ordered by timestamp.
 */
internal class SerializedSegment(
    val segment: MobileSegment,
    val records: List<SerializedRecord>
)

/**
 * The valid records of an enriched record, and the RUM context they belong to.
 */
internal class SerializedEnrichedRecord(
    val rumContext: SessionReplayRumContext,
    val records: List<SerializedRecord>
)

/**
 * A record in its serialized form: the UTF-8 JSON between [startIndex] (inclusive) and [endIndex]
 * (exclusive) in [source]. The [source] array is shared between records, and must not be modified.
 */
internal class SerializedRecord(
    val source: ByteArray,
    val startIndex: Int,
    val endIndex: Int,
    val timestamp: Long,
    val type: Long?
)
