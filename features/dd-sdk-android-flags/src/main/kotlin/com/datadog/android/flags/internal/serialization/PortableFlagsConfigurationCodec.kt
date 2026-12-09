/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.datadog.android.flags.internal.model.PrecomputedAssignments
import com.datadog.android.flags.internal.model.PrecomputedFlag
import com.datadog.android.flags.internal.rules.RulesConfigurationDecoder
import com.datadog.android.flags.internal.rules.UfcFlagsConfiguration
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Failure
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Precomputed
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.Rules
import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.IOException
import java.io.StringReader

/**
 * The portable configuration codec, like the browser's `configurationFromString` and `configurationToString`. It reads
 * and writes the precomputed entry and the rules entry.
 */
@Suppress("TooManyFunctions") // Like the browser's wire code: one function for each entry and each check.
internal class PortableFlagsConfigurationCodec {

    /**
     * Reads [wire], like the browser's `configurationFromString`. It never throws: a string that cannot be read gives
     * a configuration with [PortableFlagsConfiguration.configurationError]. Each entry is read on its own, so an entry
     * that cannot be read keeps its own error, and the other entry stays usable.
     */
    fun decode(wire: String): PortableFlagsConfiguration {
        val envelope = parseObject(wire)
        val version = envelope?.get("version")
        if (envelope == null || !isNumber(version) || version?.asDouble !in SUPPORTED_VERSIONS) {
            return PortableFlagsConfiguration(configurationError = Failure.INVALID_ENVELOPE)
        }
        val precomputedEntry = envelope.get(PRECOMPUTED)
        val precomputed = (precomputedEntry as? JsonObject)?.let {
            if (validEntry(it)) {
                readPrecomputed(
                    it.get(RESPONSE).asString,
                    it.get(CONTEXT) as? JsonObject,
                    it.get(FETCHED_AT)?.asDouble,
                    it.get(ETAG)?.asString
                )
            } else {
                null
            }
        }
        // As in the browser, a null entry is not an absent one: it is an invalid entry.
        val rulesEntry = envelope.get(RULES)
        val validRulesEntry = if (rulesEntry is JsonObject && isWireEntry(rulesEntry)) rulesEntry else null
        val rules = validRulesEntry?.let { readRules(it) }
        val rulesError = when {
            rulesEntry == null || rules != null -> null
            validRulesEntry == null -> Failure.INVALID_RULES
            else -> Failure.UNDECODABLE_RULES
        }
        return PortableFlagsConfiguration(
            precomputed = precomputed,
            rules = rules,
            precomputedError = Failure.INVALID_PRECOMPUTED.takeIf { precomputedEntry != null && precomputed == null },
            rulesError = rulesError
        )
    }

    /**
     * Builds a configuration with a rules entry from the protobuf [body] of the client rules endpoint, like the
     * browser's `configurationFromRulesBinary`. The rules fetch calls it, with the time of the request and the `ETag`
     * of the response. The entry keeps [body] in standard base64, as the browser writes it.
     *
     * @return the configuration, or null when [body] does not decode (the browser's function throws) or [fetchedAt] is
     * not finite.
     */
    fun decodeRulesBinary(
        body: ByteArray,
        fetchedAt: Double? = null,
        etag: String? = null
    ): PortableFlagsConfiguration? =
        readRules(body, ProtobufBase64.encode(body), fetchedAt, etag)?.let { PortableFlagsConfiguration(rules = it) }

    /**
     * Writes the entries as a string that [decode] reads, like the browser's `configurationToString`. Errors are not
     * written, so an entry that could not be read is left out.
     */
    fun encode(configuration: PortableFlagsConfiguration): String =
        write(configuration, configuration.rules?.response, withRetrievalMetadata = true).toString()

    /**
     * Returns the string that identifies what [configuration] serves, for the core's configuration ID. Like the string
     * that the browser's `computeConfigurationId` hashes, it is [encode] without the `fetchedAt` and `etag` of each
     * entry, which change with each fetch, and without the `created_at` field of the rules response, which changes with
     * each build of the same rules. The browser encodes the decoded rules again. This SDK has no protobuf encoder, so
     * the rules response is the body without that field, in standard base64.
     *
     * @return the string, or null when the rules response cannot be read again.
     */
    fun identity(configuration: PortableFlagsConfiguration): String? {
        val rules = configuration.rules ?: return write(configuration, null, withRetrievalMetadata = false).toString()
        return ProtobufBase64.decode(rules.response)
            ?.let { UfcFlagsConfiguration.withoutCreatedAt(it) }
            ?.let { write(configuration, ProtobufBase64.encode(it), withRetrievalMetadata = false).toString() }
    }

