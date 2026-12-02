/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal.signing.payload

import com.datadog.android.flags.internal.signing.payload.DnsNames.Role
import org.junit.jupiter.api.Test

/** The name constraint tables of rustls-webpki 0.103.17 `subject_name/dns_name.rs` tests. */
internal class DnsNamesTest {

    private object Malformed

    private fun result(presented: String, constraint: String, role: Role): Any =
        DnsNames.matches(presented.toByteArray(), constraint.toByteArray(), role) ?: Malformed

    private fun check(table: List<Triple<String, String, Any>>, role: Role) {
        for ((presented, constraint, want) in table) {
            assertEquals("'$presented' vs constraint '$constraint' ($role)", want, result(presented, constraint, role))
        }
    }

    @Test
    fun presentedMatchesConstraint() = check(
        listOf(
            Triple(".", "", Malformed),
            Triple("www.example.com.", "", Malformed),
            Triple("www.example.com.", "www.example.com.", Malformed),
            Triple("www.example.com", ".", Malformed),
            Triple("www.example.com", "www.example.com.", Malformed),
            Triple("www.example.com", "*.example.com", Malformed),
            Triple("", "", Malformed),
            Triple("example.com", "", true),
            Triple("*.example.com", "", true),
            Triple("www.example.com", ".example.com", true),
            Triple("www.example.com", ".EXAMPLE.COM", true),
            Triple("www.example.com", ".axample.com", false),
            Triple("www.example.com", ".xample.com", false),
            Triple("www.example.com", ".exampl.com", false),
            Triple("badexample.com", ".example.com", false),
            Triple("www.example.com", "example.com", true),
            Triple("www.example.com", "EXAMPLE.COM", true),
            Triple("www.example.com", "axample.com", false),
            Triple("www.example.com", "xample.com", false),
            Triple("www.example.com", "exampl.com", false),
            Triple("badexample.com", "example.com", false),
            Triple("*.example.com", ".example.com", true),
            Triple("*.example.com", "example.com", true),
            Triple("*.example.com", "www.example.com", false),
            Triple("*.example.com", "www.EXAMPLE.COM", false),
            Triple("*.example.com", "www.axample.com", false),
            Triple("*.example.com", ".xample.com", false),
            Triple("*.example.com", "xample.com", false),
            Triple("*.example.com", ".exampl.com", false),
            Triple("*.example.com", "exampl.com", false),
            Triple("www.example.com", "www.example.com", true)
        ),
        Role.PERMITTED
    )

    @Test
    fun wildcardSanNotContainedInConstraint() = check(
        listOf(
            Triple("*.example.com", "www.example.com", false),
            Triple("*.www.example.com", "www.example.com", true),
            Triple("*.example.com", "a.b.example.com", false),
            Triple("*.b.example.com", "a.b.example.com", false)
        ),
        Role.PERMITTED
    )

    @Test
    fun wildcardSanCouldMatchExcludedSubtree() = check(
        listOf(
            Triple("*.example.com", "example.com", true),
            Triple("*.example.com", ".example.com", true),
            Triple("*.example.com", "www.example.com", true),
            Triple("*.example.com", "www.EXAMPLE.COM", true),
            Triple("*.example.com", "a.b.example.com", false),
            Triple("*.example.com", "www.other.com", false)
        ),
        Role.EXCLUDED
    )

    @Test
    fun fixtureNamesUnderFixtureConstraints() {
        assertEquals(true, result("config.datadoghq.com", "datadoghq.com", Role.PERMITTED))
        assertEquals(false, result("config.datadoghq.eu", "datadoghq.com", Role.PERMITTED))
        assertEquals(false, result("config.notdatadoghq.com", "datadoghq.com", Role.PERMITTED))
        assertEquals(true, result("datadoghq.com", "datadoghq.com", Role.PERMITTED))
    }

    @Test
    fun pinMatchesLikeWebpki() {
        val ref = Role.REFERENCE
        assertEquals(
            true,
            DnsNames.matches("config.datadoghq.com".toByteArray(), "config.datadoghq.com".toByteArray(), ref)
        )
        assertEquals(
            true,
            DnsNames.matches("CONFIG.datadoghq.com".toByteArray(), "config.datadoghq.com".toByteArray(), ref)
        )
        assertEquals(
            true,
            DnsNames.matches("config.datadoghq.com".toByteArray(), "config.datadoghq.com.".toByteArray(), ref)
        )
        assertEquals(true, DnsNames.matches("*.datadoghq.com".toByteArray(), "config.datadoghq.com".toByteArray(), ref))
        assertEquals(
            false,
            DnsNames.matches("*.datadoghq.com".toByteArray(), "a.config.datadoghq.com".toByteArray(), ref)
        )
        assertEquals(
            false,
            DnsNames.matches("config.datadoghq.eu".toByteArray(), "config.datadoghq.com".toByteArray(), ref)
        )
        assertEquals(
            null,
            DnsNames.matches("config.datadoghq.com.".toByteArray(), "config.datadoghq.com".toByteArray(), ref)
        )
    }

    @Test
    fun referenceNames() {
        assertTrue(DnsNames.isValid("config.datadoghq.com".toByteArray(), Role.REFERENCE, false))
        assertTrue(DnsNames.isValid("config.datadoghq.com.".toByteArray(), Role.REFERENCE, false))
        for (bad in listOf(
            "", ".", "a..b", "-a.com", "a-.com", "a.123", "a b.com", "*.datadoghq.com",
            "x".repeat(64) + ".com", "a.com.."
        )) {
            assertFalse("'$bad'", DnsNames.isValid(bad.toByteArray(), Role.REFERENCE, false))
        }
    }
}
