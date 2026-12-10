/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.model.ResourceEvent
import com.datadog.android.rum.utils.forge.Configurator
import com.datadog.android.utils.verifyLog
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.quality.Strictness
import java.math.BigDecimal
import java.math.BigInteger
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class ResourceCacheDeliveryTest {

    @Mock
    lateinit var mockInternalLogger: InternalLogger

    @Test
    fun `M return cache delivery W fromAttributes() { valid attributes }`(
        @LongForgery(min = 0, max = 1_000_000_000_000L) fakeTransferSize: Long,
        forge: Forge
    ) {
        // Given
        val fakeDeliveryType = forge.aValueFrom(ResourceEvent.DeliveryType::class.java)
        val fakeTransferSizeValue: Number = forge.anElementFrom(
            fakeTransferSize,
            AtomicLong(fakeTransferSize),
            AtomicInteger((fakeTransferSize % Int.MAX_VALUE).toInt()),
            fakeTransferSize.toDouble(),
            (fakeTransferSize % MAX_EXACT_FLOAT_INT).toFloat(),
            (fakeTransferSize % Byte.MAX_VALUE).toInt(),
            (fakeTransferSize % Byte.MAX_VALUE).toInt().toShort(),
            (fakeTransferSize % Byte.MAX_VALUE).toInt().toByte()
        )
        val fakeAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to fakeDeliveryType.toJson().asString,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to fakeTransferSizeValue
        )

        // When
        val result = ResourceCacheDelivery.fromAttributes(fakeAttributes, mockInternalLogger)

        // Then
        checkNotNull(result) { "Expected a cache delivery" }
        assertThat(result.deliveryType).isEqualTo(fakeDeliveryType)
        assertThat(result.transferSize).isEqualTo(fakeTransferSizeValue.toLong())
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M return null W fromAttributes() { no cache delivery attributes }`(
        @StringForgery fakeKey: String,
        @StringForgery fakeValue: String,
        forge: Forge
    ) {
        // Given
        val fakeAttributes = forge.anElementFrom(
            mapOf(fakeKey to fakeValue),
            mapOf(
                RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to null,
                RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to null
            )
        )

        // When
        val result = ResourceCacheDelivery.fromAttributes(fakeAttributes, mockInternalLogger)

        // Then
        assertThat(result).isNull()
        verifyNoInteractions(mockInternalLogger)
    }

    @Test
    fun `M ignore delivery type W fromAttributes() { invalid delivery type }`(
        @StringForgery(regex = "invalid_[a-z]+") fakeDeliveryType: String,
        @LongForgery(min = 0) fakeTransferSize: Long
    ) {
        // Given
        val fakeAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to fakeDeliveryType,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to fakeTransferSize
        )

        // When
        val result = ResourceCacheDelivery.fromAttributes(fakeAttributes, mockInternalLogger)

        // Then
        checkNotNull(result) { "Expected a cache delivery" }
        assertThat(result.deliveryType).isNull()
        assertThat(result.transferSize).isEqualTo(fakeTransferSize)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            ResourceCacheDelivery.INVALID_DELIVERY_TYPE_MESSAGE,
            throwableClass = NoSuchElementException::class.java,
            onlyOnce = true
        )
    }

    @Test
    fun `M ignore delivery type W fromAttributes() { non-string delivery type }`(
        @LongForgery(min = 0) fakeTransferSize: Long
    ) {
        // Given
        val stubDeliveryType = object {
            override fun toString(): String = error("toString() must not be called")
        }
        val fakeAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to stubDeliveryType,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to fakeTransferSize
        )

        // When
        val result = ResourceCacheDelivery.fromAttributes(fakeAttributes, mockInternalLogger)

        // Then
        checkNotNull(result) { "Expected a cache delivery" }
        assertThat(result.deliveryType).isNull()
        assertThat(result.transferSize).isEqualTo(fakeTransferSize)
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            ResourceCacheDelivery.INVALID_DELIVERY_TYPE_MESSAGE,
            onlyOnce = true
        )
    }

    @Test
    fun `M ignore transfer size W fromAttributes() { invalid transfer size }`(forge: Forge) {
        // Given
        val fakeDeliveryType = forge.aValueFrom(ResourceEvent.DeliveryType::class.java)
        val fakeTransferSize: Any = forge.anElementFrom(
            forge.aLong(max = 0),
            -0.5,
            forge.aLong(min = 0, max = 1_000_000).toDouble() + 0.5,
            Double.NaN,
            Double.POSITIVE_INFINITY,
            Long.MAX_VALUE.toDouble(),
            Float.NaN,
            Float.POSITIVE_INFINITY,
            forge.anInt(min = 0, max = 1_000).toFloat() + 0.5f,
            BigDecimal("-0.5"),
            BigDecimal(forge.aLong(min = 0, max = 1_000_000)),
            BigInteger.ONE.shiftLeft(Long.SIZE_BITS),
            BigInteger.valueOf(forge.aLong(min = 0, max = 1_000_000)),
            forge.anAlphabeticalString()
        )
        val fakeAttributes = mapOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE to fakeDeliveryType.toJson().asString,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE to fakeTransferSize
        )

        // When
        val result = ResourceCacheDelivery.fromAttributes(fakeAttributes, mockInternalLogger)

        // Then
        checkNotNull(result) { "Expected a cache delivery" }
        assertThat(result.deliveryType).isEqualTo(fakeDeliveryType)
        assertThat(result.transferSize).isNull()
        mockInternalLogger.verifyLog(
            InternalLogger.Level.WARN,
            InternalLogger.Target.TELEMETRY,
            ResourceCacheDelivery.INVALID_TRANSFER_SIZE_MESSAGE,
            onlyOnce = true
        )
    }

    companion object {
        // every integer up to 2^24 is exactly representable as a Float
        private const val MAX_EXACT_FLOAT_INT = 1L shl 24
    }
}
