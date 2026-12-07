/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.kotlinJvm) apply false
    alias(libs.plugins.kotlinSPGradlePlugin) apply false
    alias(libs.plugins.ktlintGradlePlugin)
}

allprojects {
    group = "com.datadog.android.model.codegen"
    version = "0.1.0"
}

val codegenLibs = libs

subprojects {
    apply(plugin = "org.jetbrains.kotlin.jvm")
    apply(plugin = "org.jlleitschuh.gradle.ktlint")

    extensions.configure<KotlinJvmProjectExtension> {
        jvmToolchain(codegenLibs.versions.jdk.get().toInt())
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_11)
            languageVersion.set(KotlinVersion.KOTLIN_2_0)
            apiVersion.set(KotlinVersion.KOTLIN_2_0)
            freeCompilerArgs.addAll("-Xjdk-release=11", "-Xsuppress-version-warnings")
        }
    }
    dependencies {
        add("implementation", codegenLibs.kotlinRuntime)
        add("testImplementation", codegenLibs.jUnitJupiter)
        add("testImplementation", codegenLibs.assertJ)
        add("testRuntimeOnly", codegenLibs.jUnitPlatform)
    }
    tasks.withType<JavaCompile>().configureEach { options.release.set(11) }
    tasks.withType<Test>().configureEach { useJUnitPlatform() }
    extensions.configure<KtlintExtension> {
        version.set(codegenLibs.versions.ktlint)
        filter { exclude { it.file.invariantSeparatorsPath.contains("/build/generated/") } }
    }
}

ktlint {
    version.set(codegenLibs.versions.ktlint)
}

tasks.register("test") {
    group = "verification"
    dependsOn(subprojects.map { "${it.path}:test" })
}

tasks.named("ktlintFormat") {
    dependsOn(subprojects.map { "${it.path}:ktlintFormat" })
}

tasks.named("ktlintCheck") {
    dependsOn(subprojects.map { "${it.path}:ktlintCheck" })
}
