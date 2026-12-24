/*
 * Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
 * This product includes software developed at Datadog (https://www.datadoghq.com/).
 * Copyright 2016-Present Datadog, Inc.
 */

package com.datadog.android.core

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import com.datadog.android.Datadog
import com.datadog.android.DatadogSite
import com.datadog.android.api.feature.Feature
import com.datadog.android.core.configuration.BatchProcessingLevel
import com.datadog.android.core.configuration.BatchSize
import com.datadog.android.core.configuration.Configuration
import com.datadog.android.core.configuration.UploadFrequency
import com.datadog.android.core.internal.CoreFeature
import com.datadog.android.core.internal.DatadogContextProvider
import com.datadog.android.core.internal.DatadogCore
import com.datadog.android.core.internal.SdkCoreRegistry
import com.datadog.android.core.internal.SdkFeature
import com.datadog.android.core.internal.Sha256HashGenerator
import com.datadog.android.core.internal.remote.NoOpRemoteConfigFetcher
import com.datadog.android.core.internal.remote.RemoteConfigFetcher
import com.datadog.android.core.internal.remote.RemoteConfigLifecycleCallback
import com.datadog.android.core.internal.remote.RemoteConfigService
import com.datadog.android.core.internal.remote.model.RemoteConfiguration
import com.datadog.android.core.thread.FlushableExecutorService
import com.datadog.android.error.internal.CrashReportsFeature
import com.datadog.android.internal.lifecycle.ProcessLifecycleMonitor
import com.datadog.android.internal.telemetry.InternalTelemetryEvent
import com.datadog.android.privacy.TrackingConsent
import com.datadog.android.security.Encryption
import com.datadog.android.utils.config.ApplicationContextTestConfiguration
import com.datadog.android.utils.forge.Configurator
import com.datadog.android.utils.forge.CustomAttributes
import com.datadog.tools.unit.annotations.TestConfigurationsProvider
import com.datadog.tools.unit.extensions.TestConfigurationExtension
import com.datadog.tools.unit.extensions.config.TestConfiguration
import fr.xgouchet.elmyr.Forge
import fr.xgouchet.elmyr.annotation.BoolForgery
import fr.xgouchet.elmyr.annotation.Forgery
import fr.xgouchet.elmyr.annotation.IntForgery
import fr.xgouchet.elmyr.annotation.StringForgery
import fr.xgouchet.elmyr.annotation.StringForgeryType
import fr.xgouchet.elmyr.junit5.ForgeConfiguration
import fr.xgouchet.elmyr.junit5.ForgeExtension
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.RepeatedTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.extension.ExtendWith
import org.junit.jupiter.api.extension.Extensions
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.junit.jupiter.MockitoSettings
import org.mockito.kotlin.any
import org.mockito.kotlin.argumentCaptor
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import org.mockito.quality.Strictness
import java.io.File
import java.net.URL
import java.util.UUID
import java.util.concurrent.ScheduledThreadPoolExecutor

/**
 * This region groups all test about instantiating a DatadogCore instance.
 * Note: eventually most of the work done upon initialization will be moved
 * somewhere else
 */
@Extensions(
    ExtendWith(MockitoExtension::class),
    ExtendWith(ForgeExtension::class),
    ExtendWith(TestConfigurationExtension::class)
)
@MockitoSettings(strictness = Strictness.LENIENT)
@ForgeConfiguration(Configurator::class)
internal class DatadogCoreInitializationTest {

    lateinit var testedCore: DatadogCore

    @Mock
    lateinit var mockPersistenceExecutorService: FlushableExecutorService

    @Mock
    lateinit var mockRemoteConfigService: RemoteConfigService

    @Mock
    lateinit var mockUploadExecutor: ScheduledThreadPoolExecutor

    @Mock
    lateinit var mockProcessLifecycleMonitor: ProcessLifecycleMonitor

    private lateinit var mockExecutorServiceFactory: FlushableExecutorService.Factory
    private lateinit var mockRemoteConfigServiceFactory: RemoteConfigService.Factory

    @StringForgery(type = StringForgeryType.ALPHA_NUMERICAL)
    lateinit var fakeInstanceId: String

