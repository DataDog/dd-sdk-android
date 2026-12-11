/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core.internal.remote.model

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser

/**
 * The "last-used" remote configuration record of an SDK instance, written in store-only mode so
 * that cross-platform wrappers can find the stored document before the SDK is initialized.
 *
 * Persisted as `{"id": …, "site": …, "folder": …}` in `cacheDir/datadog-rc/default.json` for the
 * default instance, or `cacheDir/datadog-rc/<sha256(instanceName)>.json` for a named instance.
 *
 * @param remoteConfigurationId the RC ID used by the last store-only initialization.
 * @param siteName the [com.datadog.android.DatadogSite] site name used by that initialization.
 * @param folderName the name of that initialization's core storage folder, relative to `cacheDir`
 * (`datadog-<sha256>`), so readers find the document without recomputing the folder hash.
 */
internal data class RemoteConfigLastUsedRecord(
    val remoteConfigurationId: String,
    val siteName: String,
    val folderName: String
) {

    fun toJson(): JsonObject {
        val json = JsonObject()
        json.addProperty(KEY_ID, remoteConfigurationId)
        json.addProperty(KEY_SITE, siteName)
        json.addProperty(KEY_FOLDER, folderName)
        return json
    }

    companion object {
        private const val KEY_ID = "id"
        private const val KEY_SITE = "site"
        private const val KEY_FOLDER = "folder"
        private const val PARSE_ERROR_MSG = "Unable to parse json into type RemoteConfigLastUsedRecord"

        /**
         * Deserializes a [RemoteConfigLastUsedRecord] from a JSON string.
         * @throws JsonParseException if the given string is not valid JSON or is missing required fields.
         */
        @JvmStatic
        @Throws(JsonParseException::class)
        @Suppress("ThrowingInternalException") // documented contract: callers catch JsonParseException
        fun fromJson(jsonString: String): RemoteConfigLastUsedRecord {
            try {
                val jsonObject = JsonParser.parseString(jsonString).asJsonObject
                return fromJsonObject(jsonObject)
            } catch (e: IllegalStateException) {
                throw JsonParseException(PARSE_ERROR_MSG, e)
            } catch (e: JsonParseException) {
                throw JsonParseException(PARSE_ERROR_MSG, e)
            }
        }

        /**
         * Deserializes a [RemoteConfigLastUsedRecord] from a [JsonObject].
         * @throws JsonParseException if a field is missing, null, blank or not a string.
         */
        @JvmStatic
        @Throws(JsonParseException::class)
        @Suppress("ThrowingInternalException") // documented contract: callers catch JsonParseException
        fun fromJsonObject(jsonObject: JsonObject): RemoteConfigLastUsedRecord {
            return RemoteConfigLastUsedRecord(
                remoteConfigurationId = requiredString(jsonObject, KEY_ID),
                siteName = requiredString(jsonObject, KEY_SITE),
                folderName = requiredString(jsonObject, KEY_FOLDER)
            )
        }

        @Throws(JsonParseException::class)
        @Suppress("ThrowingInternalException") // documented contract: callers catch JsonParseException
        private fun requiredString(jsonObject: JsonObject, key: String): String {
            val element = jsonObject.get(key)
            val value = if (element != null && element.isJsonPrimitive && element.asJsonPrimitive.isString) {
                element.asString
            } else {
                null
            }
            if (value.isNullOrBlank()) {
                throw JsonParseException("$PARSE_ERROR_MSG: missing $key")
            }
            return value
        }
    }
}
