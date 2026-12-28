/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.ndk.internal

import android.content.Context
import com.datadog.android.api.InternalLogger
import com.datadog.android.api.feature.Feature
import com.datadog.android.api.feature.FeatureSdkCore
import com.datadog.android.core.InternalSdkCore
import com.datadog.android.internal.utils.allowThreadDiskReads
import com.datadog.android.internal.utils.allowThreadDiskWrites
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.privacy.TrackingConsentProviderCallback
import java.io.File
import java.lang.NullPointerException
import java.util.concurrent.TimeUnit

/**
 * An implementation of the [Feature] which will allow to intercept and report the
 * NDK crashes to our logs dashboard.
 */
internal class NdkCrashReportsFeature(
    private val sdkCore: FeatureSdkCore
) : Feature, TrackingConsentProviderCallback {
    @Volatile
    internal var nativeLibraryLoaded = false

    @Volatile
    internal var signalHandlerRegistered = false

    override val name: String = Feature.NDK_CRASH_REPORTS_FEATURE_NAME

    // region Feature
    @Suppress("ReturnCount")
    override fun onInitialize(appContext: Context) {
        if (!nativeLibraryLoaded) {
            loadNativeLibrary(sdkCore.internalLogger)
        }
        if (!nativeLibraryLoaded) {
            return
        }
        val internalSdkCore = sdkCore as InternalSdkCore
        val rootStorageDir = internalSdkCore.rootStorageDir
        if (rootStorageDir == null) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.WARN,
                InternalLogger.Target.USER,
                { NO_SDK_ROOT_DIR_MESSAGE }
            )
            return
        }
        val ndkCrashesDirs = File(
            rootStorageDir,
            NDK_CRASH_REPORTS_FOLDER
        )
        try {
            allowThreadDiskWrites {
                ndkCrashesDirs.mkdirs()
            }
        } catch (e: SecurityException) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { "Unable to create NDK Crash Report folder $ndkCrashesDirs" },
                e
            )
            return
        }
        val nowMs = sdkCore.timeProvider.getDeviceTimestampMillis()
        val nowElapsedNs = sdkCore.timeProvider.getDeviceElapsedTimeNanos()
        val appStartTimestamp =
            TimeUnit.MILLISECONDS.toNanos(nowMs) - nowElapsedNs + sdkCore.appStartTimeNs
        try {
            registerSignalHandler(
                ndkCrashesDirs.absolutePath,
                consentToInt(internalSdkCore.trackingConsent),
                TimeUnit.NANOSECONDS.toMillis(appStartTimestamp)
            )
            signalHandlerRegistered = true
        } catch (e: UnsatisfiedLinkError) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { ERROR_REGISTERING_SIGNAL_HANDLER_MESSAGE },
                e
            )
        }
    }

    override fun onStop() {
        if (!nativeLibraryLoaded || !signalHandlerRegistered) {
            return
        }
        try {
            unregisterSignalHandler()
        } catch (e: UnsatisfiedLinkError) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { ERROR_UNREGISTERING_SIGNAL_HANDLER_MESSAGE },
                e
            )
        } finally {
            signalHandlerRegistered = false
        }
    }

    // endregion

    // region TrackingConsentProviderCallback

    override fun onConsentUpdated(previousConsent: TrackingConsent, newConsent: TrackingConsent) {
        if (!nativeLibraryLoaded || !signalHandlerRegistered) {
            return
        }
        try {
            updateTrackingConsent(consentToInt(newConsent))
        } catch (e: UnsatisfiedLinkError) {
            sdkCore.internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { ERROR_UPDATING_TRACKING_CONSENT_MESSAGE },
                e,
                onlyOnce = true
            )
        }
    }

    internal fun consentToInt(newConsent: TrackingConsent): Int {
        return when (newConsent) {
            TrackingConsent.PENDING -> TRACKING_CONSENT_PENDING
            TrackingConsent.GRANTED -> TRACKING_CONSENT_GRANTED
            TrackingConsent.NOT_GRANTED -> TRACKING_CONSENT_NOT_GRANTED
        }
    }

    // endregion

    // region NDK

    private fun loadNativeLibrary(internalLogger: InternalLogger) {
        var exception: Throwable? = null
        try {
            allowThreadDiskReads {
                System.loadLibrary("datadog-ndk")
            }
            nativeLibraryLoaded = true
        } catch (e: SecurityException) {
            exception = e
        } catch (@Suppress("TooGenericExceptionCaught") e: NullPointerException) {
            exception = e
        } catch (e: UnsatisfiedLinkError) {
            exception = e
        }
        exception?.let {
            internalLogger.log(
                InternalLogger.Level.ERROR,
                InternalLogger.Target.USER,
                { ERROR_LOADING_NATIVE_MESSAGE },
                exception
            )
        }
    }

    private external fun registerSignalHandler(
        storagePath: String,
        consent: Int,
        appStartTimeMs: Long
    )

    private external fun unregisterSignalHandler()

    private external fun updateTrackingConsent(consent: Int)

    // endregion

    internal companion object {
        internal const val NDK_CRASH_REPORTS_FOLDER = "ndk_crash_reports_v2"
        internal const val ERROR_LOADING_NATIVE_MESSAGE =
            "We could not load the native library for NDK crash reporting."
        internal const val ERROR_REGISTERING_SIGNAL_HANDLER_MESSAGE =
            "We could not register the NDK crash signal handler."
        internal const val ERROR_UNREGISTERING_SIGNAL_HANDLER_MESSAGE =
            "We could not unregister the NDK crash signal handler."
        internal const val ERROR_UPDATING_TRACKING_CONSENT_MESSAGE =
            "We could not update the tracking consent for NDK crash reporting."
        internal const val NO_SDK_ROOT_DIR_MESSAGE =
            "Cannot get a directory for SDK data storage. Please make sure that SDK is initialized."
        internal const val TRACKING_CONSENT_PENDING = 0
        internal const val TRACKING_CONSENT_GRANTED = 1
        internal const val TRACKING_CONSENT_NOT_GRANTED = 2
    }
}
