/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

internal class JsonFlagsTest {
    @Test
    fun `M preserve independent JSON and builder flags W build()+toJson()+fromJson()`() {
        // Given
        val child = JsonChild("value")

        // When
        val owner = JsonOwner.Builder(child).build()
        val json = owner.toJson()
        val restored = JsonOwner.fromJson(json.toString())

        // Then
        assertThat(owner.child).isSameAs(child)
        assertThat(json.asJsonObject.getAsJsonObject("child").get("value").asString).isEqualTo("value")
        assertThat(restored.child.value).isEqualTo(child.value)
        assertThat(restored.toJson()).isEqualTo(json)
    }
}
