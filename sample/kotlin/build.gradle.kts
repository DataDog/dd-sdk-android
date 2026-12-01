/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.config.AndroidConfig
import com.datadog.gradle.config.SAMPLE_APP_REGIONS
import com.datadog.gradle.config.configureFlavorForSampleApp
import com.datadog.gradle.config.java17
import com.datadog.gradle.config.taskConfig
import com.datadog.gradle.plugin.InstrumentationMode
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.util.Locale

plugins {
    // Apply ktlint before AGP: built-in Kotlin otherwise causes duplicate ktlint tasks.
    id("ktlint")

    // Build
    id("com.android.application")
    alias(libs.plugins.composeCompilerPlugin)
    alias(libs.plugins.sqlDelightGradlePlugin)
    id("com.google.devtools.ksp")
    id("datadogBuildConfig")
    id("detekt-common")
    alias(libs.plugins.datadogGradlePlugin)
}

detekt {
    // Regions share Kotlin sources and dependencies.
    ignoredFlavors.addAll(SAMPLE_APP_REGIONS.filter { it != "us1" })
}

sqldelight {
    databases {
        create("LogsDatabase") {
            packageName.set("com.datadog.android.sample")
        }
    }
}

@Suppress("StringLiteralDuplication")
android {
    compileSdk = AndroidConfig.TARGET_SDK
    buildToolsVersion = AndroidConfig.BUILD_TOOLS_VERSION

    defaultConfig {
        minSdk = AndroidConfig.MIN_SDK
        targetSdk = AndroidConfig.TARGET_SDK
        versionCode = AndroidConfig.VERSION.code
        versionName = AndroidConfig.VERSION.name

        buildFeatures {
            buildConfig = true
        }

        vectorDrawables.useSupportLibrary = true
        externalNativeBuild {
            cmake {
                cppFlags.add("-std=c++14")
            }
        }
    }

    namespace = "com.datadog.android.sample"

    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        java17()
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    flavorDimensions += listOf("site")
    productFlavors {
        SAMPLE_APP_REGIONS.forEachIndexed { index, region ->
            register(region) {
                isDefault = index == 0
                dimension = "site"
                configureFlavorForSampleApp(project, this, project.rootDir)
            }
        }
    }

    packaging {
        resources {
            excludes += "META-INF/*"
        }
    }

    externalNativeBuild {
        cmake {
            path = File("$projectDir/src/main/cpp/CMakeLists.txt")
            version = libs.versions.cmake.get()
        }
    }
    ndkVersion = libs.versions.ndk.get()

    val e2ePassword = providers.environmentVariable("E2E_STORE_PASSWD").orNull
    signingConfigs {
        if (e2ePassword != null) {
            create("release") {
                storeFile = File(project.rootDir, "sample-android.keystore")
                storePassword = e2ePassword
                keyAlias = "dd-sdk-android"
                keyPassword = e2ePassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            isMinifyEnabled = false
        }

        getByName("release") {
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = if (e2ePassword != null) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
}

androidComponents {
    onVariants { variant ->
        val apiKey = providers.environmentVariable("DD_API_KEY").orNull
        @Suppress("UnstableApiUsage")
        if (variant.isMinifyEnabled && !apiKey.isNullOrEmpty()) {
            val variantCapitalized = variant.name.replaceFirstChar { it.uppercaseChar() }
            tasks
                .named { it == "package$variantCapitalized" }.configureEach {
                    finalizedBy("uploadMapping$variantCapitalized")
                    finalizedBy("uploadNdkSymbolFiles$variantCapitalized")
                }
        }
    }
}

datadog {
    composeInstrumentation = InstrumentationMode.AUTO
    // since the upload job is on Gitlab, default url will be different
    remoteRepositoryUrl = "https://github.com/DataDog/dd-sdk-android"
    variants {
        SAMPLE_APP_REGIONS.forEach {
            register(it) {
                site = it.uppercase(Locale.US)
            }
        }
    }
}

dependencies {
    // Datadog Libraries
    implementation(project(":features:dd-sdk-android-logs"))
    implementation(project(":features:dd-sdk-android-flags"))
    implementation(project(":features:dd-sdk-android-flags-openfeature"))
    implementation(project(":features:dd-sdk-android-rum"))
    implementation(project(":features:dd-sdk-android-rum-debug-widget"))
    implementation(project(":features:dd-sdk-android-trace"))
    implementation(project(":features:dd-sdk-android-trace-otel"))
    implementation(project(":features:dd-sdk-android-ndk"))
    implementation(project(":features:dd-sdk-android-webview"))
    implementation(project(":features:dd-sdk-android-session-replay"))
    implementation(project(":features:dd-sdk-android-session-replay-material"))
    implementation(project(":features:dd-sdk-android-session-replay-compose"))
    implementation(project(":features:dd-sdk-android-profiling"))
    implementation(project(":integrations:dd-sdk-android-trace-coroutines"))
    implementation(project(":integrations:dd-sdk-android-rum-coroutines"))
    implementation(project(":integrations:dd-sdk-android-rx"))
    implementation(project(":integrations:dd-sdk-android-timber"))
    implementation(project(":integrations:dd-sdk-android-coil"))
    implementation(project(":integrations:dd-sdk-android-coil3"))
    implementation(project(":integrations:dd-sdk-android-glide"))
    implementation(project(":integrations:dd-sdk-android-fresco"))
    implementation(project(":integrations:dd-sdk-android-sqldelight"))
    implementation(project(":integrations:dd-sdk-android-compose"))
    implementation(project(":integrations:dd-sdk-android-cronet"))
    implementation(project(":integrations:dd-sdk-android-okhttp"))
    implementation(project(":integrations:dd-sdk-android-okhttp-otel"))

    // Desugaring SDK
    coreLibraryDesugaring(libs.androidDesugaringSdk)

    // Sample modules
    implementation(project(":sample:vendor-lib"))

    implementation(libs.kotlinRuntime)

    // Android dependencies
    implementation(libs.cronetPlayServices)
    implementation(libs.bundles.androidXNavigation)
    implementation(libs.androidXAppCompat)
    implementation(platform(libs.androidXComposeSampleBom))
    implementation(libs.bundles.androidXCompose)
    implementation(libs.androidXComposeMaterialIconsCore)
    implementation(libs.androidXComposeUiToolingPreview)
    debugImplementation(libs.androidXComposeUiTooling)
    implementation(libs.androidXLifecycleCompose)
    implementation(libs.material3Android)
    implementation(libs.googleAccompanistAppCompatTheme)
    implementation(libs.googleAccompanistPager)
    implementation(libs.googleAccompanistPagerIndicators)
    implementation(libs.googleMaterial)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.kotlinx.serialization.core)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation("androidx.media:media:1.3.1")
    implementation("androidx.vectordrawable:vectordrawable:1.1.0")
    implementation("androidx.legacy:legacy-support-v4:1.0.0")
    implementation("androidx.lifecycle:lifecycle-extensions:2.2.0")
    implementation("androidx.preference:preference-ktx:1.1.1")

    // Image Loading Library
    implementation(libs.coil)
    implementation(libs.coilCompose)
    implementation(libs.coil3)
    implementation(libs.coil3Compose)
    implementation(libs.coil3NetworkOkHttp)
    implementation(libs.bundles.fresco)
    implementation(libs.bundles.glide)
    implementation(libs.picasso)
    ksp(libs.glideKsp)

    // Local Storage
    implementation(libs.sqlDelightSample)
    implementation(libs.room)
    ksp(libs.roomCompiler)

    // Multithreading
    implementation(libs.rxJava3)
    implementation(libs.retrofitRxJava3Adapter)
    implementation(libs.rxJava3Android)
    implementation(libs.coroutinesCore)

    // Network
    implementation(libs.retrofit)
    implementation(libs.retrofitConverterGson)
    implementation(libs.okHttp)
    implementation(libs.gson)
    implementation("com.launchdarkly:okhttp-eventsource:2.5.0")

    // Misc
    implementation(libs.timber)
    api("com.facebook.stetho:stetho:1.6.0")

    // Leak detection
    debugImplementation(libs.leakCanaryAndroid)
}

datadogBuild {
    applyKotlinConfig(evaluateWarningsAsErrors = false)
    applyJunitConfig()
}

taskConfig<KotlinCompile> {
    compilerOptions {
        optIn.add("kotlin.RequiresOptIn")
    }
}

tasks.register("lintRelease") {
    group = "verification"
    description = "Runs release lint on the US1 sample flavor."
    dependsOn("lintUs1Release")
}
