/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.gradle.config

import com.android.build.api.dsl.CommonExtension
import com.android.build.api.dsl.CompileOptions
import com.android.build.api.dsl.LibraryExtension
import com.datadog.gradle.utils.Version
import com.datadog.gradle.utils.forCi
import org.gradle.api.JavaVersion
import org.gradle.api.Project

data class CompileSdk(
    val major: Int,
    val minor: Int? = null
)

object AndroidConfig {

    val COMPILE_SDK = CompileSdk(major = 37, minor = 2)
    const val TARGET_SDK = 37
    const val MIN_SDK = 23
    const val MIN_SDK_FOR_AUTO = 29
    const val BUILD_TOOLS_VERSION = "37.0.0"

    val VERSION = Version(3, 18, 0, Version.Type.Snapshot).forCi()
}

fun CommonExtension.configureCompileSdk(compileSdk: CompileSdk = AndroidConfig.COMPILE_SDK) {
    compileSdk {
        version = release(compileSdk.major) {
            if (compileSdk.minor != null) {
                minorApiLevel = compileSdk.minor
            }
        }
    }
}

// TODO RUM-628 Switch to Java 17 bytecode
fun CompileOptions.java11() {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
}

fun CompileOptions.java17() {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

internal fun Project.androidLibraryConfig(minCompileSdk: Int) {
    extensionConfig<LibraryExtension> {
        configureCompileSdk()
        buildToolsVersion = AndroidConfig.BUILD_TOOLS_VERSION

        defaultConfig {
            minSdk = AndroidConfig.MIN_SDK
            aarMetadata {
                this.minCompileSdk = minCompileSdk
            }
        }

        compileOptions {
            java11()
        }

        testOptions {
            unitTests.isReturnDefaultValues = true
        }

        lint {
            warningsAsErrors = true
            abortOnError = true
            checkReleaseBuilds = false
            checkGeneratedSources = true
            ignoreTestSources = true
            val disabledChecks = listOf(
                // https://googlesamples.github.io/android-custom-lint-rules/checks/AndroidGradlePluginVersion.md.html
                "AndroidGradlePluginVersion",
                // https://googlesamples.github.io/android-custom-lint-rules/checks/GradleDependency.md.html
                "GradleDependency",
                // https://googlesamples.github.io/android-custom-lint-rules/checks/Aligned16KB.md.html
                "Aligned16KB",
                "UseKtx" // https://googlesamples.github.io/android-custom-lint-rules/checks/UseKtx.md.html
            )
            disable.addAll(disabledChecks)
        }

        packaging {
            resources {
                excludes += listOf(
                    "META-INF/jvm.kotlin_module",
                    "META-INF/LICENSE.md",
                    "META-INF/LICENSE-notice.md"
                )
            }
        }
    }
}