    @StringForgery(type = StringForgeryType.ALPHA_NUMERICAL)
    lateinit var fakeInstanceName: String

    // Same shape as Datadog.initialize's SHA-256 instance ID.
    @StringForgery(regex = "[0-9a-f]{64}")
    lateinit var fakeStorageInstanceId: String

    @Forgery
    lateinit var fakeConfiguration: Configuration

    @BeforeEach
    fun `set up`() {
        CoreFeature.disableKronosBackgroundSync = true

        whenever(mockPersistenceExecutorService.execute(any())) doAnswer {
            it.getArgument<Runnable>(0).run()
        }

        mockExecutorServiceFactory = FlushableExecutorService.Factory { _, _, _, _ -> mockPersistenceExecutorService }
        mockRemoteConfigServiceFactory =
            RemoteConfigService.Factory { _, _, _, _, _, _, _, _ -> mockRemoteConfigService }
    }

    @AfterEach
    fun `tear down`() {
        if (this::testedCore.isInitialized) {
            testedCore.stop()
        }
    }

    @RepeatedTest(4)
    fun `M initialize requested features W initialize()`(
        @BoolForgery crashReportsEnabled: Boolean
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(fakeConfiguration.copy(crashReportsEnabled = crashReportsEnabled))
        }

        // Then
        assertThat(testedCore.coreFeature.initialized.get()).isTrue
        assertThat(testedCore.isActive).isTrue
        assertThat(testedCore.contextProvider).isInstanceOf(DatadogContextProvider::class.java)

