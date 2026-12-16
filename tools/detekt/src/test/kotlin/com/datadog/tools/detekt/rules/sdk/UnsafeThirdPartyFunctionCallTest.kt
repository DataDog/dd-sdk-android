/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.tools.detekt.rules.sdk

import dev.detekt.api.Config
import dev.detekt.test.TestConfig
import dev.detekt.test.lintWithContext
import dev.detekt.test.utils.KotlinEnvironmentContainer
import dev.detekt.test.utils.createEnvironment
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
internal class UnsafeThirdPartyFunctionCallTest {

    lateinit var kotlinEnv: KotlinEnvironmentContainer

    @BeforeEach
    fun setup() {
        kotlinEnv = createEnvironment()
    }

    @Test
    fun `M resolve generic implicit receiver W lintWithContext() {handled close}`() {
        // Given
        val config = TestConfig(
            "knownThrowingCalls" to listOf("java.io.Closeable.close():java.io.IOException")
        )
        val code = """
            import java.io.Closeable
            import java.io.IOException

            fun <T : Closeable> T.closeSafely() {
                try {
                    close()
                } catch (e: IOException) {
                    // Handled by the caller.
                }
            }
        """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config).lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).isEmpty()
    }

    @Test
    fun `ignore call on internal type`() {
        // Given
        val config = TestConfig("internalPackagePrefix" to "java.io")
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `detekt unsafe call on known third party function`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `ignore call on internal package extension function`() {
        // Given
        val config = TestConfig("internalPackagePrefix" to "com.datadog")

        @Suppress("UnusedReceiverParameter")
        val code =
            """
                package com.datadog.utils

                import java.io.File

                fun File.extensionFunction(): Any = "42"

                fun test(f: File): Any {
                    return f.extensionFunction()
                }

            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `detekt unsafe call on unknown third party function`() {
        // Given
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(TestConfig())
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `detekt unsafe call on unknown third party extension function`() {
        // Given
        val config = TestConfig("internalPackagePrefix" to "com.datadog")
        val code =
            """
                package com.datadog

                import java.io.File

                fun test(f: File): Any {
                    return f.readText()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `detekt unsafe call on unknown third party function { implicit receiver }`() {
        // Given
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return with(f) { inputStream() }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(TestConfig())
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `detekt unsafe call on unknown third party function { explicit it receiver }`() {
        // Given
        @Suppress("SimpleRedundantLet")
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.let { it.inputStream() }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(TestConfig())
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `detekt unsafe call on known third party function {disambiguate signatures}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.listFiles(java.io.FileFilter?):java.io.FileNotFoundException"
        )
        val config = TestConfig(
            "knownThrowingCalls" to knownThrowingCalls,
            "treatUnknownFunctionAsThrowing" to false
        )
        val code =
            """
                import java.io.File
                import java.io.FilenameFilter
                import java.io.FileFilter
                
                fun test(f: File, ff: FileFilter, fnf: FilenameFilter) {
                    f.listFiles(ff)
                    f.listFiles(fnf)
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `detekt call with missing catch on known third party function`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.lang.ArrayIndexOutOfBoundsException
                
                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: ArrayIndexOutOfBoundsException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `detekt call with catch on unknown third party function`() {
        // Given
        val code =
            """
                import java.io.File
                import java.lang.ArrayIndexOutOfBoundsException
                
                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: ArrayIndexOutOfBoundsException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(TestConfig())
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `ignores safe call on known third party function`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.io.FileNotFoundException
                import java.lang.ArrayIndexOutOfBoundsException
                
                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: FileNotFoundException) {
                        return null
                    } catch (e: ArrayIndexOutOfBoundsException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores super-safe call on known third party function {Catch any Exception}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.io.FileNotFoundException
                import java.lang.ArrayIndexOutOfBoundsException
                
                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: Exception) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores super-safe call on known third party function {Catch any Throwable}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.io.FileNotFoundException
                import java.lang.ArrayIndexOutOfBoundsException
                
                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: Throwable) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores safe call on known third party function {Catch exception with alias}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.io.FileNotFoundException
                import java.lang.ArrayIndexOutOfBoundsException
                
                typealias FNE = java.io.FileNotFoundException
                
                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: FNE) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores nested safe call on known third party function`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.io.FileNotFoundException
                import java.io.IOException
                import java.lang.ArrayIndexOutOfBoundsException
                
                fun test(f: File): Any? {
                    try {
                        try {
                            return f.inputStream()
                        } catch (e: IOException) {
                            return null
                        } catch (e: FileNotFoundException) {
                            return null
                        }
                    } catch (e: FileNotFoundException) {
                        return null
                    } catch (e: ArrayIndexOutOfBoundsException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores call on known safe third party function`() {
        // Given
        val knownSafeCalls = listOf(
            "java.io.File.inputStream()"
        )
        val config = TestConfig("knownSafeThirdPartyCalls" to knownSafeCalls)
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores call on known safe third party function {enum entry receiver}`() {
        // Given
        val config = TestConfig(
            "knownSafeThirdPartyCalls" to listOf("java.util.concurrent.TimeUnit.toNanos(kotlin.Long)")
        )
        val code =
            """
                import java.util.concurrent.TimeUnit

                fun test(durationMs: Long): Long {
                    return TimeUnit.MILLISECONDS.toNanos(durationMs)
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores call on known safe third party function {statically imported Java function}`() {
        // Given
        val config = TestConfig(
            "knownSafeThirdPartyCalls" to listOf("java.lang.reflect.Modifier.isStatic(kotlin.Int)")
        )
        val code =
            """
                import java.lang.reflect.Modifier.isStatic

                fun test(modifiers: Int): Boolean {
                    return isStatic(modifiers)
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores safe call on known third party function {Catch parent exception}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File
                import java.io.IOException

                fun test(f: File): Any? {
                    try {
                        return f.inputStream()
                    } catch (e: IOException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores safe call on known third party function {Catch parent exception with Kotlin alias}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.readText(java.nio.charset.Charset):java.lang.IllegalStateException"
        )
        val config = TestConfig("knownThrowingCalls" to knownThrowingCalls)
        val code =
            """
                import java.io.File

                fun test(f: File): String? {
                    try {
                        return f.readText()
                    } catch (e: RuntimeException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignores safe call on known third party function {Catch parent of nested exception}`() {
        // Given
        val knownThrowingCalls = listOf(
            "com.example.Resources.getText():com.example.Resources.NotFoundException"
        )
        val config = TestConfig(
            "knownThrowingCalls" to knownThrowingCalls,
            "treatUnknownFunctionAsThrowing" to false
        )
        val code =
            """
                package com.example

                class Resources {
                    class NotFoundException : RuntimeException()

                    fun getText(): String = throw NotFoundException()
                }

                fun test(resources: Resources): String? {
                    try {
                        return resources.getText()
                    } catch (e: RuntimeException) {
                        return null
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `detekt call on known third party function {Catch and finally blocks}`() {
        // Given
        val knownThrowingCalls = listOf(
            "java.io.File.inputStream():java.io.FileNotFoundException"
        )
        val config = TestConfig(
            "knownThrowingCalls" to knownThrowingCalls,
            "treatUnknownFunctionAsThrowing" to false
        )
        val code =
            """
                import java.io.File
                import java.io.IOException

                fun test(f: File): Any? {
                    try {
                        return f.readBytes()
                    } catch (e: IOException) {
                        return f.inputStream()
                    } finally {
                        f.inputStream()
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(2)
    }

    @Test
    fun `ignores calls present in either known safe calls list`() {
        // Given - one call allowlisted in knownSafeAndroidCalls, one in knownSafeThirdPartyCalls;
        // if the lists were not combined (last-wins), one of the two calls would be flagged
        val config = TestConfig(
            "knownSafeAndroidCalls" to listOf("java.io.File.inputStream()"),
            "knownSafeThirdPartyCalls" to listOf("java.io.File.readBytes()")
        )
        val code =
            """
                import java.io.File

                fun test(f: File) {
                    f.inputStream()
                    f.readBytes()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `detekt call with missing catch on known module throwing function`() {
        // Given
        val config = TestConfig(
            "knownThrowingModuleCalls" to listOf("java.io.File.inputStream():java.io.FileNotFoundException")
        )
        val code =
            """
                import java.io.File

                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `ignores call on known module safe function`() {
        // Given
        val config = TestConfig("knownSafeModuleCalls" to listOf("java.io.File.readBytes()"))
        val code =
            """
                import java.io.File

                fun test(f: File): Any {
                    return f.readBytes()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `detekt unsafe call on unknown function {treatUnknownFunctionAsThrowing=true}`() {
        // Given
        val config = TestConfig("treatUnknownFunctionAsThrowing" to true)
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `ignore calls on unknown function {treatUnknownFunctionAsThrowing=false}`() {
        // Given
        val config = TestConfig("treatUnknownFunctionAsThrowing" to false)
        val code =
            """
                import java.io.File
                
                fun test(f: File): Any {
                    return f.inputStream()
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `detekt unsafe call on unknown constructor {treatUnknownFunctionAsThrowing=true}`() {
        // Given
        val config = TestConfig("treatUnknownFunctionAsThrowing" to true)
        val code =
            """
                import java.io.File
                
                fun test(): File {
                    return File("/path")
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(1)
    }

    @Test
    fun `ignore calls on unknown constructor {treatUnknownFunctionAsThrowing=false}`() {
        // Given
        val config = TestConfig("treatUnknownFunctionAsThrowing" to false)
        val code =
            """
                import java.io.File
                
                fun test(): File {
                    return File("/path")
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignore kotlin helper calls { let + apply + println + toString }`() {
        // Given
        val code =
            """
                import java.io.File
                
                fun test(f: File?): Any? {
                    return f?.let{
                        it.apply {
                            println(this.toString())
                        }
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(Config.empty)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignore kotlin helper calls { with + run + also + println }`() {
        // Given
        val config = TestConfig("knownSafeThirdPartyCalls" to listOf("java.io.File.readBytes()"))
        val code =
            """
                import java.io.File
                
                fun test(f: File?): Any? {
                    return with(f) {
                        this?.run {
                            this.readBytes().also {
                                println(it)
                            }
                        }
                    }
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(config)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }

    @Test
    fun `ignore kotlin helper calls { invoke }`() {
        // Given
        val code =
            """
                import java.io.File
                
                fun test(file: File, predicate: File.() -> Boolean): Boolean {
                    return predicate(file)
                }
            """.trimIndent()

        // When
        val findings = UnsafeThirdPartyFunctionCall(Config.empty)
            .lintWithContext(kotlinEnv, code)

        // Then
        assertThat(findings).hasSize(0)
    }
}
