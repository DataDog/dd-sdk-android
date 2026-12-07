/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

plugins { alias(libs.plugins.kotlinSPGradlePlugin) }

dependencies {
    compileOnly(project(":annotations"))
    implementation(libs.gson)
    implementation(libs.orgJson)
    ksp(project(":ksp"))

    testImplementation(project(":builder-only-tests"))
}

kotlin { compilerOptions.allWarningsAsErrors.set(true) }
