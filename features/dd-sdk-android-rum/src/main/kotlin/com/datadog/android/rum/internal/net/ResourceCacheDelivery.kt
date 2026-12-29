/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */
package com.datadog.android.rum.internal.net

import com.datadog.android.api.InternalLogger
import com.datadog.android.rum.RumAttributes
import com.datadog.android.rum.model.ResourceEvent
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * The validated `resource.delivery_type` and `resource.transfer_size` of a stopped resource.
 */
internal class ResourceCacheDelivery(
    val deliveryType: ResourceEvent.DeliveryType?,
    val transferSize: Long?
) {
    internal companion object {

        // fixed messages, so that onlyOnce reports each kind of invalid value once. The rejected
        // value isn't attached: it comes from the attributes map, and telemetry bypasses the event
        // mappers that could redact it
        internal const val INVALID_DELIVERY_TYPE_MESSAGE = "[Cache] Ignoring invalid resource delivery type"
        internal const val INVALID_TRANSFER_SIZE_MESSAGE = "[Cache] Ignoring invalid resource transfer size"

        internal val ATTRIBUTE_KEYS: Set<String> = setOf(
            RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE,
            RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE
        )

        /**
         * Reads the cache delivery from the attributes passed to `stopResource`.
         *
         * @return the validated cache delivery, or null if the attributes carry none.
         */
        internal fun fromAttributes(
            attributes: Map<String, Any?>,
            internalLogger: InternalLogger
        ): ResourceCacheDelivery? {
            val deliveryType = resolveDeliveryType(
                attributes[RumAttributes.INTERNAL_RESOURCE_DELIVERY_TYPE],
                internalLogger
            )
            val transferSize = resolveTransferSize(
                attributes[RumAttributes.INTERNAL_RESOURCE_TRANSFER_SIZE],
                internalLogger
            )
            return if (deliveryType == null && transferSize == null) {
                null
            } else {
                ResourceCacheDelivery(deliveryType = deliveryType, transferSize = transferSize)
            }
        }

        private fun resolveDeliveryType(value: Any?, internalLogger: InternalLogger): ResourceEvent.DeliveryType? {
            if (value == null) return null
            var parsingError: NoSuchElementException? = null
            // only a String is parsed: calling toString() on an arbitrary attribute value runs
            // code that may throw on the thread calling stopResource
            val deliveryType = (value as? String)?.let {
                try {
                    ResourceEvent.DeliveryType.fromJson(it)
                } catch (e: NoSuchElementException) {
                    parsingError = e
                    null
                }
            }
            if (deliveryType == null) {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.TELEMETRY,
                    { INVALID_DELIVERY_TYPE_MESSAGE },
                    parsingError,
                    onlyOnce = true
                )
            }
            return deliveryType
        }

        private fun resolveTransferSize(value: Any?, internalLogger: InternalLogger): Long? {
            if (value == null) return null
            val transferSize = when (value) {
                // attribute values aren't typed, so a whole number may arrive as a floating point
                // value, but a fractional, infinite or NaN value isn't a byte count: toLong() would
                // turn it into a made-up size
                is Double -> value.toWholeLongOrNull()
                is Float -> value.toDouble().toWholeLongOrNull()
                // only integral types convert exactly: toLong() truncates or wraps arbitrary
                // precision numbers (e.g. BigDecimal, BigInteger) into a made-up size
                is Long, is Int, is Short, is Byte, is AtomicLong, is AtomicInteger -> (value as Number).toLong()
                else -> null
            }
            return if (transferSize != null && transferSize >= 0) {
                transferSize
            } else {
                internalLogger.log(
                    InternalLogger.Level.WARN,
                    InternalLogger.Target.TELEMETRY,
                    { INVALID_TRANSFER_SIZE_MESSAGE },
                    onlyOnce = true
                )
                null
            }
        }

        private fun Double.toWholeLongOrNull(): Long? {
            // toLong() drops the fraction, turns NaN into 0 and clamps out of range values to
            // Long.MAX_VALUE / MIN_VALUE: only a value that converts back unchanged is a whole number
            val longValue = toLong()
            return longValue.takeIf { it.toDouble() == this && it != Long.MAX_VALUE }
        }
    }
}
