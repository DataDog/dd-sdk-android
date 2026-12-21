/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.rum.integration

import com.datadog.android.api.feature.Feature
import com.datadog.android.core.stub.StubSDKCore
import com.datadog.android.rum.ExperimentalRumApi
import com.datadog.android.rum.GlobalRumMonitor
import com.datadog.android.rum.Rum
import com.datadog.android.rum.RumActionType
import com.datadog.android.rum.RumConfiguration
import com.datadog.android.rum.RumErrorSource
import com.datadog.android.rum.RumResourceKind
import com.datadog.android.rum.RumResourceMethod
import com.datadog.android.rum.configuration.ViewEventWriteConfig
import com.datadog.android.rum.integration.tests.assertj.RumEventAssert
import com.datadog.android.rum.integration.tests.assertj.hasRumEvent
import com.datadog.android.rum.integration.tests.assertj.hasRumViewUpdateEvent
import com.datadog.android.rum.integration.tests.elmyr.RumIntegrationForgeConfigurator
import com.datadog.android.rum.integration.tests.utils.MainLooperTestConfiguration
import com.datadog.android.rum.internal.monitor.AdvancedNetworkRumMonitor
import com.datadog.android.rum.model.ViewUpdateEvent
import com.datadog.android.rum.resource.ResourceId
import com.datadog.android.tests.assertj.StubEventsAssert.Companion.assertThat
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import com.google.gson.JsonNull
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.FloatForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.LongForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.data.Offset
import org.json.JSONObject
import org.junit.jupiter.api.AutoClose
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.quality.Strictness
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@ForgeConfiguration(RumIntegrationForgeConfigurator::class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ManualTrackingRumTest {

    @AutoClose
    private lateinit var stubSdkCore: StubSDKCore

    @StringForgery
    private lateinit var fakeApplicationId: String

    @OptIn(ExperimentalRumApi::class)
    @BeforeEach
    fun `set up`(forge: Forge) {
        stubSdkCore = StubSDKCore(forge)

        val fakeRumConfiguration = RumConfiguration.Builder(fakeApplicationId)
            .trackNonFatalAnrs(false)
            .setViewEventWriteConfig(ViewEventWriteConfig.FullViewOnlyAtStart)
            .build()
        Rum.enable(fakeRumConfiguration, stubSdkCore)
    }

    // region Feature Init

    @RepeatedTest(16)
    fun `M create a GlobalRumMonitor W Rum#enable()`() {
        // Given

        // When
        val result = GlobalRumMonitor.get(stubSdkCore)

        // Then
        // We use reflection because that class is marked internal
        val classDatadogRum = Class.forName("com.datadog.android.rum.internal.monitor.DatadogRumMonitor")
        assertThat(result).isInstanceOf(classDatadogRum)
    }

    // endregion

    // region Basic Scenarios

    @RepeatedTest(16)
    fun `M send view event W startView()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // When
        GlobalRumMonitor.get(stubSdkCore).startView(viewKey, viewName)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(1)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasDocumentVersion(2)
            }
    }

    @RepeatedTest(16)
    fun `M send view event W startView() + stopView()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView(viewKey, viewName)
        rumMonitor.stopView(viewKey)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(3)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasViewIsActive(true)
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 1) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(viewKey)
                    hasIsActive(false)
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 2) {
                // Full view checkpoint (closing)
                hasType("view")
                hasViewUrl(viewKey)
                hasViewIsActive(false)
            }
    }

    @RepeatedTest(16)
    fun `M send view event with feature flag W startView() + addFeatureFlagEvaluation()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @StringForgery ffKey: String,
        @StringForgery ffValue: String
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView(viewKey, viewName)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.addFeatureFlagEvaluation(ffKey, ffValue)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(2)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                doesNotHaveField("feature_flag")
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 1) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                featureFlags {
                    containsProperty(ffKey, JsonPrimitive(ffValue))
                }
                hasNoContainer()
                hasNoPrivacy()
                hasNoDisplay()
                hasNoUsr()
                hasNoAccount()
                hasNoConnectivity()
                hasNoSynthetics()
                hasNoCiTest()
                hasNoOs()
                hasNoDevice()
                hasNoContext()
            }
    }

    @RepeatedTest(16)
    fun `M send view event with action W startView() + addAction()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @StringForgery actionName: String
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView(viewKey, viewName)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.addAction(RumActionType.CUSTOM, actionName)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopView(viewKey)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(5)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasActionCount(0)
                hasDocumentVersion(2)
            }
            .hasRumEvent(index = 1) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("action")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasActionName(actionName)
            }
            .hasRumViewUpdateEvent(index = 2) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    action { hasCount(1) }
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumViewUpdateEvent(index = 3) {
                // View updated on stopView
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(4) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(200))
                    hasIsActive(false)
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 4) {
                // Full view checkpoint (closing)
                hasType("view")
                hasViewUrl(viewKey)
                hasViewIsActive(false)
            }
    }

    @Test
    fun `M send view events with actions W startView() + multiple addAction()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @StringForgery actionName1: String,
        @StringForgery actionName2: String
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView(viewKey, viewName)
        // Each CUSTOM action must be written immediately. In particular the last action
        // must not be lost just because no further event triggers an inactivity timeout.
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.addAction(RumActionType.CUSTOM, actionName1)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.addAction(RumActionType.CUSTOM, actionName2)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(5)
            .hasRumEvent(index = 0) {
                // Initial view
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasActionCount(0)
                hasDocumentVersion(2)
            }
            .hasRumEvent(index = 1) {
                // First custom action
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("action")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasActionName(actionName1)
            }
            .hasRumViewUpdateEvent(index = 2) {
                // View updated with first action
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    action { hasCount(1) }
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 3) {
                // Second custom action
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("action")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasActionName(actionName2)
            }
            .hasRumViewUpdateEvent(index = 4) {
                // View updated with second action
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(4) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(200))
                    action { hasCount(2) }
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
    }

    // Keep in sync with RumViewEventWriterImpl.FULL_VIEW_EVERY_N_UPDATES.
    @Test
    fun `M send full view checkpoint every 10 document versions W startView() + addAction() {9 actions}`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        forge: Forge
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        val actionNames = List(9) { forge.anAlphabeticalString() }

        // When
        rumMonitor.startView(viewKey, viewName)
        actionNames.forEach {
            stubSdkCore.advanceTimeBy(100)
            rumMonitor.addAction(RumActionType.CUSTOM, it)
        }

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(20)
            .hasRumEvent(index = 0) {
                // Initial view
                hasType("view")
                hasViewUrl(viewKey)
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 14) {
                dd { hasDocumentVersion(9) }
                view { action { hasCount(7) } }
            }
            .hasRumEvent(index = 15) {
                hasType("action")
                hasActionName(actionNames[7])
            }
            .hasRumViewUpdateEvent(index = 16) {
                // diff part of DiffThenFullView at docVersion=10
                dd { hasDocumentVersion(10) }
                view { action { hasCount(8) } }
            }
            .hasRumEvent(index = 17) {
                // Full view checkpoint at docVersion=10
                hasType("view")
                hasViewUrl(viewKey)
                hasViewIsActive(true)
                hasDocumentVersion(10)
                hasActionCount(8)
            }
            .hasRumEvent(index = 18) {
                hasType("action")
                hasActionName(actionNames[8])
            }
            .hasRumViewUpdateEvent(index = 19) {
                // Diffs resume after the checkpoint
                dd { hasDocumentVersion(11) }
                view {
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(900))
                    action { hasCount(9) }
                }
            }
    }

    @RepeatedTest(16)
    fun `M send view event with error W startView() + addError()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @StringForgery errorMessage: String,
        @Forgery errorSource: RumErrorSource,
        @Forgery exception: Exception
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView(viewKey, viewName)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.addError(errorMessage, errorSource, exception)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopView(viewKey)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(5)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(viewKey)
                hasViewName(viewName)
                hasActionCount(0)
                doesNotHaveField("feature_flag")
                hasDocumentVersion(2)
            }
            .hasRumEvent(index = 1) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("error")
                hasViewUrl(viewKey)
                hasViewName(viewName)
            }
            .hasRumViewUpdateEvent(index = 2) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    error { hasCount(1) }
                    hasNoAction()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumViewUpdateEvent(index = 3) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(4) }
                view {
                    hasUrl(viewKey)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(200))
                    hasIsActive(false)
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 4) {
                // Full view checkpoint (closing)
                hasType("view")
                hasViewUrl(viewKey)
                hasViewIsActive(false)
            }
    }

    @RepeatedTest(16)
    fun `M send view event with resource W startView() + startResource() + stopResource()`(
        @StringForgery key: String,
        @StringForgery name: String,
        @StringForgery resourceKey: String,
        @Forgery resourceUrl: URL,
        @IntForgery(200, 599) resourceStatus: Int,
        @LongForgery(0) resourceSize: Long
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        rumMonitor.startView(key, name)
        rumMonitor.startResource(resourceKey, RumResourceMethod.GET, resourceUrl.toString())
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopResource(resourceKey, resourceStatus, resourceSize, RumResourceKind.NATIVE)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopView(key)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(5)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasActionCount(0)
                doesNotHaveField("feature_flag")
                hasDocumentVersion(2)
            }
            .hasRumEvent(index = 1) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("resource")
                hasViewUrl(key)
                hasViewName(name)
                hasResourceUrl(resourceUrl.toString())
            }
            .hasRumViewUpdateEvent(index = 2) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    hasNetworkSettledTimeNotNull()
                    resource { hasCount(1) }
                    hasNoAction()
                    hasNoError()
                    hasLoadingTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumViewUpdateEvent(index = 3) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(4) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(200))
                    hasIsActive(false)
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 4) {
                // Full view checkpoint (closing)
                hasType("view")
                hasViewUrl(key)
                hasViewIsActive(false)
            }
    }

    @RepeatedTest(16)
    fun `M send view event with resource W startView() + startResource() + stopResource() {using ResourceId}`(
        @StringForgery key: String,
        @StringForgery name: String,
        @StringForgery resourceKey: String,
        @Forgery resourceUuid: UUID,
        @Forgery resourceUrl: URL,
        @IntForgery(200, 599) resourceStatus: Int,
        @LongForgery(0) resourceSize: Long
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore) as AdvancedNetworkRumMonitor
        val resourceId = ResourceId(resourceKey, resourceUuid.toString())

        // When
        rumMonitor.startView(key, name)
        rumMonitor.startResource(resourceId, RumResourceMethod.GET, resourceUrl.toString())
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopResource(resourceId, resourceStatus, resourceSize, RumResourceKind.NATIVE)
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopView(key)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(5)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasActionCount(0)
                doesNotHaveField("feature_flag")
                hasDocumentVersion(2)
            }
            .hasRumEvent(index = 1) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("resource")
                hasViewUrl(key)
                hasViewName(name)
                hasResourceUrl(resourceUrl.toString())
            }
            .hasRumViewUpdateEvent(index = 2) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    hasNetworkSettledTimeNotNull()
                    resource { hasCount(1) }
                    hasNoAction()
                    hasNoError()
                    hasLoadingTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumViewUpdateEvent(index = 3) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(4) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(200))
                    hasIsActive(false)
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasLoadingTime(null)
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 4) {
                // Full view checkpoint (closing)
                hasType("view")
                hasViewUrl(key)
                hasViewIsActive(false)
            }
    }

    // endregion

    // region AddViewLoading time

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M attach view loading time W addViewLoadingTime { active view available }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @BoolForgery overwrite: Boolean
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(key, name)

        // When
        stubSdkCore.advanceTimeBy(100)
        val expectedViewLoadingTime = TimeUnit.MILLISECONDS.toNanos(100)
        rumMonitor.addViewLoadingTime(overwrite)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(2)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasActionCount(0)
                doesNotHaveViewLoadingTime()
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 1) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    hasLoadingTimeCloseTo(expectedViewLoadingTime, Offset.offset(TimeUnit.MILLISECONDS.toNanos(5)))
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M not attach view loading time W addViewLoadingTime { view was stopped }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @BoolForgery overwrite: Boolean
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(key, name)
        rumMonitor.stopView(key)

        // When
        rumMonitor.addViewLoadingTime(overwrite)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(3)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasActionCount(0)
                doesNotHaveViewLoadingTime()
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 1) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(key)
                    hasIsActive(false)
                    hasLoadingTime(null)
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumEvent(index = 2) {
                // Full view checkpoint (closing)
                hasType("view")
                hasViewUrl(key)
                hasViewIsActive(false)
            }
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M renew view loading time W addViewLoadingTime { loading time was already added, overwrite is true }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @BoolForgery overwrite: Boolean
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(key, name)
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.addViewLoadingTime(overwrite)

        // When
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.addViewLoadingTime(true)

        // Then
        val expectedFirstViewLoadingTime = TimeUnit.MILLISECONDS.toNanos(50)
        val expectedSecondViewLoadingTime = TimeUnit.MILLISECONDS.toNanos(100)
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(3)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasActionCount(0)
                doesNotHaveViewLoadingTime()
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 1) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(50))
                    hasLoadingTimeCloseTo(expectedFirstViewLoadingTime, Offset.offset(TimeUnit.MILLISECONDS.toNanos(5)))
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
            .hasRumViewUpdateEvent(index = 2) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(4) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(100))
                    hasLoadingTimeCloseTo(
                        expectedSecondViewLoadingTime,
                        Offset.offset(TimeUnit.MILLISECONDS.toNanos(5))
                    )
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
    }

    @OptIn(ExperimentalRumApi::class)
    @Test
    fun `M not renew view loading time W addViewLoadingTime { loading time was already added, overwrite is false }`(
        @StringForgery key: String,
        @StringForgery name: String,
        @BoolForgery overwrite: Boolean
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(key, name)
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.addViewLoadingTime(overwrite)

        // When
        stubSdkCore.advanceTimeBy(50)
        rumMonitor.addViewLoadingTime(false)

        // Then
        val expectedViewLoadingTime = TimeUnit.MILLISECONDS.toNanos(50)
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(2)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasActionCount(0)
                doesNotHaveViewLoadingTime()
                hasDocumentVersion(2)
            }
            .hasRumViewUpdateEvent(index = 1) {
                application { hasId(fakeApplicationId) }
                session {
                    hasType(ViewUpdateEvent.ViewUpdateEventSessionType.USER)
                    hasIsActive(null)
                }
                dd { hasDocumentVersion(3) }
                view {
                    hasUrl(key)
                    hasTimeSpent(TimeUnit.MILLISECONDS.toNanos(50))
                    hasLoadingTimeCloseTo(expectedViewLoadingTime, Offset.offset(TimeUnit.MILLISECONDS.toNanos(5)))
                    hasNoAction()
                    hasNoError()
                    hasNoResource()
                    hasNetworkSettledTime(null)
                    hasNoCrash()
                    hasNoLongTask()
                    hasNoFrozenFrame()
                    hasNoFrustration()
                    hasNoCustomTimings()
                    hasNoOptionalViewFields()
                }
                hasNoOptionalFields()
            }
    }

    @Test
    fun `M send view event with user Info W set user Info`(
        forge: Forge,
        @StringForgery key: String,
        @StringForgery name: String,
        @StringForgery fakeUserId: String,
        @StringForgery fakeUserName: String,
        @StringForgery fakeUserEmail: String
    ) {
        // Given
        val userAdditionalAttributes = forge.aMap {
            Pair("custom_${this.anAlphabeticalString()}", this.anAlphabeticalString())
        }
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore) as AdvancedNetworkRumMonitor
        stubSdkCore.setUserInfo(
            fakeUserId,
            fakeUserName,
            fakeUserEmail,
            userAdditionalAttributes
        )

        // When
        rumMonitor.startView(key, name)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(1)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasUsrId(fakeUserId)
                hasUsrName(fakeUserName)
                hasUsrEmail(fakeUserEmail)
                userAdditionalAttributes.forEach { (attributeKey, value) ->
                    hasUsrAdditionalAttributes(attributeKey, value)
                }
                hasActionCount(0)
                doesNotHaveField("feature_flag")
                hasDocumentVersion(2)
            }
    }

    @Test
    fun `M send view event with account Info W set account Info`(
        forge: Forge,
        @StringForgery key: String,
        @StringForgery name: String,
        @StringForgery fakeAccountId: String,
        @StringForgery fakeAccountName: String
    ) {
        // Given
        val accountExtraInfo = forge.aMap {
            Pair("custom_${this.anAlphabeticalString()}", this.anAlphabeticalString())
        }
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore) as AdvancedNetworkRumMonitor
        stubSdkCore.setAccountInfo(fakeAccountId, fakeAccountName, accountExtraInfo)

        // When
        rumMonitor.startView(key, name)

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(1)
            .hasRumEvent(index = 0) {
                hasService(stubSdkCore.getDatadogContext().service)
                hasApplicationId(fakeApplicationId)
                hasSessionType("user")
                hasSource("android")
                hasType("view")
                hasViewUrl(key)
                hasViewName(name)
                hasAccountId(fakeAccountId)
                hasAccountName(fakeAccountName)
                accountExtraInfo.forEach { (attributeKey, value) ->
                    hasAccountExtraInfo(attributeKey, value)
                }
                hasActionCount(0)
                doesNotHaveField("feature_flag")
                hasDocumentVersion(2)
            }
    }
    // endregion

    // region Sample Rates

    @RepeatedTest(16)
    fun `M send view event with sessionReplaySampleRate W startView() + stopView() { SR context set }`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @LongForgery(min = 0L, max = 100L) fakeSrSampleRate: Long
    ) {
        // Given
        stubSdkCore.updateFeatureContext(Feature.SESSION_REPLAY_FEATURE_NAME) {
            it["session_replay_sample_rate"] = fakeSrSampleRate
        }

        // When
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(viewKey, viewName)
        rumMonitor.stopView(viewKey)

        // Then — sessionReplaySampleRate is only present on full ViewEvents (index 0)
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasRumEvent(index = 0) {
                hasType("view")
                hasSessionReplaySampleRate(fakeSrSampleRate)
            }
    }

    @RepeatedTest(16)
    fun `M send view event with traceSampleRate W startView() + stopView() { tracing context set }`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @FloatForgery(min = 0f, max = 100f) fakeTraceSampleRate: Float
    ) {
        // Given
        stubSdkCore.updateFeatureContext(Feature.TRACING_FEATURE_NAME) {
            it["okhttp_interceptor_sample_rate"] = fakeTraceSampleRate
        }

        // When
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(viewKey, viewName)
        rumMonitor.stopView(viewKey)

        // Then — traceSampleRate is only present on full ViewEvents (index 0)
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasRumEvent(index = 0) {
                hasType("view")
                hasTraceSampleRate(fakeTraceSampleRate)
            }
    }

    @RepeatedTest(16)
    fun `M send view event with no sample rates W startView() + stopView() { no SR or tracing context }`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String
    ) {
        // When
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.startView(viewKey, viewName)
        rumMonitor.stopView(viewKey)

        // Then — sample rates only present on full ViewEvents (index 0)
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasRumEvent(index = 0) {
                hasType("view")
                doesNotHaveSessionReplaySampleRate()
                doesNotHaveTraceSampleRate()
            }
    }

    // endregion

    // region Global Attributes

    @RepeatedTest(16)
    fun `M send global and view attributes W addAttribute() + startView() + stopSession()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @StringForgery(StringForgeryType.ALPHABETICAL) attributeKey: String,
        @StringForgery attributeValue: String
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        val nullAttributeKey = "nullable_$attributeKey"
        rumMonitor.addAttribute(attributeKey, attributeValue)

        // When
        rumMonitor.startView(viewKey, viewName, mapOf(nullAttributeKey to JSONObject.NULL))
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopSession()

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(3)
            .hasRumEvent(index = 2) {
                hasType("view")
                hasViewIsActive(false)
                hasContextAttribute(attributeKey, attributeValue)
            }
        val context = JsonParser.parseString(eventsWritten[2].eventData).asJsonObject.getAsJsonObject("context")
        assertThat(context.get(nullAttributeKey)).isEqualTo(JsonNull.INSTANCE)
    }

    @RepeatedTest(16)
    fun `M send pending action with global attribute W addAttribute() + startAction() + stopSession()`(
        @StringForgery viewKey: String,
        @StringForgery viewName: String,
        @StringForgery actionName: String,
        @StringForgery(StringForgeryType.ALPHABETICAL) attributeKey: String,
        @StringForgery attributeValue: String
    ) {
        // Given
        val rumMonitor = GlobalRumMonitor.get(stubSdkCore)
        rumMonitor.addAttribute(attributeKey, attributeValue)
        rumMonitor.startView(viewKey, viewName)

        // When
        rumMonitor.startAction(RumActionType.TAP, actionName, emptyMap())
        stubSdkCore.advanceTimeBy(100)
        rumMonitor.stopSession()

        // Then
        val eventsWritten = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
        assertThat(eventsWritten)
            .hasSize(5)
            .hasRumEvent(index = 2) {
                hasType("action")
                hasActionName(actionName)
                hasContextAttribute(attributeKey, attributeValue)
            }
    }

    // endregion

    // region View attributes after view switch

    @RepeatedTest(16)
    fun `M not leak view attribute into view A W startView(A) + startResource() + startView(B) + addViewAttributes()`(
        @StringForgery fakeViewKeyA: String,
        @StringForgery fakeViewKeyB: String,
        @StringForgery fakeResourceKey: String,
        @StringForgery(regex = "http(s?)://[a-z]+\\.com/[a-z]+") fakeResourceUrl: String,
        @StringForgery fakeAttributeKey: String,
        @StringForgery fakeAttributeValue: String
    ) {
        // Given
        val testedMonitor = GlobalRumMonitor.get(stubSdkCore)

        // When
        testedMonitor.startView(fakeViewKeyA, fakeViewKeyA)
        testedMonitor.startResource(fakeResourceKey, RumResourceMethod.GET, fakeResourceUrl)
        stubSdkCore.advanceTimeBy(50)
        testedMonitor.startView(fakeViewKeyB, fakeViewKeyB)
        stubSdkCore.advanceTimeBy(50)
        testedMonitor.addViewAttributes(mapOf(fakeAttributeKey to fakeAttributeValue))
        stubSdkCore.advanceTimeBy(50)
        testedMonitor.stopResource(fakeResourceKey, 200, 10L, RumResourceKind.NATIVE)
        stubSdkCore.advanceTimeBy(50)

        // Then
        val events = stubSdkCore.eventsWritten(Feature.RUM_FEATURE_NAME)
            .map { JsonParser.parseString(it.eventData).asJsonObject }
        // view updates are diffs without view.name, so filter by view.id
        val viewAId = events
            .first {
                it.get("type")?.asString == "view" && it.getAsJsonObject("view")?.get("name")?.asString == fakeViewKeyA
            }
            .getAsJsonObject("view").get("id").asString
        val viewAEvents = events.filter { it.getAsJsonObject("view")?.get("id")?.asString == viewAId }
        assertThat(viewAEvents).isNotEmpty
        viewAEvents.forEach {
            RumEventAssert.assertThat(it).doesNotHaveField("context.$fakeAttributeKey")
        }
    }

    // endregion

    companion object {
        private val mainLooper = MainLooperTestConfiguration()

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(mainLooper)
        }
    }
}
