/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.model.codegen

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeSpec

/** Emits the small runtime needed for untyped additional-property values. */
class JsonSupportGenerator {
    fun generate(helperName: ClassName, supportsOrgJson: Boolean): FileSpec {
        val values = TypeSpec.objectBuilder(helperName.simpleName)
            .addModifiers(KModifier.INTERNAL)
            .addFunction(converter(supportsOrgJson))

        return FileSpec.builder(helperName)
            .addFileComment(
                "JSON conversion logic adapted from the Datadog Android SDK (Apache-2.0).\n" +
                    "Copyright 2016-Present Datadog, Inc.\n"
            )
            .addType(values.build())
            .build()
    }

    private fun converter(supportsOrgJson: Boolean): FunSpec {
        val body = CodeBlock.builder()
            .beginControlFlow("return when (item)")
            .addStatement("null, %T.INSTANCE -> %T.INSTANCE", JSON_NULL, JSON_NULL)

        if (supportsOrgJson) {
            body.addStatement("%T.NULL -> %T.INSTANCE", ORG_JSON_OBJECT, JSON_NULL)
        }

        body.addStatement("is Boolean -> %T(item)", JSON_PRIMITIVE)
            .addStatement("is Int -> %T(item)", JSON_PRIMITIVE)
            .addStatement("is Long -> %T(item)", JSON_PRIMITIVE)
            .addStatement("is Float -> %T(item)", JSON_PRIMITIVE)
            .addStatement("is Double -> %T(item)", JSON_PRIMITIVE)
            .addStatement("is String -> %T(item)", JSON_PRIMITIVE)
            .addStatement("is %T -> %T(item.time)", DATE, JSON_PRIMITIVE)
            // JsonArray implements Iterable, but existing Gson trees must be preserved.
            .addStatement("is %T -> item", JSON_ARRAY)
            .beginControlFlow("is Iterable<*> -> %T().apply", JSON_ARRAY)
            .addStatement("item.forEach { add(toJsonElement(it)) }")
            .endControlFlow()
            .beginControlFlow("is Map<*, *> -> %T().apply", JSON_OBJECT)
            .addStatement("item.forEach { (key, value) -> add(key.toString(), toJsonElement(value)) }")
            .endControlFlow()
            .addStatement("is %T -> item", JSON_OBJECT)
            .addStatement("is %T -> item", JSON_PRIMITIVE)

        if (supportsOrgJson) {
            body.beginControlFlow("is %T -> %T().apply", ORG_JSON_OBJECT, JSON_OBJECT)
                .beginControlFlow("for (key in item.keys())")
                .addStatement("add(key, toJsonElement(item.get(key)))")
                .endControlFlow()
                .endControlFlow()
                .beginControlFlow("is %T -> %T().apply", ORG_JSON_ARRAY, JSON_ARRAY)
                .beginControlFlow("for (index in 0 until item.length())")
                .addStatement("add(toJsonElement(item.get(index)))")
                .endControlFlow()
                .endControlFlow()
        }

        body.addStatement("else -> %T(item.toString())", JSON_PRIMITIVE)
            .endControlFlow()

        return FunSpec.builder("toJsonElement")
            .addParameter("item", ANY.copy(nullable = true))
            .returns(JSON_ELEMENT)
            .addCode(body.build())
            .build()
    }

    private companion object {
        val JSON_ELEMENT = ClassName("com.google.gson", "JsonElement")
        val JSON_NULL = ClassName("com.google.gson", "JsonNull")
        val JSON_PRIMITIVE = ClassName("com.google.gson", "JsonPrimitive")
        val JSON_ARRAY = ClassName("com.google.gson", "JsonArray")
        val JSON_OBJECT = ClassName("com.google.gson", "JsonObject")
        val ORG_JSON_OBJECT = ClassName("org.json", "JSONObject")
        val ORG_JSON_ARRAY = ClassName("org.json", "JSONArray")
        val DATE = ClassName("java.util", "Date")
    }
}
