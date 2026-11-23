/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.tools.detekt.rules.sdk

import dev.detekt.api.Config
import dev.detekt.test.lint
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
internal class PublicDataClassTest {

    private val testedRule = PublicDataClass(Config.empty)

    @Test
    fun `M report implicit public data class W lint`() {
        // Given
        val code = "data class Model(val value: String)"

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
        assertThat(findings.single().message)
            .isEqualTo(
                "Data class Model is exposed in the public API. Use a regular class or make it internal."
            )
    }

    @Test
    fun `M report explicit public data class W lint`() {
        // Given
        val code = "public data class Model(val value: String)"

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `M report public data class with hidden constructor W lint`(forge: Forge) {
        // Given
        val visibility = forge.anElementFrom("internal", "private")
        val code = "data class Model $visibility constructor(val value: String)"

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `M ignore hidden data class W lint`(forge: Forge) {
        // Given
        val visibility = forge.anElementFrom("internal", "private")
        val code = "$visibility data class Model(val value: String)"

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M report nested public data class W lint`(forge: Forge) {
        // Given
        val container = forge.anElementFrom("class", "object", "interface")
        val code = """
            $container Container {
                data class Model(val value: String)
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `M ignore nested data class in hidden ancestor W lint`(forge: Forge) {
        // Given
        val visibility = forge.anElementFrom("internal", "private")
        val container = forge.anElementFrom("class", "object")
        val code = """
            $visibility $container Outer {
                class Middle {
                    data class Model(val value: String)
                }
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M report public data class in companion W lint`() {
        // Given
        val code = """
            class Container {
                companion object {
                    data class Model(val value: String)
                }
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `M ignore public data class in private companion W lint`() {
        // Given
        val code = """
            class Container {
                private companion object {
                    data class Model(val value: String)
                }
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M report protected data class in inheritable class W lint`(forge: Forge) {
        // Given
        val modality = forge.anElementFrom("open", "abstract", "sealed")
        val code = """
            $modality class Container {
                protected data class Model(val value: String)
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `M report data class inside protected inheritable ancestor W lint`() {
        // Given
        val code = """
            open class Container {
                protected class Nested {
                    data class Model(val value: String)
                }
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `M ignore protected data class in final class W lint`() {
        // Given
        val code = """
            class Container {
                protected data class Model(val value: String)
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M ignore data class inside protected final ancestor W lint`() {
        // Given
        val code = """
            class Container {
                protected class Nested {
                    data class Model(val value: String)
                }
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M ignore local data class W lint`() {
        // Given
        val code = """
            fun create() {
                data class Model(val value: String)
            }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M ignore local data class in property accessor W lint`() {
        // Given
        val code = """
            val value: String
                get() {
                    data class Model(val value: String)
                    return Model("").value
                }
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M ignore regular public class W lint`() {
        // Given
        val code = "class Model(val value: String)"

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `M report public data class in internal package W lint`() {
        // Given
        val code = """
            package com.datadog.android.feature.internal

            data class Model(val value: String)
        """.trimIndent()

        // When
        val findings = testedRule.lint(code)

        // Then
        assertThat(findings).hasSize(1)
    }
}
