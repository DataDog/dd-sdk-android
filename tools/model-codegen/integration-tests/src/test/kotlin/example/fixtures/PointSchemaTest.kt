/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package example.fixtures

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import example.fixtures.schema.PublicPoint as SchemaPublicPoint

internal class PointSchemaTest {
    @Test
    fun `M match Kotlin point API W build()+invoke()+toJson()+fromJsonObject()`() {
        // Given
        val fakeX = Int.MAX_VALUE
        val fakeY: Int? = Int.MIN_VALUE
        val extras = mutableMapOf<String, Any?>("label" to "point", "empty" to null)

        // When
        val kotlinPoint = PublicPoint.Builder(additionalProperties = extras, x = fakeX).setY(fakeY).build()
        val schemaPoint = SchemaPublicPoint(additionalProperties = extras, x = fakeX) {
            y = fakeY
        }
        val internalPoint = InternalPoint(x = fakeX, y = fakeY, additionalProperties = extras)
        val expected = kotlinPoint.toJson()
        val restored = SchemaPublicPoint.JsonAdapter.fromJsonObject(expected.asJsonObject)

        // Then
        val restoredX: Int = restored.x
        val restoredY: Int? = restored.y
        assertThat(restoredX).isEqualTo(fakeX)
        assertThat(restoredY).isEqualTo(fakeY)
        assertThat(schemaPoint.toJson()).isEqualTo(expected)
        assertThat(SchemaPublicPoint.JsonAdapter.toJson(schemaPoint)).isEqualTo(expected)
        assertThat(InternalPointJsonAdapter.toJson(internalPoint)).isEqualTo(expected)
        assertThat(restored.toJson()).isEqualTo(expected)
    }
}
