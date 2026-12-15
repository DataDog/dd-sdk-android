/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.integration

import android.app.ActivityManager
import com.datadog.android.api.feature.Feature
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.rum.DdRumContentProvider
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum._RumInternalProxy
import com.datadog.android.rum.integration.tests.elmyr.RumIntegrationForgeConfigurator
import com.datadog.android.rum.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(RumIntegrationForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ManualAppDisplayInitializedTest {

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore

    @StringForgery
    private lateinit var fakeApplicationId: String

    @BeforeEach
    fun `set up`(forge: Forge) {
        DdRumContentProvider.processImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        // The stub clock and the process start time (appStartTimeNs) both start at 0
        stubSdkCore = StubSDKCore(forge)
    }

    @AfterEach
    fun `tear down`() {
        DdRumContentProvider.processImportance = 0
    }

    @RepeatedTest(4)
    fun `M start ApplicationLaunch view at process start W Rum#enable() + reportAppDisplayInitialized()`(
        @LongForgery(min = 1L, max = 5000L) fakeInitDelayMs: Long,
        @LongForgery(min = 1L, max = 5000L) fakeFirstFrameDelayMs: Long
    ) {
        // Given
        stubSdkCore.advanceTimeBy(fakeInitDelayMs)
        enableRumWithManualAppDisplayInitialized()
        stubSdkCore.advanceTimeBy(fakeFirstFrameDelayMs)

        // When
        GlobalRumMonitor.get(stubSdkCore)._getInternal()
            ?.reportAppDisplayInitialized(elapsedNs(fakeInitDelayMs + fakeFirstFrameDelayMs))
        GlobalRumMonitor.get(stubSdkCore).startView(key = "next", name = "next")

        // Then
        val appLaunchView = writtenEvents().last {
            it.getString("type") == "view" && it.getString("view.name") == "ApplicationLaunch"
        }
        assertThat(appLaunchView.get("date").asLong).isEqualTo(0L)
        assertThat(appLaunchView.getAsJsonObject("view").get("time_spent").asLong)
            .isEqualTo(elapsedNs(fakeInitDelayMs + fakeFirstFrameDelayMs))
    }

    @OptIn(ExperimentalRumApi::class)
    @RepeatedTest(4)
    fun `M send TTFD at full display W reportAppFullyDisplayed() + reportAppDisplayInitialized() {late TTID}`(
        @LongForgery(min = 1L, max = 5000L) fakeFirstFrameMs: Long,
        @LongForgery(min = 1L, max = 5000L) fakeFullDisplayDelayMs: Long,
        @LongForgery(min = 1L, max = 5000L) fakeTTIDDeliveryDelayMs: Long
    ) {
        // Given
        enableRumWithManualAppDisplayInitialized()
        stubSdkCore.advanceTimeBy(fakeFirstFrameMs + fakeFullDisplayDelayMs)
        GlobalRumMonitor.get(stubSdkCore).reportAppFullyDisplayed()
        stubSdkCore.advanceTimeBy(fakeTTIDDeliveryDelayMs)

        // When
        GlobalRumMonitor.get(stubSdkCore)._getInternal()
            ?.reportAppDisplayInitialized(elapsedNs(fakeFirstFrameMs))

        // Then
        val vitals = writtenEvents().filter { it.getString("type") == "vital" }
        assertThat(vitals.single { it.getString("vital.app_launch_metric") == "ttid" }.vitalDuration())
            .isEqualTo(elapsedNs(fakeFirstFrameMs))
        assertThat(vitals.single { it.getString("vital.app_launch_metric") == "ttfd" }.vitalDuration())
            .isEqualTo(elapsedNs(fakeFirstFrameMs + fakeFullDisplayDelayMs))
    }

    private fun enableRumWithManualAppDisplayInitialized() {
        val builder = RumConfiguration.Builder(fakeApplicationId).trackNonFatalAnrs(false)
        val rumConfiguration = _RumInternalProxy.setReportsAppDisplayInitializedManually(builder, true).build()
        Rum.enable(rumConfiguration, stubSdkCore)
    }

    private fun elapsedNs(elapsedMs: Long): Long = TimeUnit.MILLISECONDS.toNanos(elapsedMs)

    private fun writtenEvents(): List<JsonObject> {
        return stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
            .map { JsonParser.parseString(it.eventData).asJsonObject }
    }

    private fun JsonObject.getString(path: String): String? {
        val segments = path.split(".")
        val parent = segments.dropLast(1).fold(this as JsonObject?) { obj, key -> obj?.getAsJsonObject(key) }
        return parent?.get(segments.last())?.takeIf { it.isJsonPrimitive }?.asString
    }

    private fun JsonObject.vitalDuration(): Long = getAsJsonObject("vital").get("duration").asLong

    companion object {
        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(mainLooper)
        }
    }
}