    private fun write(
        configuration: PortableFlagsConfiguration,
        rulesResponse: String?,
        withRetrievalMetadata: Boolean
    ): JsonObject = JsonObject().apply {
        val precomputed = configuration.precomputed
        // Older readers reject version 2 instead of reading hashed keys as plain keys. Rules do not change the version.
        addProperty("version", if (precomputed?.assignments?.obfuscation == null) 1 else 2)
        if (precomputed != null) {
            add(
                PRECOMPUTED,
                JsonObject().apply {
                    addProperty(RESPONSE, precomputed.response)
                    precomputed.context?.let { add(CONTEXT, PortableContext.withJsonNumbers(it)) }
                    if (withRetrievalMetadata) addRetrievalMetadata(precomputed.fetchedAt, precomputed.etag)
                }
            )
        }
        val rules = configuration.rules
        if (rules != null && rulesResponse != null) {
            add(
                RULES,
                JsonObject().apply {
                    addProperty(RESPONSE, rulesResponse)
                    if (withRetrievalMetadata) addRetrievalMetadata(rules.fetchedAt, rules.etag)
                }
            )
        }
    }

    /**
     * Reads the server's precomputed [response] text with the rules that [decode] uses for a saved entry. So a fetched
     * configuration has the same flag errors, server error records and dependency evaluations as the same
     * configuration after [encode] and [decode].
     *
     * @return the precomputed entry, or null when [response] is not a valid precomputed response.
     */
    fun readPrecomputed(response: String, context: JsonObject?, fetchedAt: Double?, etag: String?): Precomputed? = try {
        val payload = parseObject(response)
        val attributes = FlagsJson.objectValue(FlagsJson.objectValue(payload?.get("data")).get("attributes"))
        val createdAt = attributes.get("createdAt")
        val flags = FlagsJson.objectValue(attributes.get("flags"))
        val evaluationErrors = attributes.get("flagEvaluationErrors")?.let { FlagsJson.objectValue(it) }
            ?: JsonObject()
        val conflictingKeys = evaluationErrors.keySet().any { flags.has(it) }
        if ((isString(createdAt) || isNumber(createdAt)) && !conflictingKeys) {
            val obfuscation = FlagsJson.readObfuscation(attributes)
            if (obfuscation != null) {
                FlagsJson.validateKeys(flags.keySet().iterator())
                FlagsJson.validateKeys(evaluationErrors.keySet().iterator())
            }
            val dependentFlags = DependentFlagsJson(attributes, obfuscated = obfuscation != null)
            val consent = FlagsJson.readConsent(attributes)
            val assignments = mutableMapOf<String, PrecomputedFlag>()
            val errors = mutableMapOf<String, String>()
            flags.entrySet().forEach { (key, value) ->
                val assignment = readFlag(value, dependentFlags)
                if (assignment == null) {
                    errors[key] = "Invalid precomputed flag configuration"
                } else {
                    assignments[key] = assignment.copy(observeFullEvaluationData = consent)
                }
            }
            // Like the browser, keep each valid server error record, so the flag evaluates with the server's code.
            val errorRecords = mutableMapOf<String, PortableFlagsConfiguration.EvaluationError>()
            evaluationErrors.entrySet().forEach { (key, value) ->
                val record = dependentFlags.readEvaluationError(value)
                if (record == null) {
                    errors[key] = "Invalid precomputed flag evaluation error"
                } else {
                    errorRecords[key] = record
                }
            }
            Precomputed(
                response,
                context,
                fetchedAt,
                etag,
                PrecomputedAssignments(assignments, obfuscation, consent),
                errors,
                errorRecords
            )
        } else {
            null
        }
    } catch (_: JsonParseException) {
        null
    }

    /** Reads a valid rules wire entry, or returns null when its response does not decode. */
    private fun readRules(entry: JsonObject): Rules? {
        val response = entry.get(RESPONSE).asString
        return ProtobufBase64.decode(response)?.let {
            readRules(it, response, entry.get(FETCHED_AT)?.asDouble, entry.get(ETAG)?.asString)
        }
    }

    /** Reads a rules entry, or returns null when [body] does not decode or [fetchedAt] is not finite. */
    private fun readRules(body: ByteArray, response: String, fetchedAt: Double?, etag: String?): Rules? {
        val configuration = RulesConfigurationDecoder.decode(body)
        return if (configuration != null && fetchedAt?.isFinite() != false) {
            Rules(response, fetchedAt, etag, configuration)
        } else {
            null
        }
    }

    // The browser's isPrecomputedWireEntry.
    private fun validEntry(entry: JsonObject): Boolean {
        val context = entry.get(CONTEXT)
        return isWireEntry(entry) && (context == null || (context is JsonObject && validContext(context)))
    }

    // The browser's isWireEntry: a string response, and a finite fetchedAt and a string etag when they are present.
    private fun isWireEntry(entry: JsonObject): Boolean {
        val fetchedAt = entry.get(FETCHED_AT)
        val etag = entry.get(ETAG)
        return isString(entry.get(RESPONSE)) && (fetchedAt == null || isNumber(fetchedAt)) &&
            (etag == null || isString(etag))
    }

