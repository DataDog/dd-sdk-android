/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.sessionreplay.forge

import com.datadog.android.sessionreplay.internal.net.SerializedRecord
import com.datadog.android.sessionreplay.internal.net.SerializedSegment
import com.datadog.android.sessionreplay.model.MobileSegment
import com.google.gson.JsonObject
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.ForgeryFactory

internal class SerializedSegmentForgeryFactory : ForgeryFactory<SerializedSegment> {
    override fun getForgery(forge: Forge): SerializedSegment {
        return SerializedSegment(
            segment = forge.getForgery<MobileSegment>().copy(records = emptyList()),
            records = forge.aList { aSerializedRecord(getForgery<JsonObject>().toString()) }
        )
    }

    private fun Forge.aSerializedRecord(json: String): SerializedRecord {
        val prefix = aString().toByteArray()
        val record = json.toByteArray()
        return SerializedRecord(
            source = prefix + record + aString().toByteArray(),
            startIndex = prefix.size,
            endIndex = prefix.size + record.size,
            timestamp = aPositiveLong(),
            type = aNullable { aPositiveLong() }
        )
    }
}
