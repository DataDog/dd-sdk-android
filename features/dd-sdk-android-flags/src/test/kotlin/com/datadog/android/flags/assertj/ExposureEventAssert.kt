/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.flags.assertj

import com.datadog.android.flags.internal.model.ExposureEvent
import com.google.gson.Gson
import org.assertj.core.api.AbstractObjectAssert
import org.assertj.core.api.Assertions.assertThat

internal class ExposureEventAssert(actual: ExposureEvent) :
    AbstractObjectAssert<ExposureEventAssert, ExposureEvent>(actual, ExposureEventAssert::class.java) {

    fun hasTimestamp(expected: Long): ExposureEventAssert {
        assertThat(actual.timestamp)
            .overridingErrorMessage("Expected timestamp to be $expected but was ${actual.timestamp}")
            .isEqualTo(expected)
        return this
    }

    fun hasFlagKey(expected: String): ExposureEventAssert {
        assertThat(actual.flag.key)
            .overridingErrorMessage("Expected flag key to be $expected but was ${actual.flag.key}")
            .isEqualTo(expected)
        return this
    }

    fun hasAllocationKey(expected: String): ExposureEventAssert {
        assertThat(actual.allocation.key)
            .overridingErrorMessage("Expected allocation key to be $expected but was ${actual.allocation.key}")
            .isEqualTo(expected)
        return this
    }

    fun hasVariantKey(expected: String): ExposureEventAssert {
        assertThat(actual.variant.key)
            .overridingErrorMessage("Expected variant key to be $expected but was ${actual.variant.key}")
            .isEqualTo(expected)
        return this
    }

    fun hasSubjectId(expected: String): ExposureEventAssert {
        assertThat(actual.subject.id)
            .overridingErrorMessage("Expected subject id to be $expected but was ${actual.subject.id}")
            .isEqualTo(expected)
        return this
    }

    fun hasSubjectAttributes(expected: Map<String, String>): ExposureEventAssert {
        val attributes = actual.subject.attributes.additionalProperties
        assertThat(attributes)
            .overridingErrorMessage("Expected subject attributes to be $expected but was $attributes")
            .isEqualTo(expected)
        return this
    }

    fun hasFeatures(expected: Map<String, Any>): ExposureEventAssert {
        val features = actual.features?.additionalProperties
        assertThat(features)
            .overridingErrorMessage("Expected features to be $expected but was $features")
            .isEqualTo(expected)
        val json = actual.toJson().asJsonObject.get("features")
        assertThat(json)
            .overridingErrorMessage("Expected serialized features to be $expected but was $json")
            .isEqualTo(Gson().toJsonTree(expected))
        return this
    }

    fun hasNoFeatures(): ExposureEventAssert {
        assertThat(actual.features)
            .overridingErrorMessage("Expected no features but was ${actual.features}")
            .isNull()
        assertThat(actual.toJson().asJsonObject.has("features"))
            .overridingErrorMessage("Expected no serialized features")
            .isFalse()
        return this
    }

    companion object {
        fun assertThatExposureEvent(actual: ExposureEvent): ExposureEventAssert = ExposureEventAssert(actual)
    }
}
