import com.android.build.api.variant.LibraryAndroidComponentsExtension
import io.gitlab.arturbosch.detekt.Detekt

/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

plugins {
    id("io.gitlab.arturbosch.detekt")
}

dependencies {
    detektPlugins(project(":tools:detekt"))
}

val detektConfigFiles = listOf(
    rootProject.file("detekt.yml"),
    rootProject.file("detekt_custom_safe_calls_android.yml"),
    rootProject.file("detekt_custom_safe_calls_third_party.yml"),
    rootProject.file("detekt_custom_unsafe_calls.yml")
)

detekt {
    config.setFrom(detektConfigFiles)
    ignoredVariants = listOf("release")
}

tasks.withType<Detekt>().configureEach {
    jvmTarget = "17"
    reports {
        sarif.required = false
        html.required = false
        xml.required = false
        txt.required = false
        md.required = false
    }
}

// Disable the default task named "detekt" since it does not run type resolution
// Use it purely as a nicely named umbrella task
tasks.detekt {
    isEnabled = false

    dependsOn(
        tasks.named("detektMain"),
        tasks.named("detektTest")
    )
}

// Record which safe-call allow-list entries actually matched, for the
// `detektPruneStaleCalls` root task. The path is delivered via a generated config file
// (detekt analyzes in process-isolated workers where Gradle system properties don't
// propagate). Wiring activates only when the prune task is requested — correct, not just
// an optimization: the generated config is a Detekt task input, so adding it for the
// prune run invalidates UP-TO-DATE state and forces fresh analysis. It runs in
// `afterEvaluate` because the detekt plugin applies `config.setFrom(...)` to its tasks
// in AGP variant callbacks after project evaluation, clearing earlier config additions.
project.afterEvaluate {
    val isPruneRequested = gradle.startParameter.taskNames.any {
        it.substringAfter(':') == "detektPruneStaleCalls"
    }
    if (isPruneRequested) {
        tasks.withType<Detekt>().configureEach {
            val matchedCallsFile = layout.buildDirectory.file("detekt-matched/$name.txt")
            val matchedCallsConfigFile = layout.buildDirectory.file("detekt-matched/$name-config.yml")

            val configFile = matchedCallsConfigFile.get().asFile
            configFile.parentFile.mkdirs()
            configFile.writeText(
                """
                    datadog:
                      UnsafeThirdPartyFunctionCall:
                        matchedCallsOutputPath: '${matchedCallsFile.get().asFile.absolutePath}'
                """.trimIndent() + "\n"
            )

            // Prepend this task's config file instead of appending: detekt resolves
            // relative config values (e.g. `licenseTemplateFile: 'license.template'` in
            // detekt.yml) against the directory of the LAST config file, so the existing
            // repo-root files must stay at the end and the generated file goes in front.
            val existingConfigFiles = config.files.toList()
            config.setFrom(configFile)
            config.from(existingConfigFiles)

            // Reset the matched-calls file on every actual execution: a stale file from a
            // previous run would keep pruned entries alive. `doFirst` is skipped when the
            // task is UP-TO-DATE — exactly the case where the previous matches still describe
            // the current inputs, so keeping them is correct there.
            doFirst {
                matchedCallsFile.get().asFile.delete()
            }
        }
    }
}

// testFixtures is an Android source set and isn't picked up by the detekt/AGP on AGP 8, this should
// be able to be deleted in AGP 9 and covered by `detektTest`
extensions.getByType<LibraryAndroidComponentsExtension>().onVariants { variant ->
    if (variant.name == "debug") {
        variant.testFixtures?.let { testFixtures ->
            val detektTestFixtures = tasks.register<Detekt>("detektTestFixtures") {
                source(layout.projectDirectory.dir("src/testFixtures/kotlin"))
                config.setFrom(detektConfigFiles)
                classpath.setFrom(testFixtures.compileClasspath)
            }
            tasks.detekt {
                dependsOn(detektTestFixtures)
            }
        }
    }
}