    private fun JsonObject.addRetrievalMetadata(fetchedAt: Double?, etag: String?) {
        fetchedAt?.let {
            // Write whole milliseconds as an integer, as the browser does, not as `1.7E12`.
            val whole = it % 1.0 == 0.0 && it >= -MAX_SAFE_INTEGER && it <= MAX_SAFE_INTEGER
            if (it.isFinite()) addProperty(FETCHED_AT, if (whole) it.toLong() else it)
        }
        etag?.let { addProperty(ETAG, it) }
    }

    private fun readFlag(value: JsonElement, dependentFlags: DependentFlagsJson): PrecomputedFlag? {
        val flag = value as? JsonObject
        val doLog = flag?.get("doLog")
        val variant = flag?.get("variationValue")
        val validDoLog = doLog?.isJsonPrimitive == true && doLog.asJsonPrimitive.isBoolean
        val validMetadata = flag?.let {
            STRING_FIELDS.all { key -> isString(it.get(key)) } && dependentFlags.isValidAssignment(it)
        } == true && validDoLog
        if (flag == null || variant == null || !validMetadata) {
            return null
        }
        return normalizedType(flag.get(VARIATION_TYPE).asString, variant)?.let { type ->
            try {
                // readAssignment coerces fields in place; this parsed tree is discarded after decoding.
                FlagsJson.readAssignment(
                    flag.apply {
                        addProperty(VARIATION_TYPE, type)
                        // Browser assignments may omit extraLogging; native assignments need finite JSON.
                        val extraLogging = get(EXTRA_LOGGING) as? JsonObject
                        add(EXTRA_LOGGING, extraLogging?.let { if (isJsonValue(it)) it else null } ?: JsonObject())
                    }
                )
            } catch (_: JsonParseException) {
                null
            }
        }
    }

    private fun normalizedType(type: String, value: JsonElement): String? = when (type) {
        "boolean", "BOOLEAN" -> if (value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) "boolean" else null
        "string", "STRING" -> if (isString(value)) "string" else null
        "number", "NUMBER", "NUMERIC", "INTEGER" -> if (isNumber(value)) "number" else null
        "integer", "float" -> if (isNumber(value)) type else null
        "object", "OBJECT", "JSON" -> if (isJsonValue(value)) "object" else null
        else -> null
    }

    private fun validContext(context: JsonObject): Boolean =
        (context.get("targetingKey")?.let { isString(it) } ?: true) && isJsonValue(context)

    // Bound nesting before accepted values reach recursive native adapters, copies, or serializers.
    private fun isJsonValue(root: JsonElement): Boolean {
        val pending = ArrayDeque<Pair<JsonElement, Int>>()
        pending.addLast(root to 0)
        while (true) {
            val (value, depth) = pending.removeFirstOrNull() ?: return true
            val invalidNumber = value.isJsonPrimitive && value.asJsonPrimitive.isNumber && !isNumber(value)
            if (depth > MAX_JSON_DEPTH || invalidNumber) {
                return false
            }
            when {
                value.isJsonArray -> value.asJsonArray.forEach { pending.addLast(it to depth + 1) }
                value.isJsonObject -> value.asJsonObject.entrySet().forEach { pending.addLast(it.value to depth + 1) }
            }
        }
    }

    private fun isString(value: JsonElement?): Boolean =
        value?.isJsonPrimitive == true && value.asJsonPrimitive.isString

    private fun isNumber(value: JsonElement?): Boolean =
        value?.isJsonPrimitive == true && value.asJsonPrimitive.isNumber &&
            value.asString.toDoubleOrNull()?.isFinite() == true

    private fun parseObject(raw: String): JsonObject? = try {
        JsonReader(StringReader(raw)).use { reader ->
            // Avoid JsonParser's lenient mode; Gson 2.10 still accepts some non-JSON syntax.
            val value = Gson().getAdapter(JsonElement::class.java).read(reader)
            if (reader.peek() == JsonToken.END_DOCUMENT) value as? JsonObject else null
        }
    } catch (_: JsonParseException) {
        null
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: NullPointerException) {
        null
    }

    private companion object {
        const val PRECOMPUTED = "precomputed"
        const val RESPONSE = "response"
        const val CONTEXT = "context"
        const val FETCHED_AT = "fetchedAt"
        const val ETAG = "etag"
        const val RULES = "rules"
        const val MAX_SAFE_INTEGER = 9_007_199_254_740_991.0
        const val VARIATION_TYPE = "variationType"
        const val EXTRA_LOGGING = "extraLogging"
        const val MAX_JSON_DEPTH = 255
        val SUPPORTED_VERSIONS = setOf(1.0, 2.0)
        val STRING_FIELDS = listOf("allocationKey", "variationKey", VARIATION_TYPE, "reason")
    }
}
