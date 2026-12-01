/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

import com.datadog.gradle.repositories.DatadogRepositories

pluginManagement {
    resolutionStrategy {
        eachPlugin {
            // Unmock doesn't publish a plugin marker artifact, so map its id to the implementation module.
            if (requested.id.id == "de.mobilej.unmock" && requested.version != null) {
                useModule("com.github.bjoernq:unmockplugin:${requested.version}")
            }
        }
    }

    // Repository definitions shared with build-logic.
    includeBuild("./gradle/settings-plugin")
    includeBuild("./build-logic-settings")
}

plugins {
    id("com.datadog.gradle.repositories")
    id("com.datadog.gradle.build-cache")
}

// Build logic (convention plugins + build-time code generators) lives in its own build so that
// editing it doesn't invalidate the whole project the way a `buildSrc` change does.
includeBuild("./build-logic")

val datadogRepositories = DatadogRepositories(providers)

pluginManagement.repositories {
    mavenLocal {
        content {
            includeGroupAndSubgroups("com.datadoghq")
        }
    }
    datadogRepositories.gradlePluginPortalDepotProxied(this)
    datadogRepositories.googleConstrained(this)
    datadogRepositories.mavenCentralDepotProxied(this)
}

dependencyResolutionManagement {
    @Suppress("UnstableApiUsage")
    repositories {
        repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
        mavenLocal {
            content {
                includeGroupAndSubgroups("com.datadoghq")
            }
        }
        datadogRepositories.mavenCentralDepotProxied(this)
        datadogRepositories.googleConstrained(this)
        datadogRepositories.jitpackConstrained(this)
    }
}

// CORE LIBRARY
include(":dd-sdk-android-core")
include(":dd-sdk-android-internal")

// MAIN FEATURE LIBRARIES
include(":features:dd-sdk-android-trace-api")
include(":features:dd-sdk-android-trace-internal")
include(":features:dd-sdk-android-rum")
include(":features:dd-sdk-android-rum-internal")
include(":features:dd-sdk-android-rum-prelaunch")
include(":features:dd-sdk-android-rum-debug-widget")
include(":features:dd-sdk-android-logs")
include(":features:dd-sdk-android-ndk")
include(":features:dd-sdk-android-trace")
include(":features:dd-sdk-android-webview")
include(":features:dd-sdk-android-session-replay")
include(":features:dd-sdk-android-session-replay-compose")
include(":features:dd-sdk-android-session-replay-material")
include(":features:dd-sdk-android-trace-otel")
include(":features:dd-sdk-android-flags")
include(":features:dd-sdk-android-flags-openfeature")
include(":features:dd-sdk-android-profiling")

// INTEGRATION LIBRARIES
include(":integrations:dd-sdk-android-apollo")
include(":integrations:dd-sdk-android-coil")
include(":integrations:dd-sdk-android-coil3")
include(":integrations:dd-sdk-android-compose")
include(":integrations:dd-sdk-android-compose-trace")
include(":integrations:dd-sdk-android-cronet")
include(":integrations:dd-sdk-android-fresco")
include(":integrations:dd-sdk-android-glide")
include(":integrations:dd-sdk-android-rx")
include(":integrations:dd-sdk-android-sqldelight")
include(":integrations:dd-sdk-android-timber")
include(":integrations:dd-sdk-android-tv")
include(":integrations:dd-sdk-android-okhttp")
include(":integrations:dd-sdk-android-okhttp-otel")
include(":integrations:dd-sdk-android-rum-coroutines")
include(":integrations:dd-sdk-android-trace-coroutines")

// TESTING UTILS
include(":reliability:stub-core")
include(":reliability:stub-feature")

// SINGLE FEATURE INTEGRATION TESTS
include(":reliability:single-fit:logs")
include(":reliability:single-fit:rum")
include(":reliability:single-fit:trace")
include(":reliability:single-fit:okhttp")
include(":reliability:single-fit:profiling")
include(":reliability:single-fit:flags")

// CORE INTEGRATION TESTS
include(":reliability:core-it")

// BACKEND INTEGRATION TESTS
include(":reliability:with-backend")

// LEGACY TESTS
include(":instrumented:integration")

// SAMPLE PROJECTS
include(":sample:kotlin")
include(":sample:kotlin:sqldelight")
include(":sample:tv")
include(":sample:wear")
include(":sample:vendor-lib")
include(":sample:benchmark")
include(":sample:automotive")

// TOOLCHAIN
include(":tools:detekt")
include(":tools:unit")
include(":tools:noopfactory")
include(":tools:javabackport")
include(":tools:lint")
include(":tools:benchmark")