        assertThat(testedCore.getFeature(CrashReportsFeature.CRASH_FEATURE_NAME)).let {
            if (crashReportsEnabled) {
                it.isNotNull
            } else {
                it.isNull()
            }
        }
    }

    @Test
    fun `M not initialize crash reports W initialize() { RC disables crash reports }`(
        @StringForgery fakeRemoteConfigurationId: String,
        @StringForgery fakeApplicationId: String
    ) {
        // Given
        whenever(mockRemoteConfigService.getCurrentConfig()) doReturn RemoteConfiguration(
            rum = RemoteConfiguration.Rum(
                applicationId = fakeApplicationId,
                crashReportsEnabled = false
            )
        )

        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    crashReportsEnabled = true,
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // Then
        assertThat(testedCore.getFeature(CrashReportsFeature.CRASH_FEATURE_NAME)).isNull()
    }

    @Test
    fun `M throw an error W initialize() {envName not valid, isDebug=false}`(
        @IntForgery fakeFlags: Int,
        @StringForgery(regex = "[\\$%\\*@][a-zA-Z0-9_:./-]{0,200}") invalidEnvName: String
    ) {
        // Given
        appContext.fakeAppInfo.flags = fakeFlags and ApplicationInfo.FLAG_DEBUGGABLE.inv()

        // When
        val exception = assertThrows<IllegalArgumentException> {
            // When
            testedCore = DatadogCore(
                appContext.mockInstance,
                fakeInstanceId,
                fakeInstanceName,
                processLifecycleMonitorProvider = { mockProcessLifecycleMonitor }
            ).apply {
                initialize(fakeConfiguration.copy(env = invalidEnvName))
            }
        }

        // Then
        assertThat(exception)
            .hasMessage(DatadogCore.MESSAGE_ENV_NAME_NOT_VALID)
    }

    @Test
    fun `M throw an error W initialize() {envName not valid, isDebug=true}`(
        @IntForgery fakeFlags: Int,
        @StringForgery(regex = "[\\$%\\*@][a-zA-Z0-9_:./-]{0,200}") invalidEnvName: String
    ) {
        // Given
        appContext.fakeAppInfo.flags = fakeFlags or ApplicationInfo.FLAG_DEBUGGABLE

        // When
        val exception = assertThrows<IllegalArgumentException> {
            testedCore = DatadogCore(
                appContext.mockInstance,
                fakeInstanceId,
                fakeInstanceName,
                processLifecycleMonitorProvider = { mockProcessLifecycleMonitor }
            )
                .apply {
                    initialize(fakeConfiguration.copy(env = invalidEnvName))
                }
        }

        // Then
        assertThat(exception)
            .hasMessage(DatadogCore.MESSAGE_ENV_NAME_NOT_VALID)
    }

    @Test
    fun `M initialize the ConsentProvider with PENDING W initializing()`() {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(fakeConfiguration)
        }

        // Then
        assertThat(testedCore.coreFeature.trackingConsentProvider.getConsent())
            .isEqualTo(TrackingConsent.PENDING)
    }

    @Test
    fun `M not set lib verbosity W initializing() {dev mode when debug, debug=false}`(
        @IntForgery fakeFlags: Int
    ) {
        // Given
        Datadog.setVerbosity(Int.MAX_VALUE)
        appContext.fakeAppInfo.flags = fakeFlags and ApplicationInfo.FLAG_DEBUGGABLE.inv()

        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        enableDeveloperModeWhenDebuggable = true
                    )
                )
            )
        }

        // Then
        assertThat(Datadog.libraryVerbosity)
            .isEqualTo(Int.MAX_VALUE)
    }

    @Test
    fun `M set lib verbosity W initializing() {dev mode when debug, debug=true}`(
        @IntForgery fakeFlags: Int
    ) {
        // Given
        appContext.fakeAppInfo.flags = fakeFlags or ApplicationInfo.FLAG_DEBUGGABLE

        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        enableDeveloperModeWhenDebuggable = true
                    )
                )
            )
        }

        // Then
        assertThat(Datadog.libraryVerbosity)
            .isEqualTo(Log.VERBOSE)
    }

    @Test
    fun `M not set isDeveloperModeEnabled W initializing() {dev mode when debug, debug=false}`(
        @IntForgery fakeFlags: Int
    ) {
        // Given
        Datadog.setVerbosity(Int.MAX_VALUE)
        appContext.fakeAppInfo.flags = fakeFlags and ApplicationInfo.FLAG_DEBUGGABLE.inv()

        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        enableDeveloperModeWhenDebuggable = true
                    )
                )
            )
        }

        // Then
        assertThat(testedCore.isDeveloperModeEnabled)
            .isFalse
    }

    @Test
    fun `M set isDeveloperModeEnabled W initializing() {dev mode when debug, debug=true}`(
        @IntForgery fakeFlags: Int
    ) {
        // Given
        appContext.fakeAppInfo.flags = fakeFlags or ApplicationInfo.FLAG_DEBUGGABLE

        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        enableDeveloperModeWhenDebuggable = true
                    )
                )
            )
        }

        // Then
        assertThat(testedCore.isDeveloperModeEnabled)
            .isTrue
    }

    @Test
    fun `M submit core config telemetry W initializing()`(
        forge: Forge
    ) {
        // Given
        val trackErrors = forge.aBool()
        val useProxy = forge.aBool()
        val useLocalEncryption = forge.aBool()
        val usePersistenceStrategyFactory = forge.aBool()
        val batchSize = forge.aValueFrom(BatchSize::class.java)
        val uploadFrequency = forge.aValueFrom(UploadFrequency::class.java)
        val batchProcessingLevel = forge.aValueFrom(BatchProcessingLevel::class.java)

        val configuration = Configuration.Builder(
            clientToken = fakeConfiguration.clientToken,
            env = fakeConfiguration.env,
            variant = fakeConfiguration.variant,
            service = fakeConfiguration.service
        ).apply {
            if (useProxy) {
                setProxy(mock(), forge.aNullable { mock() })
            }
            if (useLocalEncryption) {
                val mockEncryption = mock<Encryption>()
                whenever(mockEncryption.encrypt(any())) doAnswer { it.getArgument<ByteArray>(0) }
                whenever(mockEncryption.decrypt(any())) doAnswer { it.getArgument<ByteArray>(0) }
                setEncryption(mockEncryption)
            }
            if (usePersistenceStrategyFactory) {
                setPersistenceStrategyFactory(mock())
            }
        }
            .setBatchSize(batchSize)
            .setUploadFrequency(uploadFrequency)
            .setBatchProcessingLevel(batchProcessingLevel)
            .setCrashReportsEnabled(trackErrors)
            .build()

        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(configuration)
        }

        // Then
        val mockRumFeature = mock<SdkFeature>()
        testedCore.features += Feature.RUM_FEATURE_NAME to mockRumFeature

        val mockTracingFeature = mock<SdkFeature>()
        testedCore.features += Feature.TRACING_FEATURE_NAME to mockTracingFeature

        testedCore.coreFeature.uploadExecutorService.queue
            .toTypedArray()
            .forEach {
                it.run()
            }
        testedCore.coreFeature.uploadExecutorService.shutdownNow()

        argumentCaptor<InternalTelemetryEvent> {
            verify(mockRumFeature).sendEvent(capture())
            val telemetryConfigurationEvent = firstValue as InternalTelemetryEvent.Configuration
            assertThat(telemetryConfigurationEvent.trackErrors)
                .isEqualTo(configuration.crashReportsEnabled)
            assertThat(telemetryConfigurationEvent.batchSize)
                .isEqualTo(configuration.coreConfig.batchSize.windowDurationMs)
            assertThat(telemetryConfigurationEvent.useLocalEncryption)
                .isEqualTo(configuration.coreConfig.encryption != null)
            assertThat(telemetryConfigurationEvent.batchUploadFrequency)
                .isEqualTo(configuration.coreConfig.uploadFrequency.baseStepMs)
            assertThat(telemetryConfigurationEvent.batchProcessingLevel)
                .isEqualTo(configuration.coreConfig.batchProcessingLevel.maxBatchesPerUploadJob)
            assertThat(telemetryConfigurationEvent.useProxy)
                .isEqualTo(configuration.coreConfig.proxy != null)
        }
    }

    // region AdditionalConfig

    @Test
    fun `M apply source name W initialize() { with source name }`(
        @StringForgery(type = StringForgeryType.ALPHABETICAL) source: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(fakeConfiguration.copy(additionalConfig = mapOf(Datadog.DD_SOURCE_TAG to source)))
        }

        // Then
        assertThat(testedCore.source).isEqualTo(source)
    }

    @Test
    fun `M use default source name W initialize() { with empty source name }`(
        @StringForgery(type = StringForgeryType.WHITESPACE) source: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(additionalConfig = mapOf(Datadog.DD_SOURCE_TAG to source))
            )
        }

        // Then
        assertThat(testedCore.source).isEqualTo(CoreFeature.DEFAULT_SOURCE_NAME)
    }

    @Test
    fun `M use default source name W initialize() { with source name !string }`(
        @IntForgery source: Int
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(additionalConfig = mapOf(Datadog.DD_SOURCE_TAG to source))
            )
        }

        // Then
        assertThat(testedCore.source).isEqualTo(CoreFeature.DEFAULT_SOURCE_NAME)
    }

    @Test
    fun `M use default source name W initialize() { without source name }`(
        @Forgery customAttributes: CustomAttributes
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(fakeConfiguration.copy(additionalConfig = customAttributes.nonNullData))
        }

        // Then
        assertThat(testedCore.source).isEqualTo(CoreFeature.DEFAULT_SOURCE_NAME)
    }

    @Test
    fun `M apply sdk version W applyAdditionalConfig(config) { with sdk version }`(
        @StringForgery(regex = "[0-9]+(\\.[0-9]+)+") sdkVersion: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    additionalConfig = mapOf(Datadog.DD_SDK_VERSION_TAG to sdkVersion)
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.sdkVersion).isEqualTo(sdkVersion)
    }

    @Test
    fun `M use default sdk version W applyAdditionalConfig(config) { with empty sdk version }`(
        @StringForgery(type = StringForgeryType.WHITESPACE) sdkVersion: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    additionalConfig = mapOf(Datadog.DD_SDK_VERSION_TAG to sdkVersion)
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.sdkVersion).isEqualTo(CoreFeature.DEFAULT_SDK_VERSION)
    }

    @Test
    fun `M use default sdk version W applyAdditionalConfig(config) { with sdk version !string }`(
        @Forgery sdkVersion: URL
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    additionalConfig = mapOf(Datadog.DD_SDK_VERSION_TAG to sdkVersion)
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.sdkVersion).isEqualTo(CoreFeature.DEFAULT_SDK_VERSION)
    }

    @Test
    fun `M use default sdk version W applyAdditionalConfig(config) { without sdk version }`(
        @Forgery customAttributes: CustomAttributes
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(fakeConfiguration.copy(additionalConfig = customAttributes.nonNullData))
        }

        // Then
        assertThat(testedCore.coreFeature.sdkVersion).isEqualTo(CoreFeature.DEFAULT_SDK_VERSION)
    }

    @Test
    fun `M apply app version W applyAdditionalConfig(config) { with app version }`(
        @StringForgery appVersion: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    additionalConfig = mapOf(Datadog.DD_APP_VERSION_TAG to appVersion)
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.packageVersionProvider.version).isEqualTo(appVersion)
    }

    @Test
    fun `M use default app version W applyAdditionalConfig(config) { with empty app version }`(
        forge: Forge
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    version = null,
                    additionalConfig = mapOf(Datadog.DD_APP_VERSION_TAG to forge.aWhitespaceString())
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.packageVersionProvider.version).isEqualTo(
            appContext.fakeVersionName
        )
    }

    @Test
    fun `M use default app version W applyAdditionalConfig(config) { with app version !string }`(
        forge: Forge
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    version = null,
                    additionalConfig = mapOf(Datadog.DD_APP_VERSION_TAG to forge.anInt())
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.packageVersionProvider.version).isEqualTo(
            appContext.fakeVersionName
        )
    }

    @Test
    fun `M apply app version from config W initialize { version in config is not null }`(
        @StringForgery appVersion: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    version = appVersion
                )
            )
        }

        // Then
        assertThat(testedCore.coreFeature.packageVersionProvider.version).isEqualTo(appVersion)
    }

    @Test
    fun `M create and sync RemoteConfigService W initialize() { remoteConfigurationId set }`(
        @StringForgery fakeRemoteConfigurationId: String
    ) {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // Then
        assertThat(testedCore.remoteConfigService).isSameAs(mockRemoteConfigService)
        verify(mockRemoteConfigService).syncWithRemote()
    }

    @Test
    fun `M pass remote configuration mode to factory W initialize() { remoteConfigurationId set }`(
        @StringForgery fakeRemoteConfigurationId: String
    ) {
        listOf(
            Configuration.RemoteConfigurationMode.FetchAndApply,
            Configuration.RemoteConfigurationMode.StoreOnly(applied = false),
            Configuration.RemoteConfigurationMode.StoreOnly(applied = true)
        ).forEach { fakeMode ->
            // Given
            var capturedMode: Configuration.RemoteConfigurationMode? = null

            // When
            testedCore = DatadogCore(
                appContext.mockInstance,
                fakeInstanceId,
                fakeInstanceName,
                processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
                executorServiceFactory = mockExecutorServiceFactory,
                remoteConfigServiceFactory = { _, _, _, _, _, _, _, mode ->
                    capturedMode = mode
                    mockRemoteConfigService
                }
            ).apply {
                initialize(
                    fakeConfiguration.copy(
                        coreConfig = fakeConfiguration.coreConfig.copy(
                            remoteConfigurationId = fakeRemoteConfigurationId,
                            remoteConfigurationMode = fakeMode
                        )
                    )
                )
            }
            testedCore.stop()

            // Then
            assertThat(capturedMode).isEqualTo(fakeMode)
        }
    }

    @Test
    fun `M not create RemoteConfigService W initialize() { remoteConfigurationId null }`() {
        // When
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = null
                    )
                )
            )
        }

        // Then
        assertThat(testedCore.remoteConfigService).isNull()
        verify(mockRemoteConfigService, never()).syncWithRemote()
    }

    @Test
    fun `M stop RemoteConfigService W stop() { remoteConfigurationId set }`(
        @StringForgery fakeRemoteConfigurationId: String
    ) {
        // Given
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // When
        testedCore.stop()

        // Then
        verify(mockRemoteConfigService).stop()
    }

    @Test
    fun `M remove the RC lifecycle callback W stop() { remoteConfigurationId set }`(
        @StringForgery fakeRemoteConfigurationId: String
    ) {
        // Given
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    crashReportsEnabled = false,
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // When
        testedCore.stop()

        // Then
        argumentCaptor<ProcessLifecycleMonitor.Callback> {
            verify(mockProcessLifecycleMonitor, times(2)).addCallback(capture())
            val rcCallback = allValues.filterIsInstance<RemoteConfigLifecycleCallback>().single()
            verify(mockProcessLifecycleMonitor).removeCallback(rcCallback)
        }
    }

    @Test
    fun `M use NoOpRemoteConfigFetcher W setupRemoteConfiguration() { secondary process }`(
        @StringForgery fakeRemoteConfigurationId: String
    ) {
        // Given — initialize normally (main process), then set isMainProcess=false
        // and call setupRemoteConfiguration() directly to exercise the secondary process path
        var capturedFetcher: RemoteConfigFetcher? = null
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = { _, _, fetcher, _, _, _, _, _ ->
                capturedFetcher = fetcher
                mockRemoteConfigService
            }
        ).apply {
            initialize(fakeConfiguration)
            // Simulate secondary process then re-run setupRemoteConfiguration directly
            coreFeature.isMainProcess = false
            setupRemoteConfiguration(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // Then — secondary process path uses NoOpRemoteConfigFetcher (no network, no OkHttp cache)
        assertThat(capturedFetcher).isInstanceOf(NoOpRemoteConfigFetcher::class.java)
    }

    @Test
    fun `M not add an RC lifecycle callback W setupRemoteConfiguration() { secondary process }`(
        @StringForgery fakeRemoteConfigurationId: String
    ) {
        // Given
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(fakeConfiguration)
            coreFeature.isMainProcess = false
            setupRemoteConfiguration(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // Then — secondary processes should not add an RC lifecycle callback.
        // Checked directly on the field to avoid captor ambiguity with calls from initialize().
        assertThat(testedCore.rcLifecycleCallback).isNull()
    }

    @Test
    fun `M return remoteConfiguration W remoteConfiguration { remoteConfigurationId set }`(
        @StringForgery fakeRemoteConfigurationId: String,
        @Forgery fakeRemoteConfiguration: RemoteConfiguration
    ) {
        // Given
        whenever(mockRemoteConfigService.getCurrentConfig()).doReturn(fakeRemoteConfiguration)
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = fakeRemoteConfigurationId
                    )
                )
            )
        }

        // When / Then
        assertThat(testedCore.remoteConfiguration).isSameAs(fakeRemoteConfiguration)
    }

    @Test
    fun `M return null W remoteConfiguration { remoteConfigurationId null }`() {
        // Given
        testedCore = DatadogCore(
            appContext.mockInstance,
            fakeInstanceId,
            fakeInstanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(
                fakeConfiguration.copy(
                    coreConfig = fakeConfiguration.coreConfig.copy(
                        remoteConfigurationId = null
                    )
                )
            )
        }

        // When / Then
        // remoteConfigService is null when remoteConfigurationId is null (setupRemoteConfiguration
        // returns early), so remoteConfiguration delegates to null?.getCurrentConfig() = null.
        assertThat(testedCore.remoteConfiguration).isNull()
    }

    // endregion

    // region Remote configuration last-used record

    @Test
    fun `M write last-used record W setupRemoteConfiguration() { store-only, RC ID set }`(
        @Forgery fakeRcId: UUID,
        @Forgery fakeSite: DatadogSite
    ) {
        // Given
        testedCore = initializedCoreWithInlineUploadExecutor(fakeInstanceName)
        writeRecord(fakeInstanceName, STALE_RECORD)

        // When
        testedCore.setupRemoteConfiguration(
            rcConfiguration(rcId = fakeRcId.toString(), storeOnly = true, site = fakeSite)
        )

        // Then
        val storageFolderName = testedCore.coreFeature.storageDir.name
        assertThat(recordFile(fakeInstanceName))
            .hasContent("{\"id\":\"$fakeRcId\",\"site\":\"${fakeSite.siteName}\",\"folder\":\"$storageFolderName\"}")
    }

    @Test
    fun `M delete last-used record W setupRemoteConfiguration() { store-only, no RC ID }`() {
        // Given
        testedCore = initializedCoreWithInlineUploadExecutor(fakeInstanceName)
        writeRecord(fakeInstanceName, STALE_RECORD)

        // When
        testedCore.setupRemoteConfiguration(rcConfiguration(rcId = null, storeOnly = true))

        // Then
        assertThat(recordFile(fakeInstanceName)).doesNotExist()
        assertThat(testedCore.remoteConfigService).isNull()
    }

    @Test
    fun `M not touch last-used record W setupRemoteConfiguration() { store-only off }`(
        forge: Forge
    ) {
        // Given
        testedCore = initializedCoreWithInlineUploadExecutor(fakeInstanceName)
        writeRecord(fakeInstanceName, STALE_RECORD)

        // When
        testedCore.setupRemoteConfiguration(
            rcConfiguration(rcId = forge.aNullable { getForgery<UUID>().toString() }, storeOnly = false)
        )

        // Then
        assertThat(recordFile(fakeInstanceName)).hasContent(STALE_RECORD)
    }

    @Test
    fun `M not write last-used record W setupRemoteConfiguration() { store-only, secondary process }`(
        @Forgery fakeRcId: UUID
    ) {
        // Given
        testedCore = initializedCoreWithInlineUploadExecutor(fakeInstanceName)
        testedCore.coreFeature.isMainProcess = false

        // When
        testedCore.setupRemoteConfiguration(rcConfiguration(rcId = fakeRcId.toString(), storeOnly = true))

        // Then
        assertThat(recordFile(fakeInstanceName)).doesNotExist()
    }

    @Test
    fun `M write default record W setupRemoteConfiguration() { default instance }`(
        @Forgery fakeRcId: UUID
    ) {
        // Given
        testedCore = initializedCoreWithInlineUploadExecutor(SdkCoreRegistry.DEFAULT_INSTANCE_NAME)

        // When
        testedCore.setupRemoteConfiguration(rcConfiguration(rcId = fakeRcId.toString(), storeOnly = true))

        // Then
        assertThat(recordFile(null)).exists()
    }

    // endregion

    private fun initializedCoreWithInlineUploadExecutor(instanceName: String): DatadogCore {
        whenever(mockUploadExecutor.execute(any())) doAnswer {
            it.getArgument<Runnable>(0).run()
        }
        return DatadogCore(
            appContext.mockInstance,
            fakeStorageInstanceId,
            instanceName,
            processLifecycleMonitorProvider = { mockProcessLifecycleMonitor },
            executorServiceFactory = mockExecutorServiceFactory,
            remoteConfigServiceFactory = mockRemoteConfigServiceFactory
        ).apply {
            initialize(fakeConfiguration)
            coreFeature.uploadExecutorService.shutdownNow()
            coreFeature.uploadExecutorService = mockUploadExecutor
        }
    }

    private fun rcConfiguration(
        rcId: String?,
        storeOnly: Boolean,
        site: DatadogSite = fakeConfiguration.coreConfig.site
    ): Configuration {
        return fakeConfiguration.copy(
            coreConfig = fakeConfiguration.coreConfig.copy(
                remoteConfigurationId = rcId,
                remoteConfigurationMode = if (storeOnly) {
                    Configuration.RemoteConfigurationMode.StoreOnly(applied = false)
                } else {
                    Configuration.RemoteConfigurationMode.FetchAndApply
                },
                site = site
            )
        )
    }

    private fun recordFile(instanceName: String?): File {
        val fileName = if (instanceName ==
            null
        ) {
            "default"
        } else {
            checkNotNull(Sha256HashGenerator().generate(instanceName))
        }
        return File(File(appContext.fakeCacheDir, "datadog-rc"), "$fileName.json")
    }

    private fun writeRecord(instanceName: String?, content: String) {
        val file = recordFile(instanceName)
        file.parentFile?.mkdirs()
        file.writeText(content)
    }

    companion object {
        private const val STALE_RECORD = "{\"id\":\"stale-id\",\"site\":\"stale-site\"}"

        val appContext = ApplicationContextTestConfiguration(Application::class.java)

        @TestConfigurationsProvider
        @JvmStatic
        fun getTestConfigurations(): List<TestConfiguration> {
            return listOf(appContext)
        }
    }
}
