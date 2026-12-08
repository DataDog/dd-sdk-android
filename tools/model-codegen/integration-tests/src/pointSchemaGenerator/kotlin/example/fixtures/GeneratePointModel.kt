/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import com.datadog.android.model.codegen.KotlinModelGenerator
import com.datadog.android.model.codegen.annotations.ConstructorVisibility
import com.datadog.android.model.codegen.schema.ModelCodegenConfig
import com.datadog.android.model.codegen.schema.SchemaModelReader
import java.io.File

internal object GeneratePointModel {
    @JvmStatic
    fun main(args: Array<String>) {
        val schema = File(args[0])
        val destination = File(args[1])
        val models = SchemaModelReader(
            packageName = "example.fixtures.schema",
            inputDir = schema.parentFile
        ).readSchema(
            schema,
            ModelCodegenConfig(
                json = true,
                builder = true,
                name = "PublicPoint",
                constructorVisibility = ConstructorVisibility.PRIVATE
            )
        )
        KotlinModelGenerator().generate(models).forEach { it.writeTo(destination) }
    }
}
