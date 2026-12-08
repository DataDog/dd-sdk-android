/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class JsonJavaInteropTest {
    @Test
    fun `M expose JSON methods to Java W ordinary()+nested()+enumValue()+unionValue()+objectValue()`() {
        // When
        val ordinary = JsonJavaInterop.ordinary()
        val nested = JsonJavaInterop.nested()
        val enumValue = JsonJavaInterop.enumValue()
        val union = JsonJavaInterop.unionValue()
        val objectValue = JsonJavaInterop.objectValue()

        // Then
        assertThat(ordinary.value).isEqualTo("java child")
        assertThat(nested.id).isEqualTo(42L)
        assertThat(enumValue).isEqualTo(EventImpl.State.OK)
        assertThat(union).isInstanceOf(EventImpl.Path.Text::class.java)
        assertThat((union as EventImpl.Path.Text).item).isEqualTo("java union")
        assertThat(objectValue).isSameAs(EmptyEvent)
        assertThat(objectValue.type).isEqualTo("empty")
        assertThat(objectValue.toJson().asJsonObject.get("type").asString).isEqualTo("empty")
    }
}
