/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.internal

import com.datadog.android.DatadogSite
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.MethodSource

@ExtendWith(ForgeExtension::class)
internal class DatadogSiteExtensionsTest {

    // region getFlagsEndpoint - With Custom Domain

    @ParameterizedTest
    @MethodSource("supportedSitesWithCustomDomain")
    fun `M build flags endpoint W getFlagsEndpoint() { supported sites with custom domain }`(
        site: DatadogSite,
        expectedHostSuffix: String,
        @StringForgery customerDomain: String
    ) {
        // When
        val result = site.getFlagsEndpoint(customerDomain)

        // Then
        assertThat(result).isEqualTo("https://$customerDomain.$expectedHostSuffix/precompute-assignments")
    }

    // endregion

    // region getFlagsEndpoint - With Default Domain

    @ParameterizedTest
    @MethodSource("supportedSitesWithDefaultDomain")
    fun `M build flags endpoint W getFlagsEndpoint() { supported sites with compute domain }`(
        site: DatadogSite,
        expectedHost: String
    ) {
        // When
        val result = site.getFlagsEndpoint("compute")

        // Then
        assertThat(result).isEqualTo("https://$expectedHost/precompute-assignments")
    }

    // endregion

    // region getFlagsEndpoint - Error Cases

    @ParameterizedTest
    @EnumSource(DatadogSite::class, names = ["US1_FED", "US2_FED"])
    fun `M return null W getFlagsEndpoint() { unsupported site }`(
        site: DatadogSite,
        @StringForgery customerDomain: String
    ) {
        // When
        val result = site.getFlagsEndpoint(customerDomain)

        // Then
        assertThat(result).isNull()
    }

    // endregion

    // region getFlagsEndpoint - Edge Cases

    @ParameterizedTest
    @MethodSource("edgeCaseCustomerDomains")
    fun `M handle edge case customer domains W getFlagsEndpoint() { various edge cases }`(
        site: DatadogSite,
        customerDomain: String,
        expectedHost: String
    ) {
        // When
        val result = site.getFlagsEndpoint(customerDomain)

        // Then
        assertThat(result).isEqualTo("https://$expectedHost/precompute-assignments")
    }

    // endregion

    companion object {
        @JvmStatic
        fun supportedSitesWithCustomDomain(): List<Arguments> = listOf(
            Arguments.of(DatadogSite.US1, "ff-cdn.datadoghq.com"),
            Arguments.of(DatadogSite.US3, "ff-cdn.us3.datadoghq.com"),
            Arguments.of(DatadogSite.US5, "ff-cdn.us5.datadoghq.com"),
            Arguments.of(DatadogSite.AP1, "ff-cdn.ap1.datadoghq.com"),
            Arguments.of(DatadogSite.AP2, "ff-cdn.ap2.datadoghq.com"),
            Arguments.of(DatadogSite.UK1, "ff-cdn.uk1.datadoghq.com"),
            Arguments.of(DatadogSite.EU1, "ff-cdn.datadoghq.eu"),
            Arguments.of(DatadogSite.STAGING, "ff-cdn.datad0g.com")
        )

        @JvmStatic
        fun supportedSitesWithDefaultDomain(): List<Arguments> = listOf(
            Arguments.of(DatadogSite.US1, "compute.ff-cdn.datadoghq.com"),
            Arguments.of(DatadogSite.US3, "compute.ff-cdn.us3.datadoghq.com"),
            Arguments.of(DatadogSite.US5, "compute.ff-cdn.us5.datadoghq.com"),
            Arguments.of(DatadogSite.AP1, "compute.ff-cdn.ap1.datadoghq.com"),
            Arguments.of(DatadogSite.AP2, "compute.ff-cdn.ap2.datadoghq.com"),
            Arguments.of(DatadogSite.UK1, "compute.ff-cdn.uk1.datadoghq.com"),
            Arguments.of(DatadogSite.EU1, "compute.ff-cdn.datadoghq.eu"),
            Arguments.of(DatadogSite.STAGING, "compute.ff-cdn.datad0g.com")
        )

        @Suppress("unused")
        @JvmStatic
        fun edgeCaseCustomerDomains(): List<Arguments> = listOf(
            // Domain with hyphens and underscores (special characters)
            Arguments.of(DatadogSite.US1, "test-domain_123", "test-domain_123.ff-cdn.datadoghq.com"),
            // Numeric-only domain
            Arguments.of(DatadogSite.US3, "12345", "12345.ff-cdn.us3.datadoghq.com"),
            // Domain with dots (subdomain-like)
            Arguments.of(DatadogSite.EU1, "my.customer.domain", "my.customer.domain.ff-cdn.datadoghq.eu")
        )
    }
}
