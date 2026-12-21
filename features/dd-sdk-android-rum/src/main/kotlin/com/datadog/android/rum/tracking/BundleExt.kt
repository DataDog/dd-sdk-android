/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.tracking

import android.os.BadParcelableException
import android.os.Bundle
import org.json.JSONObject

internal const val ARGUMENT_TAG = "view.arguments"

/**
 * Converts this bundle into attributes for a RUM view event.
 * A key with a null value is included as JSON null.
 */
fun Bundle?.convertToRumViewAttributes(): Map<String, Any> {
    if (this == null) return emptyMap()

    return try {
        val attributes = mutableMapOf<String, Any>()

        // Either keySet() or get(), depending on API version, can throw:
        //   BadParcelableException — IOException/ClassNotFoundException wrapped by Parcel
        //   LinkageError (e.g. NoClassDefFoundError) — not caught and wrapped

        keySet().forEach {
            // TODO RUM-503 Bundle#get is deprecated, but there is no replacement for it.
            // Issue is opened in the Google Issue Tracker.
            @Suppress("DEPRECATION")
            attributes["$ARGUMENT_TAG.$it"] = get(it) ?: JSONObject.NULL
        }

        attributes
    } catch (_: BadParcelableException) {
        emptyMap()
    } catch (_: LinkageError) {
        emptyMap()
    }
}
