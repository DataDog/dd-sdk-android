/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.plugin.jsonschema

import com.datadog.android.core.internal.utils.JsonSerializer
import com.example.forgery.ModelForgeryConfigurator
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.everit.json.schema.loader.SchemaLoader
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.function.BiPredicate

@Extensions(
    ExtendWith(ForgeExtension::class)
)
@ForgeConfiguration(ModelForgeryConfigurator::class)
class ModelValidationTest {

    @ParameterizedTest
    @MethodSource("data")
    fun `validates model`(
        schemaResourcePath: String,
        outputInfo: OutputInfo,
        forge: Forge
    ) {
        val type = Class.forName("com.example.model.${outputInfo.className}")
        val toJson = type.getMethod("toJson")
        val schema = loadSchema(schemaResourcePath)
        val schemaDirectory = checkNotNull(javaClass.getResource("/input/")) {
            "Missing schema fixture directory /input/"
        }
        val schemaLoader = SchemaLoader.builder()
            .resolutionScope("file://${schemaDirectory.file}")
            .schemaJson(schema)
            .build()
        val validator = schemaLoader.load().build()

        repeat(10) {
            val entity = forge.getForgery(type)
            val json = toJson.invoke(entity)
            try {
                validator.validate(JSONObject(json.toString()))
            } catch (e: Exception) {
                throw RuntimeException(
                    "Failed to validate $schemaResourcePath (#$it):\n$entity\n$json\n",
                    e
                )
            }
        }
    }

    @ParameterizedTest
    @MethodSource("data")
    fun `validate model serialization and deserialization`(
        @Suppress("unused") schemaResourcePath: String,
        outputInfo: OutputInfo,
        forge: Forge
    ) {
        val type = Class.forName("com.example.model.${outputInfo.className}")
        val toJson = type.getMethod("toJson")
        if (outputInfo.isConstant) {
            // skip this test as is not relevant anymore. We are just testing a constructor.
            return
        }
        val generatorFunction = type.getMethod("fromJson", String::class.java)
        repeat(10) {
            val entity = forge.getForgery(type)
            val json = toJson.invoke(entity).toString()
            val generatedModel = generatorFunction.invoke(null, json)

            assertThat(generatedModel)
                .overridingErrorMessage(
                    "Deserialized model was not the same " +
                        "with the serialized for type: [$type] and test iteration: [$it]\n" +
                        " -  input: $entity \n" +
                        " -   json: $json \n" +
                        " - output: $generatedModel"

                )
                .usingRecursiveComparison()
                .withComparatorForType(numberTypeComparator, Number::class.java)
                .withEqualsForFieldsMatchingRegexes(additionalPropertiesMatch, """(.+\.)?additionalProperties""")
                .ignoringCollectionOrder()
                .isEqualTo(entity)
        }
    }

    private val numberTypeComparator = Comparator<Number> { t1, t2 ->
        when (t2) {
            is Long -> t2.compareTo(t1.toLong())
            is Double -> t2.compareTo(t1.toDouble())
            is Float -> t2.compareTo(t1.toFloat())
            is Byte -> t2.compareTo(t1.toByte())
            else -> (t2 as Int).compareTo(t1.toInt())
        }
    }

    private val additionalPropertiesMatch = BiPredicate<Map<*, *>, Map<*, *>> { actual, expected ->
        val actualJson = JSONObject(JsonSerializer.toJsonElement(actual).toString())
        val expectedJson = JSONObject(JsonSerializer.toJsonElement(expected).toString())
        actualJson.similar(expectedJson)
    }

    private fun loadSchema(schemaResName: String): JSONObject {
        return javaClass.getResourceAsStream("/input/$schemaResName.json").use {
            JSONObject(JSONTokener(it))
        }
    }

    companion object {

        @JvmStatic
        fun data(): Collection<Array<Any>> {
            return listOf(
                arrayOf("arrays", OutputInfo("Article")),
                arrayOf("one_of", OutputInfo("Animal")),
                arrayOf("defaults_with_optionals", OutputInfo("Bike")),
                arrayOf("nested", OutputInfo("Book")),
                arrayOf("additional_props", OutputInfo("Comment")),
                arrayOf("additional_props_any", OutputInfo("Company")),
                arrayOf("definition_name_conflict", OutputInfo("Conflict")),
                arrayOf("definition", OutputInfo("Customer")),
                arrayOf("definition_with_id", OutputInfo("Customer")),
                arrayOf("nested_enum", OutputInfo("DateTime")),
                arrayOf("external_description", OutputInfo("Delivery")),
                arrayOf("types", OutputInfo("Demo")),
                arrayOf("top_level_definition", OutputInfo("Foo")),
                arrayOf("one_of_ref", OutputInfo("Household")),
                arrayOf("enum_number", OutputInfo("Jacket")),
                arrayOf("constant", OutputInfo("Location", true)),
                arrayOf("read_only", OutputInfo("Message")),
                arrayOf("enum_array", OutputInfo("Order")),
                arrayOf("description", OutputInfo("Opus")),
                arrayOf("minimal", OutputInfo("Person")),
                arrayOf("required", OutputInfo("Product")),
                arrayOf("external_nested_description", OutputInfo("Shipping")),
                arrayOf("enum", OutputInfo("Style")),
                arrayOf("all_of", OutputInfo("User")),
                arrayOf("all_of_merged", OutputInfo("UserMerged")),
                arrayOf("constant_number", OutputInfo("Version")),
                arrayOf("sets", OutputInfo("Video")),
                arrayOf("one_of_nested", OutputInfo("WeirdCombo")),
                arrayOf("path_array_with_integer", OutputInfo("PathArrayWithInteger")),
                arrayOf("path_array_with_number", OutputInfo("PathArrayWithNumber")),
                arrayOf("one_of_primitive_ref", OutputInfo("OneOfPrimitiveRef")),
                arrayOf("cross_file_one_of_primitive_a", OutputInfo("CrossFileOneOfPrimitiveA")),
                arrayOf("cross_file_one_of_primitive_b", OutputInfo("CrossFileOneOfPrimitiveB"))
            )
        }
    }

    data class OutputInfo(val className: String, val isConstant: Boolean = false)
}
