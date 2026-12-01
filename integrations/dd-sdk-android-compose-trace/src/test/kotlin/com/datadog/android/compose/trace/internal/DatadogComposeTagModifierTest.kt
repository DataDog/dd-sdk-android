/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.compose.trace.internal

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsModifier
import androidx.compose.ui.semantics.getOrNull
import com.datadog.android.internal.compose.ComposeTag
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith

@ExtendWith(ForgeExtension::class)
internal class DatadogComposeTagModifierTest {

    @Test
    fun `M store tag under shared compose tag property name W datadogComposeTagSemantics()`(
        @StringForgery fakeTag: String
    ) {
        // When
        val modifier = Modifier.datadogComposeTagSemantics(fakeTag)

        // Then
        check(modifier is SemanticsModifier)
        val config = modifier.semanticsConfiguration
        assertThat(config.getOrNull(DatadogComposeTagPropertyKey)).isEqualTo(fakeTag)
        val matchingEntry = config.firstOrNull { (key, _) ->
            key.name == ComposeTag.SEMANTICS_PROPERTY_NAME
        }
        assertThat(matchingEntry?.value).isEqualTo(fakeTag)
    }
}
