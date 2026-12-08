/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

plugins { alias(libs.plugins.kotlinSPGradlePlugin) }

val pointSchemaGenerator = sourceSets.create("pointSchemaGenerator")

dependencies {
    compileOnly(project(":annotations"))
    implementation(libs.gson)
    implementation(libs.orgJson)
    ksp(project(":ksp"))
    add(pointSchemaGenerator.implementationConfigurationName, project(":json-schema"))

    testImplementation(project(":builder-only-tests"))
}

val pointSchemasDirectory = layout.projectDirectory.dir("src/main/json/point")
val pointSchema = pointSchemasDirectory.file("point-schema.json")
val pointModelsDirectory = layout.buildDirectory.dir("generated/pointModels/kotlin")
val generatePointModels = tasks.register<JavaExec>("generatePointModels") {
    group = "code generation"
    description = "Generates the point schema example alongside the KSP point examples."
    classpath = pointSchemaGenerator.runtimeClasspath
    mainClass.set("example.fixtures.GeneratePointModel")
    args(pointSchema.asFile.absolutePath, pointModelsDirectory.get().asFile.absolutePath)
    inputs.dir(pointSchemasDirectory)
    outputs.dir(pointModelsDirectory)
}

kotlin.sourceSets.named("main") { kotlin.srcDir(generatePointModels) }

kotlin { compilerOptions.allWarningsAsErrors.set(true) }
