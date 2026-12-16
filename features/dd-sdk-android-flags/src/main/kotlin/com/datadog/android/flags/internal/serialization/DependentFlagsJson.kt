/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.serialization

import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.DependencyEvaluation
import com.datadog.android.flags.internal.serialization.PortableFlagsConfiguration.EvaluationError
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject

/**
 * Reads the dependent-flag fields of a precomputed response with the rules of the browser SDK. Encrypted dependency
 * keys are checked for shape only, never decrypted.
 */
internal class DependentFlagsJson(attributes: JsonObject, private val obfuscated: Boolean) {
    private val encryptedKeys = (attributes.get("obfuscation") as? JsonObject)
        ?.let { it.get("dependencyKeyEncryption") as? JsonObject }
        ?.let { stringOrNull(it.get("scheme")) } == DEPENDENCY_KEY_ENCRYPTION_SCHEME

    /** Returns the dependency evaluations of a valid assignment, in the server's order (empty when absent). */
    fun dependencies(flag: JsonObject): List<DependencyEvaluation> =
        readDependencies(flag.get(DEPENDENCY_EVALUATIONS)).orEmpty()

    /** Error results belong in `flagEvaluationErrors`, not in assignments. */
    fun isValidAssignment(flag: JsonObject): Boolean =
        stringOrNull(flag.get(REASON)) != ERROR && readDependencies(flag.get(DEPENDENCY_EVALUATIONS)) != null

    /**
     * Returns the server error record in [value], or null when it is invalid. Like the browser, a record is valid only
     * with `reason: "ERROR"`, `errorCode: "GENERAL"`, no empty `errorMessage`, and valid `dependencyEvaluations`.
     */
    fun readEvaluationError(value: JsonElement): EvaluationError? {
        val error = value as? JsonObject ?: return null
        val errorCode = stringOrNull(error.get(ERROR_CODE))
        val dependencies = readDependencies(error.get(DEPENDENCY_EVALUATIONS))
        val valid = stringOrNull(error.get(REASON)) == ERROR && errorCode == GENERAL && validErrorMessage(error)
        return if (valid && dependencies != null) {
            EvaluationError(errorCode, stringOrNull(error.get(ERROR_MESSAGE)), dependencies)
        } else {
            null
        }
    }

    /** Returns the dependency evaluations (empty when absent), or null when the list or one of its entries is invalid. */
    private fun readDependencies(value: JsonElement?): List<DependencyEvaluation>? {
        val entries = when (value) {
            null -> emptyList()
            is JsonArray -> value.map { readDependency(it) }
            else -> null
        }
        val evaluations = entries?.filterIsInstance<DependencyEvaluation>()
        val keys = mutableSetOf<String>()
        val valid = evaluations != null && evaluations.size == entries.size &&
            evaluations.all { isDependencyKey(it.flagKey) && keys.add(it.flagKey) }
        return evaluations.takeIf { valid }
    }

    /** Returns a valid dependency evaluation, or null. */
    private fun readDependency(value: JsonElement): DependencyEvaluation? {
        val evaluation = value as? JsonObject
        val flagKey = stringOrNull(evaluation?.get("flagKey"))?.takeIf { it.isNotEmpty() }
        if (evaluation == null || flagKey == null) return null
        val presence = evaluation.get(IS_PRESENT_IN_ASSIGNMENT)
        val errorCode = stringOrNull(evaluation.get(ERROR_CODE))
        val isPresent = presence?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        val noError = listOf(REASON, ERROR_CODE, ERROR_MESSAGE).all { evaluation.get(it)?.isJsonNull ?: true }
        return when {
            stringOrNull(evaluation.get(REASON)) != ERROR ->
                if (isPresent != null && noError) DependencyEvaluation.Success(flagKey, isPresent) else null

            !errorCode.isNullOrEmpty() && validErrorMessage(evaluation) && presence == null ->
                DependencyEvaluation.Error(flagKey, errorCode, stringOrNull(evaluation.get(ERROR_MESSAGE)))

            else -> null
        }
    }

    private fun isDependencyKey(key: String): Boolean = when {
        !obfuscated -> true
        // Without a supported key envelope, an obfuscated response accepts only empty dependency lists.
        !encryptedKeys -> false
        // Unpadded base64url: a length of 4n + 1 cannot encode whole bytes.
        else -> key.length % BASE64_BLOCK_LENGTH != 1 && key.matches(ENCRYPTED_KEY)
    }

    private fun validErrorMessage(json: JsonObject): Boolean =
        json.get(ERROR_MESSAGE)?.let { !stringOrNull(it).isNullOrEmpty() } ?: true

    private fun stringOrNull(value: JsonElement?): String? =
        if (value?.isJsonPrimitive == true && value.asJsonPrimitive.isString) value.asString else null

    private companion object {
        const val REASON = "reason"
        const val ERROR = "ERROR"
        const val GENERAL = "GENERAL"
        const val ERROR_CODE = "errorCode"
        const val ERROR_MESSAGE = "errorMessage"
        const val DEPENDENCY_EVALUATIONS = "dependencyEvaluations"
        const val IS_PRESENT_IN_ASSIGNMENT = "isPresentInAssignment"
        const val DEPENDENCY_KEY_ENCRYPTION_SCHEME = "dependency-key-hkdf-sha256-aes-256-gcm-v1"
        const val BASE64_BLOCK_LENGTH = 4
        val ENCRYPTED_KEY = Regex("[A-Za-z0-9_-]{38,}")
    }
}
