/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen.schema

import com.google.gson.Gson
import java.io.File

internal class JsonSchemaReader(
    private val log: (String) -> Unit = {},
    inputDir: File? = null
) {

    private val gson = Gson()
    private val knownSchemas: MutableMap<File, JsonDefinition> = mutableMapOf()
    private val inputRoot = inputDir?.canonicalFile?.toPath()

    // region JsonSchemaReader

    fun readSchema(schemaFile: File, name: String = ""): JsonDefinition {
        log("Reading schema ${schemaFile.name}")
        val sourceFile = schemaFile.canonicalFile
        val schema = loadSchema(sourceFile)
        val fileName = schemaFile.nameWithoutExtension
        val typeName = name.ifEmpty { (schema.title ?: fileName).toCamelCase() }

        val definition = transform(schema, typeName, sourceFile)
        return if (name.isEmpty()) definition else definition.copy(title = name)
    }

    // endregion

    // region JsonSchema parsing

    /**
     * Returns the [JsonDefinitionReference] from a given `$ref` property.
     *
     * - `#/definitions/foo`
     * - `#bar`
     *
     * @param fromFile the file where the reference is being used
     * @param ref the reference used to resolve the target definition
     * @return the found Definition reference or null
     */
    @Suppress("ReturnCount")
    private fun findDefinitionReference(
        ref: String,
        fromFile: File
    ): JsonDefinitionReference? {
        val file = REF_FILE_REGEX.matchEntire(ref)
        if (file != null) {
            val path = file.groupValues[2]
            val localRef = file.groupValues[5]
            return loadDefinitionFromFileRef(path, localRef, fromFile)
        }

        val fieldGroups = REF_NAME_REGEX.matchEntire(ref)?.groupValues
        val type = fieldGroups?.get(1)
        val name = fieldGroups?.get(2)
        val id = REF_ID_REGEX.matchEntire(ref)?.groupValues?.get(0)
        if (name == null && id == null) return null

        val matcher = if (name != null) {
            { key: String, _: JsonDefinition -> key == name }
        } else {
            { _: String, def: JsonDefinition -> def.id == id }
        }

        val match = knownSchemas[fromFile.canonicalFile]
            ?.let {
                // only explicit properties lookup supported
                if (type == REF_TYPE_PROPERTIES) {
                    it.properties
                } else {
                    it.definitions.orEmpty() + it.defs.orEmpty()
                }
            }
            ?.entries
            ?.firstOrNull { matcher(it.key, it.value) } ?: return null

        return JsonDefinitionReference(
            match.key.toCamelCase(),
            match.value,
            fromFile
        )
    }

    /**
     * Loads a Definition from a Json Schema file
     * @param path the path to the file to load (relatively to the root file)
     * @param ref a nested reference to a definition, or blank to use the root type.
     * @return the loaded definition or `null` if it wasn't found
     */
    private fun loadDefinitionFromFileRef(
        path: String,
        ref: String,
        fromFile: File
    ): JsonDefinitionReference? {
        val file = File(fromFile.parentFile, path).canonicalFile
        val schema = loadSchema(file)

        return if (ref.isBlank()) {
            val className = (schema.title ?: file.nameWithoutExtension).toCamelCase()
            JsonDefinitionReference(
                className,
                schema,
                file
            )
        } else {
            findDefinitionReference(ref, file)
        }
    }

    /**
     * Loads a Json Schema from the given file.
     * @param file the [File] to load from.
     * @return the loaded [JsonDefinition]
     */
    private fun loadSchema(file: File): JsonDefinition {
        val canonicalFile = file.canonicalFile
        require(inputRoot == null || canonicalFile.toPath().startsWith(inputRoot)) {
            "Referenced schema must be inside inputDir: $canonicalFile"
        }
        val knownSchema = knownSchemas[canonicalFile]
        if (knownSchema != null) {
            return knownSchema
        }

        val schema = canonicalFile.reader(Charsets.UTF_8).use { reader ->
            gson.fromJson(reader, JsonDefinition::class.java)
        }
        knownSchemas[canonicalFile] = schema

        return schema
    }

    // endregion

    // region Extensions

    private fun String.singular(): String {
        return if (endsWith("ies")) {
            substring(0, length - 3)
        } else if (endsWith("s")) {
            substring(0, length - 1)
        } else {
            this
        }
    }

    // endregion

    // region Internal

    private fun extractAdditionalProperties(
        definition: JsonDefinition,
        fromFile: File
    ): JsonDefinition? = when (val additional = definition.additionalProperties) {
        null, false -> null
        true -> transform(JsonDefinition.ANY, "?", fromFile).copy(readOnly = false)
        is Map<*, *> -> {
            val type = additional["type"]?.toString()
            val value = JsonDefinition.ANY.copy(
                type = if (type ==
                    null
                ) {
                    JsonType.OBJECT
                } else {
                    JsonType.entries.firstOrNull { it.name.equals(type, true) }
                },
                format = additional["format"] as? String,
                description = additional["description"] as? String
            )
            transform(value, "?", fromFile).copy(readOnly = additional["readOnly"] as? Boolean ?: false)
        }
        else -> error("additionalProperties uses an unknown format")
    }

    private fun transform(
        definition: JsonDefinition?,
        typeName: String,
        fromFile: File
    ): JsonDefinition {
        if (definition == null) return JsonDefinition.EMPTY.copy(type = JsonType.NULL, description = "")

        val normalized = when (definition.type) {
            JsonType.NULL -> JsonDefinition.EMPTY.copy(
                type = JsonType.NULL,
                description = definition.description.orEmpty()
            )
            JsonType.BOOLEAN, JsonType.NUMBER, JsonType.INTEGER, JsonType.STRING ->
                transformPrimitive(definition, typeName)
            JsonType.ARRAY -> JsonDefinition.EMPTY.copy(
                type = JsonType.ARRAY,
                items = transform(definition.items, typeName.singular(), fromFile),
                uniqueItems = definition.uniqueItems ?: false,
                description = definition.description.orEmpty()
            )
            JsonType.OBJECT, null -> transformType(definition, typeName, fromFile)
        }
        return normalized.copy(source = normalized.source ?: definition)
    }

    private fun transformPrimitive(definition: JsonDefinition, typeName: String): JsonDefinition =
        JsonDefinition.EMPTY.copy(
            title = typeName.takeIf { !definition.enum.isNullOrEmpty() },
            type = definition.type,
            format = definition.format,
            enum = definition.enum?.takeIf { it.isNotEmpty() },
            constant = definition.constant.takeIf { definition.enum.isNullOrEmpty() },
            description = definition.description.orEmpty()
        )

    private fun transformType(
        definition: JsonDefinition,
        typeName: String,
        fromFile: File
    ): JsonDefinition = when {
        !definition.enum.isNullOrEmpty() || definition.constant != null -> transformPrimitive(definition, typeName)
        !definition.properties.isNullOrEmpty() || definition.additionalProperties != null ->
            generateDataClass(typeName, definition, fromFile)
        !definition.allOf.isNullOrEmpty() -> generateTypeAllOf(typeName, definition, fromFile)
        !definition.oneOf.isNullOrEmpty() ->
            generateTypeOneOf(typeName, definition.oneOf, definition.description, fromFile)
        !definition.anyOf.isNullOrEmpty() ->
            generateTypeOneOf(typeName, definition.anyOf, definition.description, fromFile)
        !definition.ref.isNullOrBlank() -> {
            val reference = findDefinitionReference(definition.ref, fromFile)
                ?: error("Definition reference not found: ${definition.ref}.")
            transform(reference.definition, reference.typeName, reference.fromFile).copy(referenced = true)
        }
        definition.type == JsonType.OBJECT || !definition.required.isNullOrEmpty() ->
            generateDataClass(typeName, definition, fromFile)
        else -> throw UnsupportedOperationException("Unsupported schema definition\n$definition")
    }

    private fun generateTypeOneOf(
        typeName: String,
        oneOf: List<JsonDefinition>,
        description: String?,
        fromFile: File
    ): JsonDefinition {
        val options = oneOf.mapIndexed { index, type ->
            transform(type, type.title ?: "${typeName}_$index", fromFile)
        }
        val asArray = options.firstOrNull { it.type == JsonType.ARRAY }
        return when {
            options.isEmpty() -> JsonDefinition.EMPTY.copy(type = JsonType.NULL, description = description.orEmpty())
            options.size == 1 -> options.first()
            asArray != null -> {
                log("Simplifying a 'oneOf' constraint to $asArray")
                asArray
            }
            else -> JsonDefinition.EMPTY.copy(
                title = typeName,
                description = description.orEmpty(),
                oneOf = options.flatMap { option ->
                    when {
                        !option.oneOf.isNullOrEmpty() -> option.oneOf
                        option.isObject() || option.isPrimitive() -> listOf(option)
                        else -> throw UnsupportedOperationException(
                            "Unable to implement `oneOf` constraint with types:\n  " + options.joinToString("\n  ")
                        )
                    }
                }
            )
        }
    }

    private fun generateTypeAllOf(
        typeName: String,
        definition: JsonDefinition,
        fromFile: File
    ): JsonDefinition {
        val empty = JsonDefinition.EMPTY.copy(
            title = typeName,
            type = JsonType.OBJECT,
            description = "",
            properties = emptyMap(),
            required = emptyList()
        )
        val components = definition.allOf.orEmpty()
        val normalized = components.map { transform(it, typeName, fromFile) }
        val merged = normalized.fold(empty) { accumulated, component -> mergeTypes(accumulated, component) }
        val wrapsSingleDefinition = components.size == 1 &&
            definition.required.isNullOrEmpty() && definition.oneOf.isNullOrEmpty() &&
            definition.anyOf.isNullOrEmpty() && definition.items == null && definition.uniqueItems == null
        return if (wrapsSingleDefinition) {
            val wrapped = normalized.single()
            merged.copy(source = wrapped.source, referenced = wrapped.referenced)
        } else {
            merged
        }
    }

    private fun generateDataClass(
        typeName: String,
        definition: JsonDefinition,
        fromFile: File
    ): JsonDefinition = JsonDefinition.EMPTY.copy(
        title = typeName,
        type = JsonType.OBJECT,
        description = definition.description.orEmpty(),
        properties = definition.properties.orEmpty().mapValues { (name, property) ->
            transform(property, name.toCamelCase(), fromFile).copy(
                readOnly = property.readOnly ?: true,
                default = property.default
            )
        },
        additionalProperties = extractAdditionalProperties(definition, fromFile),
        required = definition.required.orEmpty().distinct()
    )

    private fun mergeTypes(first: JsonDefinition, second: JsonDefinition): JsonDefinition = when {
        first.type == JsonType.NULL -> second
        first.isPrimitive() && second.isPrimitive() && first.type == second.type ->
            JsonDefinition.EMPTY.copy(
                type = first.type,
                format = if (first.format == "int32" || second.format == "int32") {
                    "int32"
                } else {
                    first.format ?: second.format
                },
                description = mergeDescription(first, second)
            )
        first.isObject() && second.isObject() -> {
            val properties = first.properties.orEmpty().toMutableMap()
            second.properties.orEmpty().forEach { (name, property) ->
                properties[name] = properties[name]?.let { mergeProperty(it, property) } ?: property
            }
            val firstAdditional = first.additionalProperties as? JsonDefinition
            val secondAdditional = second.additionalProperties as? JsonDefinition
            first.copy(
                properties = properties,
                description = mergeDescription(first, second),
                required = (first.required.orEmpty() + second.required.orEmpty()).distinct(),
                additionalProperties = when {
                    firstAdditional == null -> secondAdditional
                    secondAdditional == null -> firstAdditional
                    else -> mergeProperty(firstAdditional, secondAdditional)
                }
            )
        }
        else -> error("Cannot merge schema types: $first and $second")
    }

    private fun mergeProperty(first: JsonDefinition, second: JsonDefinition): JsonDefinition =
        if (first.copy(referenced = false) == second.copy(referenced = false)) {
            if (first.source === second.source) {
                first.copy(referenced = first.referenced || second.referenced)
            } else {
                first.copy(source = null, referenced = false)
            }
        } else {
            mergeTypes(first, second).copy(readOnly = true, default = null, source = null, referenced = false)
        }

    private fun mergeDescription(first: JsonDefinition, second: JsonDefinition): String =
        "${first.description.orEmpty()}\n${second.description.orEmpty()}".trim()

    // endregion

    companion object {
        private const val REF_TYPE_PROPERTIES = "properties"
        private const val REF_TYPE_DEFINITIONS = "definitions"
        private const val REF_TYPE_DEFS = "\$defs"

        private val REF_NAME_REGEX =
            Regex("#/($REF_TYPE_DEFINITIONS|\\$REF_TYPE_DEFS|$REF_TYPE_PROPERTIES)/([\\w]+)")
        private val REF_ID_REGEX = Regex("#[\\w]+")
        private val REF_FILE_REGEX = Regex("(file:)?(([^/]+/)*([^/]+)\\.json)(#(.*))?")
    }
}
