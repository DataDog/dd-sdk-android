/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.CompileSdk
import com.datadog.gradle.config.configureCompileSdk
import com.datadog.gradle.config.java17
import com.datadog.gradle.config.taskConfig
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    // Build
    id("com.android.application")
    alias(libs.plugins.composeCompilerPlugin)
    id("datadogBuildConfig")

    // Analysis tools
    id("ktlint")
    id("detekt-common")
}

android {

    val integrationCompileSdk = providers.gradleProperty("integrationCompileSdk")
        .map { raw ->
            val parts = raw.split(".")
            require(parts.size in 1..2) {
                "Invalid integrationCompileSdk '$raw': expected '<major>' or '<major>.<minor>'."
            }
            CompileSdk(
                major = parts[0].toInt(),
                minor = parts.getOrNull(1)?.toInt()
            )
        }
        .getOrElse(AndroidConfig.COMPILE_SDK)
    configureCompileSdk(integrationCompileSdk)
    buildToolsVersion = AndroidConfig.BUILD_TOOLS_VERSION

    @Suppress("MagicNumber")
    defaultConfig {
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        versionCode = 42
        versionName = "4.2.13"

        buildFeatures {
            buildConfig = true
            compose = true
        }

        vectorDrawables.useSupportLibrary = true

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    namespace = "com.datadog.android.sdk.integration"

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    compileOptions {
        java17()
        if (project.hasProperty(com.datadog.gradle.Properties.USE_DESUGARING)) {
            isCoreLibraryDesugaringEnabled = true
        }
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

    buildTypes {
        getByName("release") {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            testProguardFile("test-proguard-rules.pro")
        }
    }
}

configurations.matching { it.name.endsWith("AndroidTestLintChecksClasspath") }.configureEach {
    // checkDependencyLicenses resolves every configuration, including AGP's lint check classpaths.
    // Those don't request a Kotlin platform, so the Compose 1.7 test libraries (Coil 3 raises
    // Compose to 1.7) resolve to desktop variants that pull in Truth and java-diff-utils.
    attributes.attribute(KotlinPlatformType.attribute, KotlinPlatformType.androidJvm)
}

dependencies {
    if (project.hasProperty(com.datadog.gradle.Properties.USE_DESUGARING)) {
        coreLibraryDesugaring(libs.androidDesugaringSdk)
    }
    implementation(project(":features:dd-sdk-android-webview"))
    implementation(project(":features:dd-sdk-android-session-replay"))
    implementation(project(":features:dd-sdk-android-session-replay-compose"))
    implementation(project(":features:dd-sdk-android-logs"))
    implementation(project(":features:dd-sdk-android-trace"))
    implementation(project(":features:dd-sdk-android-rum"))
    releaseImplementation(project(":features:dd-sdk-android-profiling"))
    implementation(project(":dd-sdk-android-internal"))
    implementation(project(":integrations:dd-sdk-android-okhttp"))
    implementation(project(":integrations:dd-sdk-android-cronet"))
    implementation(libs.okHttp)
    implementation(libs.cronetPlayServices)

    implementation(platform(libs.androidXComposeBom))
    implementation(libs.androidXComposeMaterial)
    implementation(libs.coilCompose)
    implementation(libs.coil3Compose)

    implementation(libs.gson)
    implementation(libs.kotlinRuntime)
    implementation(libs.bundles.androidXSupportBase)
    implementation(libs.elmyr)
    implementation(libs.leakCanaryAndroid)

    androidTestImplementation(project(":dd-sdk-android-internal"))
    androidTestImplementation(project(":integrations:dd-sdk-android-compose"))
    androidTestImplementation(project(":features:dd-sdk-android-session-replay-compose"))
    androidTestImplementation(libs.androidXComposeMaterial)
    androidTestImplementation(project(":features:dd-sdk-android-session-replay-material"))
    androidTestImplementation(libs.androidXComposeUiTestJUnit4)
    debugImplementation(platform(libs.androidXComposeBom))
    debugImplementation(libs.androidXComposeMaterial)
    // Keep Coil's Compose runtime dependencies aligned between the app and its instrumentation.
    debugImplementation(libs.coilCompose)
    debugImplementation(libs.coil3Compose)
    debugImplementation(libs.androidXComposeUiTestManifest)
    androidTestImplementation(libs.leakCanaryInstrumentation)
    androidTestImplementation(project(":tools:unit")) {
        attributes {
            attribute(
                com.android.build.api.attributes.ProductFlavorAttr.of("platform"),
                objects.named("art")
            )
        }
    }
    androidTestImplementation(libs.assertJ)
    androidTestImplementation(libs.bundles.integrationTests)
    androidTestImplementation(libs.okHttpMock)
    androidTestImplementation(project(":features:dd-sdk-android-trace-internal"))
    androidTestImplementation(testFixtures(project(":features:dd-sdk-android-trace")))
    if (project.hasProperty(com.datadog.gradle.Properties.USE_API21_JAVA_BACKPORT)) {
        // this is needed to make AssertJ working on APIs <24
        androidTestImplementation(project(":tools:javabackport"))
    }
}

datadogBuild {
    applyKotlinConfig()
}

taskConfig<KotlinCompile> {
    compilerOptions {
        // Integration fixtures intentionally access Kotlin-internal SDK APIs via INVISIBLE_*
        // suppressions, which KGP 2.2 reports with the ERROR_SUPPRESSION diagnostic.
        freeCompilerArgs.add("-Xwarning-level=ERROR_SUPPRESSION:disabled")
    }
}
