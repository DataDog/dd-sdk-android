# 3.18.0 / 2026-12-21

* [FEATURE] Flags: Add `staleAfter` and `expireAfter` to `FlagsConfiguration.Builder` to limit the age of served flags. See [#4294](https://github.com/DataDog/dd-sdk-android/pull/4294)
* [FEATURE] RUM: Report HTTP cache delivery (`delivery_type` and `transfer_size`) on RUM resources for OkHttp and Cronet. See [#4178](https://github.com/DataDog/dd-sdk-android/pull/4178)
* [BUGFIX] Core: Cancel tasks dropped by `BackPressuredBlockingQueue` so callers waiting on their `Future` do not block indefinitely. See [#4284](https://github.com/DataDog/dd-sdk-android/pull/4284)
* [BUGFIX] Core: Handle decryption failures in `EncryptedFileReaderWriter` by catching exceptions from custom `Encryption` and returning empty data. See [#4387](https://github.com/DataDog/dd-sdk-android/pull/4387)
* [BUGFIX] RUM: Report fatal ANRs when the trace contains only a native backtrace. See [#4312](https://github.com/DataDog/dd-sdk-android/pull/4312)
* [BUGFIX] RUM: Use server timestamps for late crash and fatal ANR offset comparisons to handle device clock drift. See [#4324](https://github.com/DataDog/dd-sdk-android/pull/4324)
* [BUGFIX] RUM: Stop leaking executor threads in `NavigationViewTrackingStrategy`. See [#4335](https://github.com/DataDog/dd-sdk-android/pull/4335)
* [BUGFIX] RUM: Mark vital value fields `@Volatile` in `RumViewScope`. See [#4363](https://github.com/DataDog/dd-sdk-android/pull/4363)
* [BUGFIX] RUM: Remove internal instrumentation type keys so they do not leak into RUM view attributes. See [#4371](https://github.com/DataDog/dd-sdk-android/pull/4371)
* [BUGFIX] RUM: Drop the previous pending resource on duplicate `startResource` keys to prevent view and session leaks. See [#4383](https://github.com/DataDog/dd-sdk-android/pull/4383)
* [BUGFIX] RUM: Synchronize `Gate.setRumContext` context changes to fix a race in timeseries gate activation. See [#4389](https://github.com/DataDog/dd-sdk-android/pull/4389)
* [BUGFIX] WebView: Catch `ClassCastException` when `usr` in WebView logs is null or not a JSON object. See [#4385](https://github.com/DataDog/dd-sdk-android/pull/4385)
* [BUGFIX] Session Replay: Record color filters, alpha, and draw-time vector effects on ARGB bitmaps and Compose 1.5 vectors. See [#4310](https://github.com/DataDog/dd-sdk-android/pull/4310)
* [BUGFIX] Session Replay: Clear the touch buffer when the RUM context is invalid to fix unbounded memory growth, and drop redundant `MotionEvent` copies. See [#4362](https://github.com/DataDog/dd-sdk-android/pull/4362)
* [BUGFIX] Session Replay: Preserve text field underlines and round recorded text sizes accurately. See [#4372](https://github.com/DataDog/dd-sdk-android/pull/4372)
* [IMPROVEMENT] Core: Use `ThreadLocalRandom` for rate-based sampling to avoid allocations and lock contention. See [#4319](https://github.com/DataDog/dd-sdk-android/pull/4319)
* [IMPROVEMENT] Core: Defer `OkHttpClient` creation in `createOkHttpCallFactory` until the first request. See [#4331](https://github.com/DataDog/dd-sdk-android/pull/4331)
* [IMPROVEMENT] Read allocation-heavy computed properties once per function across RUM, Trace, OkHttp, and Session Replay. See [#4337](https://github.com/DataDog/dd-sdk-android/pull/4337)
* [IMPROVEMENT] RUM: Resolve the scroll target once per gesture in `GesturesListener`. See [#4339](https://github.com/DataDog/dd-sdk-android/pull/4339)
* [IMPROVEMENT] RUM: Support the updated memory timeseries schema (`memory_non_resident` replacing `memory_percent`). See [#4237](https://github.com/DataDog/dd-sdk-android/pull/4237)
* [IMPROVEMENT] WebView: Consume WebView bridge events off the `JavaBridge` thread on the persistence executor. See [#4340](https://github.com/DataDog/dd-sdk-android/pull/4340)
* [IMPROVEMENT] Session Replay: Reserve bitmaps held by detached drawables against the capture byte budget. See [#4288](https://github.com/DataDog/dd-sdk-android/pull/4288)
* [IMPROVEMENT] Session Replay: Precompute benchmark span attribute maps instead of allocating them per recorded node. See [#4320](https://github.com/DataDog/dd-sdk-android/pull/4320)
* [IMPROVEMENT] Session Replay: Avoid double-buffering Session Replay upload bodies. See [#4322](https://github.com/DataDog/dd-sdk-android/pull/4322)
* [IMPROVEMENT] Session Replay: Improve Compose Session Replay startup and capture performance:
  - Defer Compose reflection lookups off Session Replay startup. See [#4326](https://github.com/DataDog/dd-sdk-android/pull/4326)
  - Evaluate `SemanticsNode.children` once per Compose node. See [#4327](https://github.com/DataDog/dd-sdk-android/pull/4327)
  - Reuse `ModifierInfo` lists in Session Replay Compose resolvers. See [#4328](https://github.com/DataDog/dd-sdk-android/pull/4328)
* [IMPROVEMENT] Session Replay: Reduce heatmap identifier main-thread cost by reusing thread-local `SHA-256` digests and skipping lookups for generated view IDs. See [#4346](https://github.com/DataDog/dd-sdk-android/pull/4346)
* [IMPROVEMENT] Session Replay: Reduce `NodeFlattener` processing cost with a single back-to-front opaque coverage pass. See [#4348](https://github.com/DataDog/dd-sdk-android/pull/4348)
* [IMPROVEMENT] Flags: Use the `compute.ff-cdn` host for precompute requests. See [#4306](https://github.com/DataDog/dd-sdk-android/pull/4306)
* [IMPROVEMENT] Profiling: Declare `minCompileSdk = 35` in AAR metadata, add consumer R8 rules for guarded API 36 ANR types, and verify API 35 consumer compatibility in CI. See [#4195](https://github.com/DataDog/dd-sdk-android/pull/4195)
* [MAINTENANCE] Core: Add internal Remote Configuration store-only mode and pre-init cache reader for cross-platform SDKs:
  - Add internal Remote Configuration store-only and applied options to `_InternalProxy`. See [#4364](https://github.com/DataDog/dd-sdk-android/pull/4364)
  - Add store-only mode to `RemoteConfigService`. See [#4365](https://github.com/DataDog/dd-sdk-android/pull/4365)
  - Add a pre-init reader for the last-used Remote Configuration document in `_InternalProxy`. See [#4366](https://github.com/DataDog/dd-sdk-android/pull/4366)
* [MAINTENANCE] Core: Simplify JSON attribute serialization and consolidate attribute test assertions. See [#4342](https://github.com/DataDog/dd-sdk-android/pull/4342)
* [MAINTENANCE] RUM: Add internal manual TTID reporting APIs in `_RumInternalProxy` for cross-platform SDKs. See [#4345](https://github.com/DataDog/dd-sdk-android/pull/4345)
* [MAINTENANCE] Flags: Add internal response signing verification and rules configuration decoding primitives:
  - Add an internal certificate chain verifier for response signing. See [#4296](https://github.com/DataDog/dd-sdk-android/pull/4296)
  - Add an internal RFC 9421 response verifier for flags. See [#4295](https://github.com/DataDog/dd-sdk-android/pull/4295)
  - Add an internal hand-written protobuf decoder for rules configuration. See [#4254](https://github.com/DataDog/dd-sdk-android/pull/4254)
* [MAINTENANCE] Update Android SDK build levels:
  - Bump `TARGET_SDK` to `37`, Build Tools to `37.0.0`, and Gradle to `9.9.4`. See [#4126](https://github.com/DataDog/dd-sdk-android/pull/4126)
  - Bump `COMPILE_SDK` to API `37.2`. See [#4368](https://github.com/DataDog/dd-sdk-android/pull/4368)
* [MAINTENANCE] Upgrade `ktlint` to `2.0.0` and `ktlint-gradle` to `15.0.1`:
  - Upgrade `ktlint` to `2.0.0`. See [#4329](https://github.com/DataDog/dd-sdk-android/pull/4329)
  - Upgrade `ktlint-gradle` to `15.0.1`. See [#4341](https://github.com/DataDog/dd-sdk-android/pull/4341)
* [MAINTENANCE] Upgrade and expand Detekt checks:
  - Upgrade Detekt to `2.0.0-alpha.8`. See [#4347](https://github.com/DataDog/dd-sdk-android/pull/4347)
  - Extend Detekt to integration tests and internal tools. See [#4105](https://github.com/DataDog/dd-sdk-android/pull/4105)
* [MAINTENANCE] Harden Gradle build logic in `build-logic`. See [#4374](https://github.com/DataDog/dd-sdk-android/pull/4374)
* [MAINTENANCE] Fix `with-backend` instrumentation dependency resolution. See [#4369](https://github.com/DataDog/dd-sdk-android/pull/4369)
* [MAINTENANCE] Migrate CI integration tests to KVM GitLab runners. See [#4332](https://github.com/DataDog/dd-sdk-android/pull/4332)
* [MAINTENANCE] Revert release merge-back CI automation. See [#4323](https://github.com/DataDog/dd-sdk-android/pull/4323)
* [MAINTENANCE] Stabilize flaky unit tests:
  - Fix flaky `DatadogLogHandlerTest` attribute keys. See [#4321](https://github.com/DataDog/dd-sdk-android/pull/4321)
  - Stabilize the Flags exposure timestamp test. See [#4360](https://github.com/DataDog/dd-sdk-android/pull/4360)
  - Stabilize the Logs account serialization test. See [#4361](https://github.com/DataDog/dd-sdk-android/pull/4361)
* [MAINTENANCE] Update the Kotlin sample app:
  - Add a native-only ANR reproduction case to the Kotlin sample app. See [#4317](https://github.com/DataDog/dd-sdk-android/pull/4317)
  - Add a memory pressure screen with over-budget simulation to the Kotlin sample app. See [#4359](https://github.com/DataDog/dd-sdk-android/pull/4359)
* [MAINTENANCE] Give FFE ownership of the Flags sample and fixture workflow in `CODEOWNERS`. See [#4313](https://github.com/DataDog/dd-sdk-android/pull/4313)
* [MAINTENANCE] Add Gradle project isolation and benchmarking rules to `AGENTS.md`. See [#4394](https://github.com/DataDog/dd-sdk-android/pull/4394)

# 3.17.0 / 2026-12-08

* [FEATURE] Flags: Add experimentation opt-out modes (`ExperimentationOptOutMode`) to `FlagsClient.Builder`. See [#4024](https://github.com/DataDog/dd-sdk-android/pull/4024)
* [FEATURE] Flags: Support `flagSelection` on precompute requests in `FlagsConfiguration.Builder`. See [#4031](https://github.com/DataDog/dd-sdk-android/pull/4031)
* [FEATURE] Flags: Add subject authorization for flag assignments. See [#4135](https://github.com/DataDog/dd-sdk-android/pull/4135)
* [FEATURE] Flags: Add per-client `trackExposures` and `trackEvaluations` controls to `FlagsClient.Builder`. See [#4220](https://github.com/DataDog/dd-sdk-android/pull/4220)
* [FEATURE] Flags: Support per-flag split features and shared exposure decisions:
  - Route split features from precomputed assignments and add OpenFeature `ExposureHook` to share exposure decisions. See [#4113](https://github.com/DataDog/dd-sdk-android/pull/4113)
  - Preserve split features on flag snapshots and honor exposure tracking consent. See [#4285](https://github.com/DataDog/dd-sdk-android/pull/4285)
* [BUGFIX] Trace: Bump `opentelemetry-api` to 1.67.0 (CVE-2026-45292, CVE-2026-118259) and fix `tracestate` header parsing. See [#4133](https://github.com/DataDog/dd-sdk-android/pull/4133)
* [BUGFIX] Core: Release the batch read lock on exceptions in `ConsentAwareStorage` and drop undecryptable events. See [#4179](https://github.com/DataDog/dd-sdk-android/pull/4179)
* [BUGFIX] Core: Mark cross-thread fields `@Volatile` in `CoreFeature` and `SdkFeature`. See [#4224](https://github.com/DataDog/dd-sdk-android/pull/4224)
* [BUGFIX] Core: Synchronize `onlyOnce` log tracking and telemetry deduplication state across threads. See [#4279](https://github.com/DataDog/dd-sdk-android/pull/4279)
* [BUGFIX] RUM: Fix view lifecycle and attribute handling on session renewal and `stopSession`:
  - Renew only the active view on session renewal. See [#4100](https://github.com/DataDog/dd-sdk-android/pull/4100)
  - Stop view scopes when the RUM session is renewed. See [#4127](https://github.com/DataDog/dd-sdk-android/pull/4127)
  - Keep global attributes on views stopped by `stopSession`. See [#4232](https://github.com/DataDog/dd-sdk-android/pull/4232)
  - Ensure stopped RUM sessions only drain pending work instead of handling new events or renewing. See [#4244](https://github.com/DataDog/dd-sdk-android/pull/4244)
  - Restart the active foreground view with its current attributes after `stopSession`. See [#4262](https://github.com/DataDog/dd-sdk-android/pull/4262)
* [BUGFIX] RUM: Fix fragment view tracking lifecycle:
  - Stabilize fragment view keys after removal so delayed stops still match. See [#4233](https://github.com/DataDog/dd-sdk-android/pull/4233)
  - Stop the fragment view when its `FragmentActivity` is stopped. See [#4282](https://github.com/DataDog/dd-sdk-android/pull/4282)
* [BUGFIX] RUM: Timestamp resource errors at failure time. See [#4151](https://github.com/DataDog/dd-sdk-android/pull/4151)
* [BUGFIX] RUM: Disable RUM debugging and remove the debug overlay when `RumFeature` stops. See [#4175](https://github.com/DataDog/dd-sdk-android/pull/4175)
* [BUGFIX] RUM: Make `PreLaunchRumAppStartupDetector` thread-safe. See [#4198](https://github.com/DataDog/dd-sdk-android/pull/4198)
* [BUGFIX] RUM: Ignore view attribute updates on stopped views. See [#4258](https://github.com/DataDog/dd-sdk-android/pull/4258)
* [BUGFIX] RUM: Avoid `SettingNotFoundException` when reading `Settings.Global` float values. See [#4264](https://github.com/DataDog/dd-sdk-android/pull/4264)
* [BUGFIX] RUM: Fix memory leaks in slow frames tracking. See [#4305](https://github.com/DataDog/dd-sdk-android/pull/4305)
* [BUGFIX] Compose: Fix Compose 1.13 action tracking and Session Replay capture. See [#4226](https://github.com/DataDog/dd-sdk-android/pull/4226)
* [BUGFIX] Session Replay: Fix crashes when weak window references are collected:
  - Fix crash when weak keys are collected during listener cleanup. See [#4137](https://github.com/DataDog/dd-sdk-android/pull/4137)
  - Fix crash when snapshotting active windows with cleared weak keys. See [#4141](https://github.com/DataDog/dd-sdk-android/pull/4141)
* [BUGFIX] Session Replay: Update capture request state atomically in the recorder to prevent lost capture requests. See [#4176](https://github.com/DataDog/dd-sdk-android/pull/4176)
* [BUGFIX] Session Replay: Fix crash and rendering when capturing `FloatingActionButton` backgrounds. See [#4192](https://github.com/DataDog/dd-sdk-android/pull/4192)
* [BUGFIX] Session Replay: Fix Compose image and tinted icon recording:
  - Record root-filling Compose images at the origin while preserving the scrolling-artifact guard. See [#4234](https://github.com/DataDog/dd-sdk-android/pull/4234)
  - Preserve Compose icon tint in Session Replay. See [#4280](https://github.com/DataDog/dd-sdk-android/pull/4280)
* [BUGFIX] Profiling: Guard against missing `ProfilingManager` on API 35 and API 36 devices:
  - Safely acquire the `ProfilingManager` instance when registering ANR triggers. See [#4168](https://github.com/DataDog/dd-sdk-android/pull/4168)
  - Guard profiling start against missing `ProfilingManager`. See [#4278](https://github.com/DataDog/dd-sdk-android/pull/4278)
* [BUGFIX] Profiling: Prevent continuous profiling from restarting after `stop()`. See [#4147](https://github.com/DataDog/dd-sdk-android/pull/4147)
* [BUGFIX] NDK: Let Mono handle managed fault signals before NDK crash reporting. See [#4098](https://github.com/DataDog/dd-sdk-android/pull/4098)
* [IMPROVEMENT] Core: Fall back to per-thread stack capture when `Thread.getAllStackTraces()` fails. See [#4111](https://github.com/DataDog/dd-sdk-android/pull/4111)
* [IMPROVEMENT] Core: Pre-compile regular expressions in `DatadogDataConstraints`. See [#4311](https://github.com/DataDog/dd-sdk-android/pull/4311)
* [IMPROVEMENT] Core: Trim unused transitive dependencies across SDK modules. See [#4184](https://github.com/DataDog/dd-sdk-android/pull/4184)
* [IMPROVEMENT] RUM: Send a full view event every 10 partial view updates. See [#4190](https://github.com/DataDog/dd-sdk-android/pull/4190)
* [IMPROVEMENT] RUM: Keep the `ANRException` class name in RUM consumer ProGuard/R8 rules. See [#4251](https://github.com/DataDog/dd-sdk-android/pull/4251)
* [IMPROVEMENT] Profiling: Compress Perfetto trace attachments with gzip before upload. See [#4193](https://github.com/DataDog/dd-sdk-android/pull/4193)
* [IMPROVEMENT] Profiling: Reduce memory usage and drop oversized profiles:
  - Drop oversized profiles before reading them into memory and persisting. See [#4170](https://github.com/DataDog/dd-sdk-android/pull/4170)
  - Avoid extra copies of large profiles when saving and uploading. See [#4173](https://github.com/DataDog/dd-sdk-android/pull/4173)
* [IMPROVEMENT] Profiling: Add the API 36 `@RequiresApi` requirement to `ProfilingConfiguration.enableAnrTrigger`. See [#4157](https://github.com/DataDog/dd-sdk-android/pull/4157)
* [IMPROVEMENT] Session Replay: Stop shipping `ui-tooling` as a transitive dependency of `dd-sdk-android-session-replay-compose`. See [#4158](https://github.com/DataDog/dd-sdk-android/pull/4158)
* [IMPROVEMENT] Session Replay: Reduce memory usage and allocations during snapshot filtering and segment compression:
  - Reduce allocations during Session Replay snapshot filtering. See [#4094](https://github.com/DataDog/dd-sdk-android/pull/4094)
  - Reduce memory used to compress Session Replay segments. See [#4202](https://github.com/DataDog/dd-sdk-android/pull/4202)
  - Stream Session Replay segment JSON directly into `Deflater`. See [#4309](https://github.com/DataDog/dd-sdk-android/pull/4309)
* [IMPROVEMENT] Session Replay: Improve image capture memory bounds and rendering:
  - Capture Coil crossfades through public painter state. See [#4104](https://github.com/DataDog/dd-sdk-android/pull/4104)
  - Bound Session Replay image capture memory and drop replaced View images from the capture queue. See [#4201](https://github.com/DataDog/dd-sdk-android/pull/4201)
  - Scale large bitmaps and draw hardware bitmaps on the GPU. See [#4247](https://github.com/DataDog/dd-sdk-android/pull/4247)
* [IMPROVEMENT] Flags: Protect Android and Kotlin flag evaluation telemetry across cache, evaluation, and aggregation. See [#4025](https://github.com/DataDog/dd-sdk-android/pull/4025)
* [IMPROVEMENT] Flags: Improve numeric flag evaluation and precomputed assignment parsing:
  - Accept every numeric type in `Int` and `Double` flag reads with lossless conversion checks. See [#4099](https://github.com/DataDog/dd-sdk-android/pull/4099)
  - Align lossless numeric policy, resolve unsupported variation types with `PARSE_ERROR`, and share precomputed conformance fixtures. See [#4101](https://github.com/DataDog/dd-sdk-android/pull/4101)
* [IMPROVEMENT] Flags: Send the `dd-service` header on precompute requests. See [#4177](https://github.com/DataDog/dd-sdk-android/pull/4177)
* [IMPROVEMENT] NDK: Recover crash stack frames through code without unwind tables using arm64 frame pointers and build crash reports outside the signal stack. See [#4206](https://github.com/DataDog/dd-sdk-android/pull/4206)
* [MAINTENANCE] Profiling: Aggregate profiling feature context into a typed `ProfilingContext` data class in `dd-sdk-android-internal`. See [#4243](https://github.com/DataDog/dd-sdk-android/pull/4243)
* [MAINTENANCE] RUM: Accept custom attributes in `_RumInternalProxy.addLongTask`. See [#4112](https://github.com/DataDog/dd-sdk-android/pull/4112)
* [MAINTENANCE] Core: Support attributes in `_InternalProxy._TelemetryProxy.debug`. See [#4189](https://github.com/DataDog/dd-sdk-android/pull/4189)
* [MAINTENANCE] Core: Remove `WeakReference` wrapper around the application `Context` in `ProcessLifecycleCallback`. See [#4121](https://github.com/DataDog/dd-sdk-android/pull/4121)
* [MAINTENANCE] RUM: Rename the RUM vital executor service to scheduler executor service. See [#4182](https://github.com/DataDog/dd-sdk-android/pull/4182)
* [MAINTENANCE] Flags: Remove dead code related to `FlagsRepository`. See [#4103](https://github.com/DataDog/dd-sdk-android/pull/4103)
* [MAINTENANCE] Convert init-only constructor properties to parameters across SDK modules. See [#4142](https://github.com/DataDog/dd-sdk-android/pull/4142)
* [MAINTENANCE] Declare generic variance on internal types. See [#4181](https://github.com/DataDog/dd-sdk-android/pull/4181)
* [MAINTENANCE] Update Gradle to version 9.9.2:
  - Update Gradle to version 9.8.2. See [#4076](https://github.com/DataDog/dd-sdk-android/pull/4076)
  - Update Gradle to version 9.9.2. See [#4222](https://github.com/DataDog/dd-sdk-android/pull/4222)
* [MAINTENANCE] Support the new AGP 9 DSL and improve Gradle build tooling:
  - Improve Gradle setup. See [#4069](https://github.com/DataDog/dd-sdk-android/pull/4069)
  - Support the new DSL for AGP 9. See [#4060](https://github.com/DataDog/dd-sdk-android/pull/4060)
  - Improve Gradle build and test tooling and enforce configuration cache. See [#4088](https://github.com/DataDog/dd-sdk-android/pull/4088)
  - Remove redundant Kotlin source directory mappings. See [#4128](https://github.com/DataDog/dd-sdk-android/pull/4128)
* [MAINTENANCE] Update the Datadog Gradle Plugin version to 1.32.0. See [#4083](https://github.com/DataDog/dd-sdk-android/pull/4083)
* [MAINTENANCE] Bump `ktlint` to version 1.8.0. See [#4095](https://github.com/DataDog/dd-sdk-android/pull/4095)
* [MAINTENANCE] Replace the deprecated Kotlin parser environment in `build-logic`. See [#4102](https://github.com/DataDog/dd-sdk-android/pull/4102)
* [MAINTENANCE] Report transitive Android compile SDK requirements in generated dependency lists. See [#4171](https://github.com/DataDog/dd-sdk-android/pull/4171)
* [MAINTENANCE] Include parameter names in generated `apiSurface` files. See [#4225](https://github.com/DataDog/dd-sdk-android/pull/4225)
* [MAINTENANCE] Expand Detekt checks:
  - Flag unnecessary fully qualified names in Detekt. See [#4235](https://github.com/DataDog/dd-sdk-android/pull/4235)
  - Enable Detekt for samples and benchmarks. See [#4241](https://github.com/DataDog/dd-sdk-android/pull/4241)
  - Enforce exhaustive `when` expressions with Detekt. See [#4246](https://github.com/DataDog/dd-sdk-android/pull/4246)
* [MAINTENANCE] Improve test fixtures and publishing:
  - Release `StubSDKCore` after each test with `@AutoClose` and upgrade JUnit to 5.14.1. See [#4050](https://github.com/DataDog/dd-sdk-android/pull/4050)
  - Use `@AutoClose` for closeable fixtures in `single-fit` tests. See [#4290](https://github.com/DataDog/dd-sdk-android/pull/4290)
  - Break the dependency of test fixtures on `:tools:unit`. See [#4097](https://github.com/DataDog/dd-sdk-android/pull/4097)
  - Fix Android test fixture publishing. See [#4188](https://github.com/DataDog/dd-sdk-android/pull/4188)
  - Publish `dd-sdk-android-benchmark-internal` to internal S3 storage instead of Maven Central. See [#3982](https://github.com/DataDog/dd-sdk-android/pull/3982)
* [MAINTENANCE] Improve CI build caching, analysis, and publishing:
  - Fix CodeQL analysis with cached Gradle builds. See [#4096](https://github.com/DataDog/dd-sdk-android/pull/4096)
  - Introduce S3 Gradle build cache for CI. See [#4134](https://github.com/DataDog/dd-sdk-android/pull/4134)
  - Serialize Sonatype publishing after parallel compilation. See [#4143](https://github.com/DataDog/dd-sdk-android/pull/4143)
  - Prepare more Sonatype publication work in parallel before uploading. See [#4145](https://github.com/DataDog/dd-sdk-android/pull/4145)

# 3.16.0 / 2026-10-29

* [FEATURE] Profiling: Promote the Profiling API from experimental to stable. See [#4061](https://github.com/DataDog/dd-sdk-android/pull/4061)
* [FEATURE] Flags: Add the local flag evaluation telemetry opt-out. See [#3990](https://github.com/DataDog/dd-sdk-android/pull/3990)
* [FEATURE] Flags: Support obfuscated feature flag assignment keys. See [#3941](https://github.com/DataDog/dd-sdk-android/pull/3941)
* [FEATURE] Flags: Add independent native flag tracking operations. See [#4012](https://github.com/DataDog/dd-sdk-android/pull/4012)
* [IMPROVEMENT] Session Replay: Add internal opt-in adaptive scheduling for Session Replay captures. See [#3935](https://github.com/DataDog/dd-sdk-android/pull/3935)
* [IMPROVEMENT] Core: Expose `request`/`response` payloads on `HttpRequestInfo`/`HttpResponseInfo`. See [#3714](https://github.com/DataDog/dd-sdk-android/pull/3714)
* [IMPROVEMENT] RUM: Add the `unreal` source. See [#4048](https://github.com/DataDog/dd-sdk-android/pull/4048)
* [IMPROVEMENT] RUM: Add `is_main_process` and `has_timeseries` to the RUM session:
  - Add `is_main_process` and `has_timeseries` to the RUM session schema. See [#3983](https://github.com/DataDog/dd-sdk-android/pull/3983)
  - Add `is_main_process` to the RUM session. See [#3984](https://github.com/DataDog/dd-sdk-android/pull/3984)
  - Add `has_timeseries` to the RUM session. See [#3985](https://github.com/DataDog/dd-sdk-android/pull/3985)
  - Send the session `has_timeseries` for WebView RUM events. See [#4029](https://github.com/DataDog/dd-sdk-android/pull/4029)
* [IMPROVEMENT] RUM: Stop timeseries collection once the RUM session expires. See [#3940](https://github.com/DataDog/dd-sdk-android/pull/3940)
* [IMPROVEMENT] RUM: Improve the safety of `ViewEventDiff`. See [#4021](https://github.com/DataDog/dd-sdk-android/pull/4021)
* [IMPROVEMENT] RUM: Update the RUM schema. See [#4017](https://github.com/DataDog/dd-sdk-android/pull/4017)
* [IMPROVEMENT] Profiling: Drop stack sampling profiles without stack samples:
  - Drop stack sampling profiles without stack samples. See [#4003](https://github.com/DataDog/dd-sdk-android/pull/4003)
  - Update the Profiling package version check for the empty samples issue. See [#4065](https://github.com/DataDog/dd-sdk-android/pull/4065)
* [IMPROVEMENT] Session Replay: Increase the Session Replay batch expiration. See [#3981](https://github.com/DataDog/dd-sdk-android/pull/3981)
* [IMPROVEMENT] Core: Report each API usage telemetry once per SDK instance. See [#4037](https://github.com/DataDog/dd-sdk-android/pull/4037)
* [IMPROVEMENT] OkHttp: Report span id formatting failures in OkHttp tracing. See [#4057](https://github.com/DataDog/dd-sdk-android/pull/4057)
* [BUGFIX] Core: Bump OkHttp to 4.12.1 to block compromised certificates (CVE-2026-111943). See [#4036](https://github.com/DataDog/dd-sdk-android/pull/4036)
* [BUGFIX] RUM: Fix the slow frame continuity measurement and resend duration corrections in Partial View Updates. See [#3980](https://github.com/DataDog/dd-sdk-android/pull/3980)
* [BUGFIX] Profiling: Clear pending RUM events when continuous profiling fails. See [#4002](https://github.com/DataDog/dd-sdk-android/pull/4002)
* [MAINTENANCE] Extract the shared RUM context into an internal module:
  - Extract the shared RUM context into the `dd-sdk-android-internal` module. See [#4019](https://github.com/DataDog/dd-sdk-android/pull/4019)
  - Migrate readers to the shared RUM context. See [#4027](https://github.com/DataDog/dd-sdk-android/pull/4027)
* [MAINTENANCE] Flags: Use a JSON schema and the model generator for the precomputed assignments request. See [#4053](https://github.com/DataDog/dd-sdk-android/pull/4053)
* [MAINTENANCE] Flags: Send additional Flagging state telemetry on flag requests. See [#4030](https://github.com/DataDog/dd-sdk-android/pull/4030)
* [MAINTENANCE] Use the JDK 21 toolchain. See [#4004](https://github.com/DataDog/dd-sdk-android/pull/4004)
* [MAINTENANCE] Split the Kotlin version for the buildscript classpath and for the runtime classpath. See [#3973](https://github.com/DataDog/dd-sdk-android/pull/3973)
* [MAINTENANCE] Enable custom Detekt checks again. See [#3978](https://github.com/DataDog/dd-sdk-android/pull/3978)
* [MAINTENANCE] Resolve aggregation task dependencies lazily. See [#4011](https://github.com/DataDog/dd-sdk-android/pull/4011)
* [MAINTENANCE] Clean up Gradle API usage in `build-logic`. See [#4016](https://github.com/DataDog/dd-sdk-android/pull/4016)
* [MAINTENANCE] Remove stale generated models in `GenerateJsonSchemaTask`. See [#4022](https://github.com/DataDog/dd-sdk-android/pull/4022)
* [MAINTENANCE] Update the Datadog Gradle Plugin version to 1.31.0. See [#3971](https://github.com/DataDog/dd-sdk-android/pull/3971)
* [MAINTENANCE] Update the `com.datadoghq.dependency-license` plugin to version 0.8.1:
  - Update to version 0.8.0. See [#3999](https://github.com/DataDog/dd-sdk-android/pull/3999)
  - Update to version 0.8.1. See [#4051](https://github.com/DataDog/dd-sdk-android/pull/4051)
* [MAINTENANCE] Optimize PR CI jobs. See [#4018](https://github.com/DataDog/dd-sdk-android/pull/4018)
* [MAINTENANCE] Fix a memory leak in `StubSDKCore`. See [#4045](https://github.com/DataDog/dd-sdk-android/pull/4045)

# 3.15.0 / 2026-10-08

* [FEATURE] RUM: Add the `dd-sdk-android-rum-prelaunch` module to capture TTID before the SDK is initialized. This module is intended for internal use by Datadog cross-platform SDKs only. See [#3635](https://github.com/DataDog/dd-sdk-android/pull/3635)
* [FEATURE] RUM: Use Partial View Updates by default and make `ViewEventWriteConfig` public, configurable with the experimental `RumConfiguration.Builder.setViewEventWriteConfig` API. See [#3900](https://github.com/DataDog/dd-sdk-android/pull/3900)
* [FEATURE] OkHttp: Make the new OkHttp instrumentation available with `ExperimentalRumApi` and `ExperimentalTraceApi`. See [#3898](https://github.com/DataDog/dd-sdk-android/pull/3898)
* [FEATURE] Flags: Add a first-flags callback to the Android Flags client:
  - Add the first-flags callback. See [#3945](https://github.com/DataDog/dd-sdk-android/pull/3945)
  - Isolate first-flags events per subscriber. See [#3965](https://github.com/DataDog/dd-sdk-android/pull/3965)
* [FEATURE] Profiling: ANR-triggered profiling controls:
  - Add the `enableAnrTrigger` opt-out API. See [#3729](https://github.com/DataDog/dd-sdk-android/pull/3729)
  - Support `anrTriggerEnabled` from Remote Configuration. See [#3939](https://github.com/DataDog/dd-sdk-android/pull/3939)
* [IMPROVEMENT] Profiling: Improve trigger-based profiling and profiling events:
  - Implement the `PendingTriggerProfiles` buffer and matching logic. See [#3831](https://github.com/DataDog/dd-sdk-android/pull/3831)
  - Rename pending trigger profile storage APIs. See [#3866](https://github.com/DataDog/dd-sdk-android/pull/3866)
  - Add the `boot_ntp` field to the profile event schema. See [#3836](https://github.com/DataDog/dd-sdk-android/pull/3836)
  - Remove `clock_drift` from the profiling internal context schema. See [#3908](https://github.com/DataDog/dd-sdk-android/pull/3908)
  - Add the `profile_type` tag (`stack_sampling`/`system_trace`) to profiling events. See [#3930](https://github.com/DataDog/dd-sdk-android/pull/3930)
  - Report the profiling configuration in telemetry. See [#3905](https://github.com/DataDog/dd-sdk-android/pull/3905)
  - Reuse `fileDeleteSafe` for all profiling file deletions. See [#3909](https://github.com/DataDog/dd-sdk-android/pull/3909)
  - Check the profiling quota only for RUM sessions sampled for profiling. See [#3960](https://github.com/DataDog/dd-sdk-android/pull/3960)
* [IMPROVEMENT] RUM: Replace the per-session timeseries collector with a process-lifecycle-aware singleton:
  - Add timeseries collector primitives (`Debouncer`, `Gate`, `Looper`). See [#3870](https://github.com/DataDog/dd-sdk-android/pull/3870)
  - Use a process-lifecycle-aware singleton collector. See [#3871](https://github.com/DataDog/dd-sdk-android/pull/3871)
* [IMPROVEMENT] Core: Add batch metrics telemetry for recent features. See [#3899](https://github.com/DataDog/dd-sdk-android/pull/3899)
* [IMPROVEMENT] Core: Honor the internal cleartext opt-in for feature HTTP clients. See [#3926](https://github.com/DataDog/dd-sdk-android/pull/3926)
* [IMPROVEMENT] OkHttp: Cap the body-peek size and skip it for binary media. See [#3857](https://github.com/DataDog/dd-sdk-android/pull/3857)
* [IMPROVEMENT] Flags: Mark initially restored flag assignments as cached. See [#3903](https://github.com/DataDog/dd-sdk-android/pull/3903)
* [BUGFIX] Core: Make `DataUploadTask` resilient to uncaught exceptions. See [#3887](https://github.com/DataDog/dd-sdk-android/pull/3887)
* [BUGFIX] Core: Guard against a corrupted negative block size in `PlainBatchFileReaderWriter`. See [#3890](https://github.com/DataDog/dd-sdk-android/pull/3890)
* [BUGFIX] Logs: Use the safe stacktrace util when generating the stacktrace for `generateLog`. See [#3864](https://github.com/DataDog/dd-sdk-android/pull/3864)
* [BUGFIX] RUM: Fix a crash when unmarshalling synthetics intent extras. See [#3885](https://github.com/DataDog/dd-sdk-android/pull/3885)
* [BUGFIX] Profiling: Fix a stale profiling status in the RUM context. See [#3927](https://github.com/DataDog/dd-sdk-android/pull/3927)
* [BUGFIX] Profiling: Fix the annotation for `ProfilingConfiguration.applyRemoteConfiguration`. See [#3959](https://github.com/DataDog/dd-sdk-android/pull/3959)
* [BUGFIX] WebView: Only advertise WebView records when Session Replay is enabled. See [#3938](https://github.com/DataDog/dd-sdk-android/pull/3938)
* [BUGFIX] Session Replay: Keep the Compose `BackgroundElement` and `TextStringSimpleElement` classes. See [#3964](https://github.com/DataDog/dd-sdk-android/pull/3964)
* [MAINTENANCE] Make the git hash computation for `BuildConfig` configuration-cache friendly. See [#3922](https://github.com/DataDog/dd-sdk-android/pull/3922)
* [MAINTENANCE] Configure the merge-back Git identity before the merge. See [#3856](https://github.com/DataDog/dd-sdk-android/pull/3856)

# 3.14.1 / 2026-09-21

* [IMPROVEMENT] Remote Configuration: Propagate `crashReportingEnabled` to the `DatadogCore` configuration. See [#3865](https://github.com/DataDog/dd-sdk-android/pull/3865)

# 3.14.0 / 2026-09-09

* [FEATURE] Partial RUM View Updates:
  - Add the `view_update` JSON schema and refactor shared view properties. See [#3287](https://github.com/DataDog/dd-sdk-android/pull/3287)
  - Add the `DiffBuilder` utility and `ViewUpdateEvent` diff computation. See [#3296](https://github.com/DataDog/dd-sdk-android/pull/3296)
  - Implement the `view_update` event pipeline. See [#3299](https://github.com/DataDog/dd-sdk-android/pull/3299)
  - Add `replay_stats`, `profiling`, `page_states`, `cls`, and `configuration` to `ViewUpdateEvent._dd`. See [#3575](https://github.com/DataDog/dd-sdk-android/pull/3575)
  - Use `AlwaysFullView` as the default `RumViewEventWriteConfig`. See [#3591](https://github.com/DataDog/dd-sdk-android/pull/3591)
  - Add periodic full-view checkpoints. See [#3677](https://github.com/DataDog/dd-sdk-android/pull/3677)
  - Complete the Partial RUM View Updates integration. See [#3809](https://github.com/DataDog/dd-sdk-android/pull/3809)
* [FEATURE] APM Client-Side Stats:
  - Add `statsComputationEnabled` to `TraceConfiguration`. See [#3490](https://github.com/DataDog/dd-sdk-android/pull/3490)
  - Add APM client-side stats models and an encoder. See [#3487](https://github.com/DataDog/dd-sdk-android/pull/3487)
  - Add the `DDSketch` implementation. See [#3509](https://github.com/DataDog/dd-sdk-android/pull/3509)
  - Create and register a stub for the client stats feature when enabled. See [#3523](https://github.com/DataDog/dd-sdk-android/pull/3523)
  - Implement client stats aggregation. See [#3529](https://github.com/DataDog/dd-sdk-android/pull/3529)
  - Integrate the client stats systems into `ClientStatsFeature`. See [#3564](https://github.com/DataDog/dd-sdk-android/pull/3564)
  - Aggregate each trace for stats as a single unit. See [#3578](https://github.com/DataDog/dd-sdk-android/pull/3578)
  - Disable server-side stats for spans processed by client-side stats. See [#3588](https://github.com/DataDog/dd-sdk-android/pull/3588)
  - Prevent client stats aggregation without tracking consent. See [#3581](https://github.com/DataDog/dd-sdk-android/pull/3581)
  - Decrease the client stats flush interval to 30 seconds. See [#3599](https://github.com/DataDog/dd-sdk-android/pull/3599)
  - Mark sampled-out network spans as droppable while preserving stats. See [#3596](https://github.com/DataDog/dd-sdk-android/pull/3596)
  - Mark client-side stats APIs with `ExperimentalTraceApi`. See [#3644](https://github.com/DataDog/dd-sdk-android/pull/3644)
  - Complete the APM Client-Side Stats integration. See [#3823](https://github.com/DataDog/dd-sdk-android/pull/3823)
* [FEATURE] Remote Configuration support:
  - Add Remote Configuration schemas. See [#3605](https://github.com/DataDog/dd-sdk-android/pull/3605)
  - Fetch and store Remote Configuration files. See [#3610](https://github.com/DataDog/dd-sdk-android/pull/3610)
  - Add an `OkHttp` cache to `RemoteConfigNetworkFetcher` for ETag-based conditional requests. See [#3617](https://github.com/DataDog/dd-sdk-android/pull/3617)
  - Refresh `RemoteConfigService` when the app enters the foreground. See [#3650](https://github.com/DataDog/dd-sdk-android/pull/3650)
  - Apply Remote Configuration to `RumConfiguration` in `Rum.enable()`. See [#3656](https://github.com/DataDog/dd-sdk-android/pull/3656)
  - Apply Remote Configuration to `SessionReplayConfiguration` in `SessionReplay.enable()`. See [#3655](https://github.com/DataDog/dd-sdk-android/pull/3655)
  - Apply Remote Configuration to `ProfilingConfiguration` in `Profiling.enable()`. See [#3657](https://github.com/DataDog/dd-sdk-android/pull/3657)
  - Add `remoteConfigurationId` to `DatadogContext` and RUM `ViewEvent`. See [#3665](https://github.com/DataDog/dd-sdk-android/pull/3665)
  - Apply Remote Configuration to the Trace module when the SDK instance is ready. See [#3663](https://github.com/DataDog/dd-sdk-android/pull/3663)
  - Update the Remote Configuration schema. See [#3686](https://github.com/DataDog/dd-sdk-android/pull/3686)
  - Complete the Remote Configuration implementation. See [#3761](https://github.com/DataDog/dd-sdk-android/pull/3761)
  - Expose `Configuration.Builder.setRemoteConfigurationId(String)` as a public API. See [#3853](https://github.com/DataDog/dd-sdk-android/pull/3853)
* [FEATURE] Configurable Flags initialization timeout. See [#3693](https://github.com/DataDog/dd-sdk-android/pull/3693)
* [BUGFIX] Harden the JVM crash exception handler. See [#3769](https://github.com/DataDog/dd-sdk-android/pull/3769)
* [BUGFIX] Allow `StrictMode` disk writes while deleting Remote Configuration files. See [#3776](https://github.com/DataDog/dd-sdk-android/pull/3776)
* [BUGFIX] Fix `DataUploadScheduler.stopScheduling()` behavior. See [#3767](https://github.com/DataDog/dd-sdk-android/pull/3767)
* [BUGFIX] Fix `ViewEventMapper` identity handling in `RumViewEventWriter`. See [#3813](https://github.com/DataDog/dd-sdk-android/pull/3813)
* [BUGFIX] Restore accessibility-change deduplication for full `ViewEvent` writes. See [#3814](https://github.com/DataDog/dd-sdk-android/pull/3814)
* [BUGFIX] Use a sleep-inclusive clock for session timeouts and inactivity. See [#3811](https://github.com/DataDog/dd-sdk-android/pull/3811)
* [BUGFIX] Preserve tracking consent in stub SDK contexts. See [#3815](https://github.com/DataDog/dd-sdk-android/pull/3815)
* [BUGFIX] Add MAUI to `RumErrorSourceType`. See [#3830](https://github.com/DataDog/dd-sdk-android/pull/3830)
* [BUGFIX] Discard ANR profiles until upload support is available. See [#3847](https://github.com/DataDog/dd-sdk-android/pull/3847)
* [BUGFIX] Use device boot time to compute Profiling duration. See [#3848](https://github.com/DataDog/dd-sdk-android/pull/3848)
* [BUGFIX] Fix OpenFeature `Value.String` serialization during evaluation context conversion. See [#3849](https://github.com/DataDog/dd-sdk-android/pull/3849)
* [IMPROVEMENT] Increase the maximum attribute count to 1,900. See [#3724](https://github.com/DataDog/dd-sdk-android/pull/3724)
* [IMPROVEMENT] Update the RUM Debug Widget legend. See [#3794](https://github.com/DataDog/dd-sdk-android/pull/3794)
* [IMPROVEMENT] Align the `timeseries` API with iOS. See [#3826](https://github.com/DataDog/dd-sdk-android/pull/3826)
* [MAINTENANCE] Bump `cronetApi` to version `143.7445.0`. See [#3793](https://github.com/DataDog/dd-sdk-android/pull/3793)

# 3.13.1 / 2026-08-27

* [BUGFIX] Make `view` required again in RUM events. See [#3783](https://github.com/DataDog/dd-sdk-android/pull/3783)

# 3.13.0 / 2026-08-26

* [FEATURE] Add widget support for `timeseries`. See [#3568](https://github.com/DataDog/dd-sdk-android/pull/3568)
* [FEATURE] Support cross-platform embedded content in Session Replay. See [#3690](https://github.com/DataDog/dd-sdk-android/pull/3690)
* [BUGFIX] Fix long task duration computation. See [#3748](https://github.com/DataDog/dd-sdk-android/pull/3748)
* [BUGFIX] Fix `ConcurrentModificationException` races across Session Replay windows. See [#3730](https://github.com/DataDog/dd-sdk-android/pull/3730)
* [BUGFIX] Restore recomposition skipping for Datadog semantics modifier. See [#3662](https://github.com/DataDog/dd-sdk-android/pull/3662)
* [BUGFIX] Guard `featureContext.clear()` call in `DatadogCore`. See [#3669](https://github.com/DataDog/dd-sdk-android/pull/3669)
* [BUGFIX] Fix dialog opening from another dialog in Session Replay. See [#3563](https://github.com/DataDog/dd-sdk-android/pull/3563)
* [BUGFIX] Session Replay: Fix resource hash cache expiration time. See [#3673](https://github.com/DataDog/dd-sdk-android/pull/3673)
* [BUGFIX] Always apply configured app launch sample rate in Profiling feature. See [#3681](https://github.com/DataDog/dd-sdk-android/pull/3681)
* [BUGFIX] Dedupe exposures by latest assignment. See [#3526](https://github.com/DataDog/dd-sdk-android/pull/3526)
* [BUGFIX] Catch `RuntimeException` in `SystemSettingsWrapper`. See [#3700](https://github.com/DataDog/dd-sdk-android/pull/3700)
* [BUGFIX] Fix deadlock/ANR in `DatadogRumMonitor.handleEvent` on JVM crash. See [#3671](https://github.com/DataDog/dd-sdk-android/pull/3671)
* [BUGFIX] Fix gesture target selection for elevated views. See [#3704](https://github.com/DataDog/dd-sdk-android/pull/3704)
* [BUGFIX] Prevent inactive views from overwriting `last_view_event`. See [#3707](https://github.com/DataDog/dd-sdk-android/pull/3707)
* [IMPROVEMENT] Prevent profiling on package versions producing empty profiles. See [#3703](https://github.com/DataDog/dd-sdk-android/pull/3703)
* [IMPROVEMENT] Support `SPLIT` resolution reason. See [#3691](https://github.com/DataDog/dd-sdk-android/pull/3691)
* [IMPROVEMENT] Mix in `DdTags` for the web view event. See [#3648](https://github.com/DataDog/dd-sdk-android/pull/3648)
* [IMPROVEMENT] Update several hardcoded data limits. See [#3616](https://github.com/DataDog/dd-sdk-android/pull/3616)
* [IMPROVEMENT] Send the serial ID on exposure events. See [#3737](https://github.com/DataDog/dd-sdk-android/pull/3737)
* [IMPROVEMENT] Replace fixed pre-launch sleep in `SessionReplayTestRule` with a poll. See [#3746](https://github.com/DataDog/dd-sdk-android/pull/3746)
* [IMPROVEMENT] Remove multi-instance support from Profiling feature. See [#3670](https://github.com/DataDog/dd-sdk-android/pull/3670)
* [IMPROVEMENT] Capture `cf-cache-status` and `x-vercel-cache` response headers by default. See [#3679](https://github.com/DataDog/dd-sdk-android/pull/3679)
* [IMPROVEMENT] Improve reading-errors telemetry for dropped events. See [#3598](https://github.com/DataDog/dd-sdk-android/pull/3598)
* [IMPROVEMENT] Add `UUID` for each Cronet call. See [#3721](https://github.com/DataDog/dd-sdk-android/pull/3721)
* [MAINTENANCE] Add `UK1` site to sample apps. See [#3654](https://github.com/DataDog/dd-sdk-android/pull/3654)
* [MAINTENANCE] Add comments to reduce confusion about double reporting. See [#3762](https://github.com/DataDog/dd-sdk-android/pull/3762)
* [MAINTENANCE] Apply dogfooding fixes. See [#3609](https://github.com/DataDog/dd-sdk-android/pull/3609)
* [MAINTENANCE] Use Gradle plugin to run detekt. See [#3629](https://github.com/DataDog/dd-sdk-android/pull/3629)
* [MAINTENANCE] Explicitly declare generated models directory using AGP API. See [#3759](https://github.com/DataDog/dd-sdk-android/pull/3759)
* [MAINTENANCE] Print AAR metadata. See [#3756](https://github.com/DataDog/dd-sdk-android/pull/3756)
* [MAINTENANCE] Migrate from KotlinX AST to Kotlin PSI model for API surface generation. See [#3764](https://github.com/DataDog/dd-sdk-android/pull/3764)
* [MAINTENANCE] Remove flaky `JointToStringVsStringBuilderPerformanceTest` test. See [#3752](https://github.com/DataDog/dd-sdk-android/pull/3752)
* [MAINTENANCE] Migrate from `buildSrc` to convention plugin. See [#3751](https://github.com/DataDog/dd-sdk-android/pull/3751)
* [MAINTENANCE] Remove unused `com.github.ben-manes.versions` plugin. See [#3755](https://github.com/DataDog/dd-sdk-android/pull/3755)
* [MAINTENANCE] Remove `Kotlin Symbol Processing` dependency from the modules where it is not needed. See [#3754](https://github.com/DataDog/dd-sdk-android/pull/3754)
* [MAINTENANCE] Migrate the test pyramid coverage to Gradle plugins. See [#3643](https://github.com/DataDog/dd-sdk-android/pull/3643)
* [MAINTENANCE] Add `ktlint` plugin to the Gradle build. See [#3649](https://github.com/DataDog/dd-sdk-android/pull/3649)
* [MAINTENANCE] Explicitly enable `Gradle Tooling API` actions parallelism. See [#3664](https://github.com/DataDog/dd-sdk-android/pull/3664)
* [MAINTENANCE] Add missing experimental `Profiling API` annotation in the Sample app. See [#3667](https://github.com/DataDog/dd-sdk-android/pull/3667)
* [MAINTENANCE] Migrate static analysis off shared template into native CI jobs. See [#3659](https://github.com/DataDog/dd-sdk-android/pull/3659)
* [MAINTENANCE] Adapt Cronet integration tests to `cronet-api` 500.0.1. See [#3680](https://github.com/DataDog/dd-sdk-android/pull/3680)
* [MAINTENANCE] Enable Gradle configuration cache (warn mode). See [#3676](https://github.com/DataDog/dd-sdk-android/pull/3676)
* [MAINTENANCE] Fix `datadog-ci` install failing. See [#3689](https://github.com/DataDog/dd-sdk-android/pull/3689)
* [MAINTENANCE] Automate attaching the `verification-metadata.xml` to GitHub release. See [#3692](https://github.com/DataDog/dd-sdk-android/pull/3692)
* [MAINTENANCE] Migrate coverage upload auth to `dd-sts`, drop `codecov`. See [#3705](https://github.com/DataDog/dd-sdk-android/pull/3705)
* [MAINTENANCE] Fix flaky `RumViewScopeTest` test. See [#3723](https://github.com/DataDog/dd-sdk-android/pull/3723)
* [MAINTENANCE] Remove `dd-` prefix from profiling quota thread pool context name. See [#3744](https://github.com/DataDog/dd-sdk-android/pull/3744)
* [MAINTENANCE] Remove ineffective commit-signing policy from `AGENTS.md`. See [#3738](https://github.com/DataDog/dd-sdk-android/pull/3738)
* [MAINTENANCE] Add allowed tools/MCP calls to the Claude config. See [#3745](https://github.com/DataDog/dd-sdk-android/pull/3745)

# 3.12.1 / 2026-07-16

* [BUGFIX] Fix R8 failures due to missing `SourceLines` annotation. See [#3642](https://github.com/DataDog/dd-sdk-android/pull/3642)

# 3.12.0 / 2026-07-15

* [FEATURE] Continuous Profiling: capture profiling sessions correlated with RUM, with app-launch, ANR and long-task triggers, cross-feature sampling, quota checks and clock-drift gating. See [#3622](https://github.com/DataDog/dd-sdk-android/pull/3622)
* [FEATURE] Add `setContinuousSampleRate` API to `ProfilingConfiguration`. See [#3276](https://github.com/DataDog/dd-sdk-android/pull/3276)
* [FEATURE] Add UK1 site. See [#3595](https://github.com/DataDog/dd-sdk-android/pull/3595)
* [FEATURE] Add wildcard host pattern matching to `WebViewTracking`. See [#3540](https://github.com/DataDog/dd-sdk-android/pull/3540)
* [FEATURE] Add wildcard host pattern matching to first-party tracing. See [#3600](https://github.com/DataDog/dd-sdk-android/pull/3600)
* [FEATURE] Heatmaps: add infrastructure, schemas, RUM and Session Replay integration behind a feature flag. See [#3566](https://github.com/DataDog/dd-sdk-android/pull/3566)
* [BUGFIX] Fix interop wireframe positioning in Compose windows. See [#3611](https://github.com/DataDog/dd-sdk-android/pull/3611)
* [BUGFIX] Fix regression of missing tinted backgrounds in Session Replay. See [#3561](https://github.com/DataDog/dd-sdk-android/pull/3561)
* [BUGFIX] Fix TTFD report during warm start after session expiration. See [#3607](https://github.com/DataDog/dd-sdk-android/pull/3607)
* [BUGFIX] Fix clock mismatch in `DefaultAppStartTimeProvider` app start time computation. See [#3587](https://github.com/DataDog/dd-sdk-android/pull/3587)
* [IMPROVEMENT] Add telemetry attributes for TTFD/TTID too large. See [#3612](https://github.com/DataDog/dd-sdk-android/pull/3612)
* [MAINTENANCE] Reduce CI pipeline time via parallelism and Gradle consolidation. See [#3559](https://github.com/DataDog/dd-sdk-android/pull/3559)
* [MAINTENANCE] Improve Gradle usage in Gitlab. See [#3583](https://github.com/DataDog/dd-sdk-android/pull/3583)
* [MAINTENANCE] Cancel stale PR pipeline runs in Gitlab. See [#3584](https://github.com/DataDog/dd-sdk-android/pull/3584)
* [MAINTENANCE] Disable auto-cancel on `develop` and feature branches. See [#3602](https://github.com/DataDog/dd-sdk-android/pull/3602)
* [MAINTENANCE] Sign the CI image. See [#3593](https://github.com/DataDog/dd-sdk-android/pull/3593)
* [MAINTENANCE] Fix R8 missing class error caused by `dd-javac-plugin` annotations. See [#3601](https://github.com/DataDog/dd-sdk-android/pull/3601)
* [MAINTENANCE] Cleanup ahead of the API 37 support. See [#3582](https://github.com/DataDog/dd-sdk-android/pull/3582)
* [MAINTENANCE] Bump `latest-api` instrumented test jobs to Android API 37. See [#3594](https://github.com/DataDog/dd-sdk-android/pull/3594)
* [MAINTENANCE] Remove default `= Time()` from `RumRawEvent` subclasses. See [#3608](https://github.com/DataDog/dd-sdk-android/pull/3608)
* [MAINTENANCE] Remove unused `BatchFileDataReader`. See [#3619](https://github.com/DataDog/dd-sdk-android/pull/3619)
* [MAINTENANCE] Remove unused `ByteArrayOutputStreamAssert`. See [#3620](https://github.com/DataDog/dd-sdk-android/pull/3620)
* [MAINTENANCE] Remove unused consts from `LogsFeature`. See [#3626](https://github.com/DataDog/dd-sdk-android/pull/3626)
* [MAINTENANCE] Remove the unused `KotlinDSLUtils` from the Gradle build. See [#3552](https://github.com/DataDog/dd-sdk-android/pull/3552)
* [MAINTENANCE] Split detekt safe calls into two files. See [#3572](https://github.com/DataDog/dd-sdk-android/pull/3572)
* [MAINTENANCE] Stabilize `MoveDataMigrationOperationTest` under high CPU usage. See [#3614](https://github.com/DataDog/dd-sdk-android/pull/3614)
* [MAINTENANCE] Fix `RumActionScopeTest` tests failing under high CPU load. See [#3604](https://github.com/DataDog/dd-sdk-android/pull/3604)
* [MAINTENANCE] Fix `FileMoverTest` flaky test. See [#3590](https://github.com/DataDog/dd-sdk-android/pull/3590)
* [MAINTENANCE] Fix the Cronet sample crashing when loading `404.png`. See [#3551](https://github.com/DataDog/dd-sdk-android/pull/3551)

# 3.11.0 / 2026-06-16

* [FEATURE] Support `addEvent` for OpenTelemetry spans (logging events). See [#3377](https://github.com/DataDog/dd-sdk-android/pull/3377)
* [FEATURE] Add cross-product sampling rebasing for RUM-to-APM correlation. See [#3402](https://github.com/DataDog/dd-sdk-android/pull/3402)
* [FEATURE] Report carrier info on Android API 24+. See [#3449](https://github.com/DataDog/dd-sdk-android/pull/3449)
* [FEATURE] Add trace sampling decision to `DatadogEventBridge`. See [#3495](https://github.com/DataDog/dd-sdk-android/pull/3495)
* [IMPROVEMENT] Preserve custom `DeterministicTraceSampler` subclasses from rebasing. See [#3455](https://github.com/DataDog/dd-sdk-android/pull/3455)
* [IMPROVEMENT] Rename `last_failure_status` to `retry_after`. See [#3459](https://github.com/DataDog/dd-sdk-android/pull/3459)
* [IMPROVEMENT] Optimize `isMainProcess` detection. See [#3489](https://github.com/DataDog/dd-sdk-android/pull/3489)
* [IMPROVEMENT] Add name support for work units in `BackPressureExecutorService#submit`. See [#3492](https://github.com/DataDog/dd-sdk-android/pull/3492)
* [IMPROVEMENT] Remove regex usage in `MemoryVitalReader`. See [#3499](https://github.com/DataDog/dd-sdk-android/pull/3499)
* [IMPROVEMENT] Read process importance early. See [#3504](https://github.com/DataDog/dd-sdk-android/pull/3504)
* [IMPROVEMENT] Enforce schema character set on `vital.name` in Operation APIs. See [#3393](https://github.com/DataDog/dd-sdk-android/pull/3393)
* [IMPROVEMENT] Route `androidNetworkInstrumentation` through `InternalLogger#logApiUsage`. See [#3516](https://github.com/DataDog/dd-sdk-android/pull/3516)
* [IMPROVEMENT] Flags: rename flag names to flag keys. See [#3527](https://github.com/DataDog/dd-sdk-android/pull/3527)
* [IMPROVEMENT] Write `CUSTOM` RUM actions immediately. See [#3525](https://github.com/DataDog/dd-sdk-android/pull/3525)
* [IMPROVEMENT] Move broadcast-receiver dispatch off the main thread to reduce ANRs. See [#3524](https://github.com/DataDog/dd-sdk-android/pull/3524)
* [IMPROVEMENT] Flags: thread `allocationKey` into `ResolutionDetails` flag metadata. See [#3534](https://github.com/DataDog/dd-sdk-android/pull/3534)
* [IMPROVEMENT] Pass `InternalLogger` through the Session Replay mappers. See [#3518](https://github.com/DataDog/dd-sdk-android/pull/3518)
* [IMPROVEMENT] Add `Context.getSystemServiceAs` extension. See [#3451](https://github.com/DataDog/dd-sdk-android/pull/3451)
* [BUGFIX] Catch exception on the battery level query. See [#3453](https://github.com/DataDog/dd-sdk-android/pull/3453)
* [BUGFIX] Catch `Throwable.loggableStackTrace()` throws. See [#3458](https://github.com/DataDog/dd-sdk-android/pull/3458)
* [BUGFIX] Ignore dropped local active span in RUM-to-APM path. See [#3406](https://github.com/DataDog/dd-sdk-android/pull/3406)
* [BUGFIX] Atomically write NDK crash logs and catch `NumberFormatException`. See [#3425](https://github.com/DataDog/dd-sdk-android/pull/3425)
* [BUGFIX] Fix tap target mis-attribution for views clipped by scrolling ancestors. See [#3473](https://github.com/DataDog/dd-sdk-android/pull/3473)
* [BUGFIX] Make file write atomic. See [#3476](https://github.com/DataDog/dd-sdk-android/pull/3476)
* [BUGFIX] Catch `IllegalArgumentException` when reading trace input stream for last fatal ANR. See [#3483](https://github.com/DataDog/dd-sdk-android/pull/3483)
* [BUGFIX] Fix `WorkDatabase` initialization crash in R8 full mode. See [#3502](https://github.com/DataDog/dd-sdk-android/pull/3502)
* [BUGFIX] Catch errors in `convertToRumViewAttributes`. See [#3497](https://github.com/DataDog/dd-sdk-android/pull/3497)
* [BUGFIX] Fix gradients not showing in Compose Session Replay. See [#3471](https://github.com/DataDog/dd-sdk-android/pull/3471)
* [BUGFIX] Fix hidden API reflection noise in Session Replay drawable mappers. See [#3539](https://github.com/DataDog/dd-sdk-android/pull/3539)
* [BUGFIX] Fix wrong API doc for text and input privacy configuration in Session Replay. See [#3520](https://github.com/DataDog/dd-sdk-android/pull/3520)
* [MAINTENANCE] `NoOpImplementation` improvements: support for nested interfaces. See [#3468](https://github.com/DataDog/dd-sdk-android/pull/3468)
* [MAINTENANCE] `NoOpImplementation` improvements: guard NoOp generation against restricted-visibility. See [#3469](https://github.com/DataDog/dd-sdk-android/pull/3469)
* [MAINTENANCE] `NoOpImplementation` improvements: add name collision detection and `customName` support. See [#3470](https://github.com/DataDog/dd-sdk-android/pull/3470)
* [MAINTENANCE] Sign automatically created commits. See [#3462](https://github.com/DataDog/dd-sdk-android/pull/3462)
* [MAINTENANCE] Bump `ktlint` and `detekt` versions. See [#3444](https://github.com/DataDog/dd-sdk-android/pull/3444)
* [MAINTENANCE] Resolve dependencies through Magic Mirror Depot in CI. See [#3452](https://github.com/DataDog/dd-sdk-android/pull/3452)
* [MAINTENANCE] Benchmarking: enable RUM for Session Replay baseline run. See [#3467](https://github.com/DataDog/dd-sdk-android/pull/3467)
* [MAINTENANCE] Add integration test for cross-product trace sampling rebasing. See [#3464](https://github.com/DataDog/dd-sdk-android/pull/3464)
* [MAINTENANCE] Benchmark: fix app crash when running baseline for the Session Replay scenario. See [#3474](https://github.com/DataDog/dd-sdk-android/pull/3474)
* [MAINTENANCE] Fix flaky `InternalApiUsageDetectorTest` due to Kotlin reserved keywords in package regex. See [#3522](https://github.com/DataDog/dd-sdk-android/pull/3522)
* [MAINTENANCE] Fix Detekt stack overflow on wildcard projections. See [#3528](https://github.com/DataDog/dd-sdk-android/pull/3528)
* [MAINTENANCE] Bump Datadog Gradle Plugin to `1.27.0`. See [#3533](https://github.com/DataDog/dd-sdk-android/pull/3533)
* [MAINTENANCE] Move `FakeSameThreadExecutorService` into core test fixtures. See [#3536](https://github.com/DataDog/dd-sdk-android/pull/3536)

# 3.10.0 / 2026-05-13

* [FEATURE] Network headers common instrumentation. See [#3338](https://github.com/DataDog/dd-sdk-android/pull/3338)
* [FEATURE] Use rebased `sessionReplaySampleRate` for deterministic Session Replay sampling. See [#3372](https://github.com/DataDog/dd-sdk-android/pull/3372)
* [BUGFIX] Fix LeakCanary for profileable builds. See [#3378](https://github.com/DataDog/dd-sdk-android/pull/3378)
* [BUGFIX] Fix evaluation intake endpoint path. See [#3414](https://github.com/DataDog/dd-sdk-android/pull/3414)
* [BUGFIX] Fix NPE when `SeekBar` thumb is `null`. See [#3419](https://github.com/DataDog/dd-sdk-android/pull/3419)
* [BUGFIX] Fix GraphQL errors extraction for streaming responses. See [#3410](https://github.com/DataDog/dd-sdk-android/pull/3410)
* [IMPROVEMENT] Expose `trace` as `api` dependency in `OkHttp` module. See [#3366](https://github.com/DataDog/dd-sdk-android/pull/3366)
* [IMPROVEMENT] Migrate `OkHttp` to new instrumentation API. See [#3180](https://github.com/DataDog/dd-sdk-android/pull/3180)
* [IMPROVEMENT] Propagate native `anonymousId` to `Webview` events. See [#3306](https://github.com/DataDog/dd-sdk-android/pull/3306)
* [IMPROVEMENT] Rename `DatadogTracingToolkit` to `_TraceInternalProxy`. See [#3350](https://github.com/DataDog/dd-sdk-android/pull/3350)
* [IMPROVEMENT] Use `SecureRandom` for Trace/Span ID generation, remove usage of `SecureRandom.getStrongInstance`. See [#3379](https://github.com/DataDog/dd-sdk-android/pull/3379)
* [IMPROVEMENT] Add `fed2` endpoint to `DatadogSite`. See [#3383](https://github.com/DataDog/dd-sdk-android/pull/3383)
* [IMPROVEMENT] Drop word feature from operations APIs. See [#3390](https://github.com/DataDog/dd-sdk-android/pull/3390)
* [IMPROVEMENT] Make sure `RumAppStartupDetector#destroy` is called on main thread. See [#3397](https://github.com/DataDog/dd-sdk-android/pull/3397)
* [IMPROVEMENT] Support legacy `OkHttp` network telemetry. See [#3399](https://github.com/DataDog/dd-sdk-android/pull/3399)
* [IMPROVEMENT] Add request to `HttpResponseInfo`. See [#3382](https://github.com/DataDog/dd-sdk-android/pull/3382)
* [IMPROVEMENT] Add telemetry to `trackResourceHeaders` instrumentation. See [#3403](https://github.com/DataDog/dd-sdk-android/pull/3403)
* [IMPROVEMENT] Log task names for the observable queue dump in case of context executor usage. See [#3412](https://github.com/DataDog/dd-sdk-android/pull/3412)
* [IMPROVEMENT] Move broadcast-receiver dispatch off the main thread to fix ANRs. See [#3420](https://github.com/DataDog/dd-sdk-android/pull/3420)
* [IMPROVEMENT] Add MAUI source. See [#3423](https://github.com/DataDog/dd-sdk-android/pull/3423)
* [IMPROVEMENT] Replace GraphQL chain wrapper with request tag. See [#3424](https://github.com/DataDog/dd-sdk-android/pull/3424)
* [IMPROVEMENT] Add integration test for `OkHttp` resource timing feature. See [#3428](https://github.com/DataDog/dd-sdk-android/pull/3428)
* [MAINTENANCE] Update dependency `org.assertj:assertj-core` to `v3.27.7`. See [#3385](https://github.com/DataDog/dd-sdk-android/pull/3385)
* [MAINTENANCE] Remove shadow reviewer workflow. See [#3384](https://github.com/DataDog/dd-sdk-android/pull/3384)
* [MAINTENANCE] Cleanup in `core` and `internal` modules. See [#3417](https://github.com/DataDog/dd-sdk-android/pull/3417)
* [MAINTENANCE] Add execution of NDK instrumented tests on CI. See [#3418](https://github.com/DataDog/dd-sdk-android/pull/3418)
* [MAINTENANCE] Don't run Java API generation task on CI for non-release builds. See [#3421](https://github.com/DataDog/dd-sdk-android/pull/3421)
* [MAINTENANCE] Sync Detekt configs with a `static-analysis` template version. See [#3439](https://github.com/DataDog/dd-sdk-android/pull/3439)
* [MAINTENANCE] Compilation fix. See [#3375](https://github.com/DataDog/dd-sdk-android/pull/3375)

# 3.9.1 / 2026-04-23

* [BUGFIX] Cache reflection lookups in `LayoutNodeUtils`. See [#3381](https://github.com/DataDog/dd-sdk-android/pull/3381)
* [IMPROVEMENT] Add `fed2` endpoint to `DatadogSite`. See [#3391](https://github.com/DataDog/dd-sdk-android/pull/3391)

# 3.9.0 / 2026-04-16

* [FEATURE] Track GraphQL errors. See [#3275](https://github.com/DataDog/dd-sdk-android/pull/3275)
* [BUGFIX] Feature Flags: Fix cold-start stale cache: `hasFlags()` now waits for persistence load. See [#3282](https://github.com/DataDog/dd-sdk-android/pull/3282)
* [BUGFIX] Fix `compose-ui` compatibility issue. See [#3303](https://github.com/DataDog/dd-sdk-android/pull/3303)
* [BUGFIX] Fix `DefaultAppStartTimeProvider` guard to handle `result` > `createTimeNs`. See [#3339](https://github.com/DataDog/dd-sdk-android/pull/3339)
* [BUGFIX] Fix `B3`/`B3multi` propagation headers being silently dropped. See [#3347](https://github.com/DataDog/dd-sdk-android/pull/3347)
* [BUGFIX] Fix memory leak in app launch. See [#3349](https://github.com/DataDog/dd-sdk-android/pull/3349)
* [IMPROVEMENT] Close flags precomputed assignments body for unsuccessful response. See [#3280](https://github.com/DataDog/dd-sdk-android/pull/3280)
* [IMPROVEMENT] Update profiling telemetry duration, add callback delay data. See [#3284](https://github.com/DataDog/dd-sdk-android/pull/3284)
* [IMPROVEMENT] Make flush accessible from `InternalProxy`. See [#3292](https://github.com/DataDog/dd-sdk-android/pull/3292)
* [IMPROVEMENT] Print error when no-op core is invoked. See [#3290](https://github.com/DataDog/dd-sdk-android/pull/3290)
* [IMPROVEMENT] Use modified request in resource headers feature. See [#3302](https://github.com/DataDog/dd-sdk-android/pull/3302)
* [IMPROVEMENT] Don't send RUM context when `sessionId` is `NULL_UUID`. See [#3304](https://github.com/DataDog/dd-sdk-android/pull/3304)
* [MAINTENANCE] Exclude test variant, test fixtures and sample apps folders from code coverage setup. See [#3281](https://github.com/DataDog/dd-sdk-android/pull/3281)
* [MAINTENANCE] Fix detekt `InvalidStringFormat` false alarms. See [#3278](https://github.com/DataDog/dd-sdk-android/pull/3278)
* [MAINTENANCE] Extract drawable key generation from `ResourcesLRUCache`. See [#3279](https://github.com/DataDog/dd-sdk-android/pull/3279)
* [MAINTENANCE] Improve `local_ci.sh`. See [#3285](https://github.com/DataDog/dd-sdk-android/pull/3285)
* [MAINTENANCE] Update RUM schema to include profiling status for RUM errors and operation step vitals. See [#3286](https://github.com/DataDog/dd-sdk-android/pull/3286)
* [MAINTENANCE] Add Detekt rule to enforce copyright headers on Kotlin source files. See [#3291](https://github.com/DataDog/dd-sdk-android/pull/3291)
* [MAINTENANCE] Refactor test `Forge` helpers. See [#3288](https://github.com/DataDog/dd-sdk-android/pull/3288)
* [MAINTENANCE] Add Datadog Test Observability for tests run on macOS runners. See [#3295](https://github.com/DataDog/dd-sdk-android/pull/3295)
* [MAINTENANCE] Local CI improvements. See [#3313](https://github.com/DataDog/dd-sdk-android/pull/3313)
* [MAINTENANCE] Make build tasks compatible with configuration cache. See [#3332](https://github.com/DataDog/dd-sdk-android/pull/3332)
* [MAINTENANCE] Update `profile-event-schema.json`. See [#3336](https://github.com/DataDog/dd-sdk-android/pull/3336)
* [MAINTENANCE] Update `gradle-dependency-license-plugin` to version 0.6.0. See [#3340](https://github.com/DataDog/dd-sdk-android/pull/3340)
* [MAINTENANCE] Minor improvements. See [#3346](https://github.com/DataDog/dd-sdk-android/pull/3346)
* [MAINTENANCE] Migrate `ProcessLifecycleMonitor` from `core` to `internal`. See [#3345](https://github.com/DataDog/dd-sdk-android/pull/3345)
* [MAINTENANCE] Add shadow reviewer workflow. See [#3344](https://github.com/DataDog/dd-sdk-android/pull/3344)
* [MAINTENANCE] Improve sample app's image libraries. See [#3353](https://github.com/DataDog/dd-sdk-android/pull/3353)
* [MAINTENANCE] Remove `kapt` by bumping Glide version. See [#3351](https://github.com/DataDog/dd-sdk-android/pull/3351)
* [MAINTENANCE] Change location of Play SDK console verification token in the published lib. See [#3368](https://github.com/DataDog/dd-sdk-android/pull/3368)

# 3.8.0 / 2026-03-18

* [FEATURE] Support interstitial Activities case for TTID reporting:
  - Add predicate to filter Activities for TTID reporting. See [#3173](https://github.com/DataDog/dd-sdk-android/pull/3173)
  - Auto-forward TTID to next activity for interstitial pattern. See [#3199](https://github.com/DataDog/dd-sdk-android/pull/3199)
* [FEATURE] Capture `OkHttp` network headers. See [#3204](https://github.com/DataDog/dd-sdk-android/pull/3204)
* [BUGFIX] Fix `RecorderWindowCallback` crash on null menu parameter. See [#3239](https://github.com/DataDog/dd-sdk-android/pull/3239)
* [BUGFIX] Use variant key instead of value in RUM feature flag tracking. See [#3245](https://github.com/DataDog/dd-sdk-android/pull/3245)
* [BUGFIX] Update Proguard rules for `GlobalDatadogTracer`. See [#3251](https://github.com/DataDog/dd-sdk-android/pull/3251)
* [BUGFIX] Fix memory corruption in NDK module. See [#3257](https://github.com/DataDog/dd-sdk-android/pull/3257)
* [BUGFIX] Fix stale state context mismatch. See [#3224](https://github.com/DataDog/dd-sdk-android/pull/3224)
* [BUGFIX] Fix duplicate spans. See [#3267](https://github.com/DataDog/dd-sdk-android/pull/3267)
* [IMPROVEMENT] Telemetry support for Cronet integration. See [#3210](https://github.com/DataDog/dd-sdk-android/pull/3210)
* [IMPROVEMENT] Remove `PII` from `WebView` event error logging. See [#3250](https://github.com/DataDog/dd-sdk-android/pull/3250)
* [IMPROVEMENT] Exempt telemetry configuration event from the session event count limit. See [#3248](https://github.com/DataDog/dd-sdk-android/pull/3248)
* [IMPROVEMENT] Propagate trace and session replay sample rates to RUM `ViewEvents`. See [#3247](https://github.com/DataDog/dd-sdk-android/pull/3247)
* [IMPROVEMENT] Reduce `.so` file size. See [#3190](https://github.com/DataDog/dd-sdk-android/pull/3190)
* [IMPROVEMENT] Implement deterministic RUM session sampling. See [#3264](https://github.com/DataDog/dd-sdk-android/pull/3264)
* [IMPROVEMENT] Downgrade `androidx-core` to `1.15.0` in order to preserve Android `compileSdk 35` compatibility. See [#3266](https://github.com/DataDog/dd-sdk-android/pull/3266)
* [IMPROVEMENT] Update profiling telemetry with more data. See [#3240](https://github.com/DataDog/dd-sdk-android/pull/3240)
* [IMPROVEMENT] Use schema defined in `rum-events-format `to generate `ProfileEvent`. See [#3268](https://github.com/DataDog/dd-sdk-android/pull/3268)
* [MAINTENANCE] Fix self-referential test assertions in serialization round-trip tests. See [#3242](https://github.com/DataDog/dd-sdk-android/pull/3242)
* [MAINTENANCE] Fix flaky `AppStartupActivityPredicateTest`. See [#3218](https://github.com/DataDog/dd-sdk-android/pull/3218)
* [MAINTENANCE] Migrate to unified `InternalLoggerUtils`. See [#3241](https://github.com/DataDog/dd-sdk-android/pull/3241)
* [MAINTENANCE] Add Claude skill: `android-sdk-event-inspection`. See [#3220](https://github.com/DataDog/dd-sdk-android/pull/3220)
* [MAINTENANCE] Add basic AI dev tooling. See [#3243](https://github.com/DataDog/dd-sdk-android/pull/3243)
* [MAINTENANCE] Add Play SDK console verification token to new modules. See [#3217](https://github.com/DataDog/dd-sdk-android/pull/3217)
* [MAINTENANCE] Only exclude files inside the repo. See [#3246](https://github.com/DataDog/dd-sdk-android/pull/3246)
* [MAINTENANCE] Remove `:tools:benchmark` module from sample app dependencies. See [#3253](https://github.com/DataDog/dd-sdk-android/pull/3253)
* [MAINTENANCE] Add Datadog code coverage upload. See [#3255](https://github.com/DataDog/dd-sdk-android/pull/3255)
* [MAINTENANCE] Add `TODO` for `getResourceName` inconsistency. See [#3252](https://github.com/DataDog/dd-sdk-android/pull/3252)
* [MAINTENANCE] Remove FQCN usage. See [#3261](https://github.com/DataDog/dd-sdk-android/pull/3261)
* [MAINTENANCE] Relax offset for floating point numbers assertions. See [#3262](https://github.com/DataDog/dd-sdk-android/pull/3262)
* [MAINTENANCE] Avoid logging test assumptions failures to stderr. See [#3263](https://github.com/DataDog/dd-sdk-android/pull/3263)
* [MAINTENANCE] Update Gradle to version `9.4.0`. See [#3258](https://github.com/DataDog/dd-sdk-android/pull/3258)
* [MAINTENANCE] Remove deprecation suppression from `Path.computeBounds` call site. See [#3265](https://github.com/DataDog/dd-sdk-android/pull/3265)

# 3.7.1 / 2026-03-05

* [BUGFIX] Deprecated classes restored to preserve backward compatibility. See [#3215](https://github.com/DataDog/dd-sdk-android/pull/3215)

# 3.7.0 / 2026-03-03

* [FEATURE] APM support for Cronet instrumentation:
  - Support for RUM <> APM integration for Cronet. See [#3136](https://github.com/DataDog/dd-sdk-android/pull/3136)
  - Support for APM instrumentation on network layer for Cronet. See [#3171](https://github.com/DataDog/dd-sdk-android/pull/3171)
* [FEATURE] Feature Flags Evaluation Logging:
  - Event Schema & Data Models. See [#3144](https://github.com/DataDog/dd-sdk-android/pull/3144)
  - Storage & Network Infrastructure. See [#3146](https://github.com/DataDog/dd-sdk-android/pull/3146)
  - Aggregation Engine & Test Utilities. See [#3145](https://github.com/DataDog/dd-sdk-android/pull/3145)
  - Integration. See [#3147](https://github.com/DataDog/dd-sdk-android/pull/3147)
  - Flag evaluation schema. See [#3166](https://github.com/DataDog/dd-sdk-android/pull/3166)
  - Evaluations subfeature. See [#3159](https://github.com/DataDog/dd-sdk-android/pull/3159)
  - Evaluation aggregation followup. See [#3178](https://github.com/DataDog/dd-sdk-android/pull/3178)
  - Use time-based periodic flush instead of cancel+reschedule. See [#3189](https://github.com/DataDog/dd-sdk-android/pull/3189)
* [BUGFIX] Fix missing feature flags in crash and ANR error events. See [#3172](https://github.com/DataDog/dd-sdk-android/pull/3172)
* [BUGFIX] Fix global attributes not copied when view stops. See [#3177](https://github.com/DataDog/dd-sdk-android/pull/3177)
* [BUGFIX] Fix evaluations feature startup deadlock. See [#3186](https://github.com/DataDog/dd-sdk-android/pull/3186)
* [BUGFIX] Fix typo in the CPU metric name of RUM Debug widget. See [#3188](https://github.com/DataDog/dd-sdk-android/pull/3188)
* [BUGFIX] Fix missing error tracking in `resolve()` API. See [#3187](https://github.com/DataDog/dd-sdk-android/pull/3187)
* [BUGFIX] Address `ConcurrentModificationException` in the RUM pipeline. See [#3196](https://github.com/DataDog/dd-sdk-android/pull/3196)
* [BUGFIX] Fix more concurrency issues. See [#3197](https://github.com/DataDog/dd-sdk-android/pull/3197)
* [IMPROVEMENT] Support custom view instrumentation types for cross-platform SDKs. See [#3167](https://github.com/DataDog/dd-sdk-android/pull/3167) 
* [IMPROVEMENT] Use read lock for `removeListener`. See [#3132](https://github.com/DataDog/dd-sdk-android/pull/3132)
* [IMPROVEMENT] Add Profiling start reason for synthetics test. See [#3160](https://github.com/DataDog/dd-sdk-android/pull/3160)
* [IMPROVEMENT] Fix `stopResourceWithError` overloads to use `getEventTime(attributes)`. See [#3155](https://github.com/DataDog/dd-sdk-android/pull/3155)
* [IMPROVEMENT] Include SDK name/version for flag config requests. See [#3162](https://github.com/DataDog/dd-sdk-android/pull/3162)
* [IMPROVEMENT] Remove `KeepAlive` event in RUM. See [#3079](https://github.com/DataDog/dd-sdk-android/pull/3079)
* [IMPROVEMENT] Improve `InsightsCollector.kt` methods signatures. See [#3207](https://github.com/DataDog/dd-sdk-android/pull/3207)
* [IMPROVEMENT] Add GraphQL errors support for cross-platform SDKs. See [#3201](https://github.com/DataDog/dd-sdk-android/pull/3201)
* [IMPROVEMENT] Lower `LayoutNodeUtils` telemetry to `warning` with call site information. See [#3208](https://github.com/DataDog/dd-sdk-android/pull/3208)
* [IMPROVEMENT] Add `totalRam`, `logicalCpuCount` and `isLowRam` to `DeviceInfo`. See [#3024](https://github.com/DataDog/dd-sdk-android/pull/3024)
* [IMPROVEMENT] Update RUM schema. See [#3193](https://github.com/DataDog/dd-sdk-android/pull/3193)
* [IMPROVEMENT] Avoid blocking context call at the Flags feature initialization. See [#3194](https://github.com/DataDog/dd-sdk-android/pull/3194)
* [IMPROVEMENT] Address a warning about `ConcurrentHashMap` parametrized with nullable value type. See [#3195](https://github.com/DataDog/dd-sdk-android/pull/3195)
* [IMPROVEMENT] Improve ANR detector runnable. See [#3192](https://github.com/DataDog/dd-sdk-android/pull/3192)
* [IMPROVEMENT] Close precomputed assignments response body. See [#3198](https://github.com/DataDog/dd-sdk-android/pull/3198)
* [MAINTENANCE] Fix NPE in `TracingInterceptor` tests. See [#3181](https://github.com/DataDog/dd-sdk-android/pull/3181)
* [MAINTENANCE] Redirect `TraceStructureWriter` default output from stderr to stdout. See [#3191](https://github.com/DataDog/dd-sdk-android/pull/3191)
* [MAINTENANCE] Fix JSON model generation task caching. See [#3179](https://github.com/DataDog/dd-sdk-android/pull/3179)
* [MAINTENANCE] Use `develop` build cache as a fallback in Gitlab CI jobs. See [#3140](https://github.com/DataDog/dd-sdk-android/pull/3140)
* [MAINTENANCE] Make `ViewLoadingTimeMetrics` tests deterministic and faster with controlled time. See [#3154](https://github.com/DataDog/dd-sdk-android/pull/3154)
* [MAINTENANCE] Configure JUnit test tasks to log `FAILED` and `STANDARD_ERROR` events. See [#3163](https://github.com/DataDog/dd-sdk-android/pull/3163)
* [MAINTENANCE] Migrate from slack-notifier v1 to v3-sdm. See [#3165](https://github.com/DataDog/dd-sdk-android/pull/3165)
* [MAINTENANCE] Update dependencies plugin to version `0.5.0`. See [#3170](https://github.com/DataDog/dd-sdk-android/pull/3170)
* [MAINTENANCE] Bump Datadog gradle plugin to `1.23.0`. See [#3176](https://github.com/DataDog/dd-sdk-android/pull/3176)
* [MAINTENANCE] Merge evaluations into develop. See [#3183](https://github.com/DataDog/dd-sdk-android/pull/3183)
* [MAINTENANCE] Add detekt-cli jar to `.gitignore`. See [#3185](https://github.com/DataDog/dd-sdk-android/pull/3185)

# 3.6.0 / 2026-01-27

* [FEATURE] New feature - Profiling. See [docs](https://docs.datadoghq.com/real_user_monitoring/correlate_with_other_telemetry/profiling/) for more details.
  - Create profiling module. See [#2893](https://github.com/DataDog/dd-sdk-android/pull/2893)
  - Integrate Perfetto `ProfilingManager` API. See [#2902](https://github.com/DataDog/dd-sdk-android/pull/2902)
  - Create Profiling Event schema. See [#2912](https://github.com/DataDog/dd-sdk-android/pull/2912)
  - Implement Profiling writer and request factory. See [#2915](https://github.com/DataDog/dd-sdk-android/pull/2915)
  - Implement Profiling Feature. See [#2918](https://github.com/DataDog/dd-sdk-android/pull/2918)
  - Send TTID event to Profiling feature to stop profiling. See [#2933](https://github.com/DataDog/dd-sdk-android/pull/2933)
  - Defer `requestProfiling` to next app launch. See [#2950](https://github.com/DataDog/dd-sdk-android/pull/2950)
  - Add file size in profiling telemetry & fix unit test. See [#2964](https://github.com/DataDog/dd-sdk-android/pull/2964)
  - Rename `ProfilingEvent` to `ProfileEvent`. See [#2969](https://github.com/DataDog/dd-sdk-android/pull/2969)
  - Add missing `ProfileEvent` tags. See [#2992](https://github.com/DataDog/dd-sdk-android/pull/2992)
  - Attach RUM information on profiling event. See [#3017](https://github.com/DataDog/dd-sdk-android/pull/3017)
  - Add profiling status in RUM vital event. See [#3021](https://github.com/DataDog/dd-sdk-android/pull/3021)
  - Handle multi SDK instance in profiling. See [#3026](https://github.com/DataDog/dd-sdk-android/pull/3026)
  - Fix RUM context bundling for `ProfileEvent`. See [#3036](https://github.com/DataDog/dd-sdk-android/pull/3036)
  - Reduce Profiling max duration to 10 seconds. See [#3040](https://github.com/DataDog/dd-sdk-android/pull/3040)
  - Add build ID in profiling event tags. See [#3046](https://github.com/DataDog/dd-sdk-android/pull/3046)
  - Add `Profiling.profileNextAppStartup` API. See [#3045](https://github.com/DataDog/dd-sdk-android/pull/3045)
  - Fix `null` build ID in profile event tags. See [#3059](https://github.com/DataDog/dd-sdk-android/pull/3059)=
  - Add `ProfilingFragment` into Sample Application. See [#3074](https://github.com/DataDog/dd-sdk-android/pull/3074)
  - Rebuild profiling request for every profiling start. See [#3076](https://github.com/DataDog/dd-sdk-android/pull/3076)
  - Initialize Profiler only once for multiple start calls. See [#3081](https://github.com/DataDog/dd-sdk-android/pull/3081)
  - Expose Profiling start/stop as public API. See [#3092](https://github.com/DataDog/dd-sdk-android/pull/3092)
  - Address concurrency and app start detection issues in Profiling. See [#3117](https://github.com/DataDog/dd-sdk-android/pull/3117)
  - Remove `profileNextAppStartup` API. See [#3121](https://github.com/DataDog/dd-sdk-android/pull/3121)
  - Add sample rate for App launch profiling. See [#3109](https://github.com/DataDog/dd-sdk-android/pull/3109)
  - Set profiling sampling rate to 15%, improve profiling logic. See [#3127](https://github.com/DataDog/dd-sdk-android/pull/3127)
  - Add `operation:launch` tag for profiling. See [#3133](https://github.com/DataDog/dd-sdk-android/pull/3133)
  - Update Profiling App launch telemetry. See [#3134](https://github.com/DataDog/dd-sdk-android/pull/3134)
  - Add experimental annotation on Profiling APIs & Bug fix. See [#3143](https://github.com/DataDog/dd-sdk-android/pull/3143)
  - Update Profiler sampling frequency to 201Hz. See [#3148](https://github.com/DataDog/dd-sdk-android/pull/3148)
  - Remove custom profiling from public API. See [#3152](https://github.com/DataDog/dd-sdk-android/pull/3152)
* [FEATURE] Flags compatibility with OpenFeature
  - Scaffold OpenFeature provider module. See [#2996](https://github.com/DataDog/dd-sdk-android/pull/2996)
  - Add OpenFeature type conversion utilities. See [#3103](https://github.com/DataDog/dd-sdk-android/pull/3103)
  - OpenFeature Provider implementation powered by Datadog Flags. See [#2998](https://github.com/DataDog/dd-sdk-android/pull/2998)
  - Add OpenFeature Flags to test app. See [#3130](https://github.com/DataDog/dd-sdk-android/pull/3130)
* [BUGFIX] Mark fatal ANR as processed before RUM events are written. See [#3129](https://github.com/DataDog/dd-sdk-android/pull/3129)
* [IMPROVEMENT] Flags: State change notification for flags client (for OpenFeature). See [#3042](https://github.com/DataDog/dd-sdk-android/pull/3042)
* [IMPROVEMENT] Flags: Resolve map of primitives. See [#3044](https://github.com/DataDog/dd-sdk-android/pull/3044)
* [IMPROVEMENT] Flags: Add support for global flags via `EvaluationContext.EMPTY`. See [#3104](https://github.com/DataDog/dd-sdk-android/pull/3104)
* [IMPROVEMENT] Flags: Add `STATIC` resolution reason. See [#3131](https://github.com/DataDog/dd-sdk-android/pull/3131)
* [IMPROVEMENT] Add `setVersion` method to the configuration. See [#3137](https://github.com/DataDog/dd-sdk-android/pull/3137)
* [MAINTENANCE] Update Kotlin AST parser dependency version. See [#3112](https://github.com/DataDog/dd-sdk-android/pull/3112)
* [MAINTENANCE] Skip profiling schema files in session replay module. See [#3119](https://github.com/DataDog/dd-sdk-android/pull/3119)
* [MAINTENANCE] Refactor publishing on CI to use a single job. See [#3122](https://github.com/DataDog/dd-sdk-android/pull/3122)
* [MAINTENANCE] Use a single gradle command for `customDetektRules`. See [#3123](https://github.com/DataDog/dd-sdk-android/pull/3123)
* [MAINTENANCE] Drop `Rum` prefix for the generated `Vital` models. See [#3125](https://github.com/DataDog/dd-sdk-android/pull/3125)
* [MAINTENANCE] Move `:tools:benchmark` tests to the correct package. See [#3150](https://github.com/DataDog/dd-sdk-android/pull/3150)
* [DOCS] Use Kotlin DSL for buildscript snippets in `README` files. See [#3138](https://github.com/DataDog/dd-sdk-android/pull/3138)

# 3.5.0 / 2026-01-08

* [FEATURE] RUM Debug Widget. See [#2943](https://github.com/DataDog/dd-sdk-android/pull/2943)
* [FEATURE] Cronet integration module and sample app support. See [#2999](https://github.com/DataDog/dd-sdk-android/pull/2999)
* [FEATURE] RUM support for Cronet. See [#3029](https://github.com/DataDog/dd-sdk-android/pull/3029)
* [FEATURE] RUM Resources instrumentation support for Cronet network library. See [#3062](https://github.com/DataDog/dd-sdk-android/pull/3062)
* [FEATURE] Add Coil3 Integration. See [#3054](https://github.com/DataDog/dd-sdk-android/pull/3054)
* [FEATURE] Support `process_uptime` attribute for telemetry debug/error events. See [#3013](https://github.com/DataDog/dd-sdk-android/pull/3013)
* [FEATURE] Introduce `vitalAppLaunchEventMapper`. See [#2987](https://github.com/DataDog/dd-sdk-android/pull/2987)
* [FEATURE] Add callback support to `setEvaluationContext` method. See [#3056](https://github.com/DataDog/dd-sdk-android/pull/3056)
* [FEATURE] `FlagsClient` changes to accommodate Flags React Native SDK sync flag evaluations. See [#3049](https://github.com/DataDog/dd-sdk-android/pull/3049)
* [FEATURE] Enable UI slow frames by default. See [#3102](https://github.com/DataDog/dd-sdk-android/pull/3102)
* [BUGFIX] Do not send TTID and TTFD vitals if they are too large. See [#3031](https://github.com/DataDog/dd-sdk-android/pull/3031)
* [BUGFIX] Fix service handling in `ddtags` of `LogEvent`. See [#3052](https://github.com/DataDog/dd-sdk-android/pull/3052)
* [BUGFIX] Fall back to `DdRumContentProvider` creation time. See [#3055](https://github.com/DataDog/dd-sdk-android/pull/3055)
* [BUGFIX] Fix Compose checkbox not sending RUM action. See [#3077](https://github.com/DataDog/dd-sdk-android/pull/3077)
* [BUGFIX] Handle ANR trace open exception. See [#3082](https://github.com/DataDog/dd-sdk-android/pull/3082)
* [BUGFIX] Fix issue with `OnWindowFocusChanged`. See [#3083](https://github.com/DataDog/dd-sdk-android/pull/3083)
* [BUGFIX] Fix: set `currentState` in a blocking call. See [#3068](https://github.com/DataDog/dd-sdk-android/pull/3068)
* [BUGFIX] Avoid querying battery during initialization. See [#3099](https://github.com/DataDog/dd-sdk-android/pull/3099)
* [IMPROVEMENT] Move RUM Debug Widget code from RUM module to a new separate module. See [#2960](https://github.com/DataDog/dd-sdk-android/pull/2960)
* [IMPROVEMENT] Refactor the configuration and integration of the RUM Debug Widget. See [#2975](https://github.com/DataDog/dd-sdk-android/pull/2975)
* [IMPROVEMENT] Add light theme colors to the RUM Debug Widget. See [#3037](https://github.com/DataDog/dd-sdk-android/pull/3037)
* [IMPROVEMENT] Put Request tag with UUID in `DatadogInterceptor`. See [#3086](https://github.com/DataDog/dd-sdk-android/pull/3086)
* [IMPROVEMENT] Add IDs to errors and long tasks. See [#3073](https://github.com/DataDog/dd-sdk-android/pull/3073)
* [IMPROVEMENT] Increase gap threshold for app launch scenario detection heuristic. See [#3105](https://github.com/DataDog/dd-sdk-android/pull/3105)
* [IMPROVEMENT] Replace System static calls with `TimeProvider`. See [#3011](https://github.com/DataDog/dd-sdk-android/pull/3011)
* [IMPROVEMENT] Add telemetry to track WebView instrumentation usage. See [#3087](https://github.com/DataDog/dd-sdk-android/pull/3087)
* [IMPROVEMENT] Handle `RumVitalAppLaunchEvent` by default. See [#3067](https://github.com/DataDog/dd-sdk-android/pull/3067)
* [IMPROVEMENT] Correct the deprecation message of `setVitalEventMapper`. See [#3100](https://github.com/DataDog/dd-sdk-android/pull/3100)
* [IMPROVEMENT] Move `HttpSpec`, `RequestInfo`/`ResponseInfo` into `internal` module. See [#3064](https://github.com/DataDog/dd-sdk-android/pull/3064)
* [IMPROVEMENT] Remove JVM assert usage. See [#3061](https://github.com/DataDog/dd-sdk-android/pull/3061)
* [IMPROVEMENT] Generate Kotlin metadata ABI and JVM bytecode versions. See [#3088](https://github.com/DataDog/dd-sdk-android/pull/3088)
* [MAINTENANCE] Fix GitLab CI Pipeline. See [#2948](https://github.com/DataDog/dd-sdk-android/pull/2948)
* [MAINTENANCE] Add tests to core RUM Debug Widget components. See [#2971](https://github.com/DataDog/dd-sdk-android/pull/2971)
* [MAINTENANCE] Update Gradle version to 8.14.3, AGP version to 8.13.2. See [#3089](https://github.com/DataDog/dd-sdk-android/pull/3089)
* [MAINTENANCE] Update Datadog Gradle Plugin version used to 1.21.0. See [#3090](https://github.com/DataDog/dd-sdk-android/pull/3090)
* [MAINTENANCE] Bump CodeQL version to 3.31.9. See [#3084](https://github.com/DataDog/dd-sdk-android/pull/3084)
* [MAINTENANCE] Add scripts to set/get Vault secrets & Migrate CI. See [#2974](https://github.com/DataDog/dd-sdk-android/pull/2974)
* [MAINTENANCE] Use Gradle lazy APIs in build script files. See [#3106](https://github.com/DataDog/dd-sdk-android/pull/3106)
* [MAINTENANCE] Remove `ApiLevelExtension`. See [#3095](https://github.com/DataDog/dd-sdk-android/pull/3095)
* [MAINTENANCE] Add `PreferTimeProvider` detekt rule. See [#3096](https://github.com/DataDog/dd-sdk-android/pull/3096)
* [MAINTENANCE] Remove unused `FileOrchestrator.getRootDirName` API. See [#3108](https://github.com/DataDog/dd-sdk-android/pull/3108)
* [MAINTENANCE] Refactoring of RUM schema cloning and parser generation tasks. See [#3094](https://github.com/DataDog/dd-sdk-android/pull/3094)
* [MAINTENANCE] Update command line tools version. See [#3078](https://github.com/DataDog/dd-sdk-android/pull/3078)
* [MAINTENANCE] Remove consumer ProGuard rules definition from buildscript of `dd-sdk-android-trace-internal`. See [#3091](https://github.com/DataDog/dd-sdk-android/pull/3091)

# 3.4.0 / 2025-12-11

* [FEATURE] State change notification for flags client. See [#3025](https://github.com/DataDog/dd-sdk-android/pull/3025)
* [BUGFIX] Fix crash in `KronosTimeProvider`. See [#3014](https://github.com/DataDog/dd-sdk-android/pull/3014)
* [BUGFIX] Fix RUM resource duration breakdown. See [#3010](https://github.com/DataDog/dd-sdk-android/pull/3010)
* [BUGFIX] Handle potential `StackOverflowError`. See [#2990](https://github.com/DataDog/dd-sdk-android/pull/2990)
* [IMPROVEMENT] Send text truncation mode in Session Replay. See [#2978](https://github.com/DataDog/dd-sdk-android/pull/2978)
* [IMPROVEMENT] Support svgs with `navigation3`. See [#3027](https://github.com/DataDog/dd-sdk-android/pull/3027)
* [IMPROVEMENT] Support content scaling in Jetpack Compose. See [#3035](https://github.com/DataDog/dd-sdk-android/pull/3035)
* [IMPROVEMENT] Support non-ASCII GraphQL headers. See [#3041](https://github.com/DataDog/dd-sdk-android/pull/3041)
* [IMPROVEMENT] Add service name to `ddtags` of `LogEvent`. See [#3006](https://github.com/DataDog/dd-sdk-android/pull/3006)
* [IMPROVEMENT] Add `versionCode` and `buildId` in more places. See [#3007](https://github.com/DataDog/dd-sdk-android/pull/3007)
* [IMPROVEMENT] Add `anonymousId` to the empty `UserInfo` object check. See [#3012](https://github.com/DataDog/dd-sdk-android/pull/3012)
* [IMPROVEMENT] Override Metrics telemetry sample rate. See [#3022](https://github.com/DataDog/dd-sdk-android/pull/3022)
* [IMPROVEMENT] Stop using process importance when distinguishing between cold and warm launches. See [#3030](https://github.com/DataDog/dd-sdk-android/pull/3030)
* [MAINTENANCE] Merge `release/3.3.0` into `develop`. See [#3016](https://github.com/DataDog/dd-sdk-android/pull/3016)
* [MAINTENANCE] Remove `resolveMeta` & `resolveMetrics` methods in tests. See [#3005](https://github.com/DataDog/dd-sdk-android/pull/3005)
* [MAINTENANCE] Revive Session Replay instrumentation tests. See [#2965](https://github.com/DataDog/dd-sdk-android/pull/2965)
* [MAINTENANCE] Next dev iteration. See [#3009](https://github.com/DataDog/dd-sdk-android/pull/3009)

# 3.3.0 / 2025-11-18

* [FEATURE] Feature flags. See [#2982](https://github.com/DataDog/dd-sdk-android/pull/2982) and [#2879](https://github.com/DataDog/dd-sdk-android/pull/2879) 
* [FEATURE] Feature flags: Apply readme suggestions. See [#2988](https://github.com/DataDog/dd-sdk-android/pull/2988)
* [FEATURE] Feature flags: Fix detekt violations in the flags module. See [#2994](https://github.com/DataDog/dd-sdk-android/pull/2994)
* [FEATURE] Feature flags context management. See [#2886](https://github.com/DataDog/dd-sdk-android/pull/2886)
* [FEATURE] Feature flags: Send exposures as batches. See [#2895](https://github.com/DataDog/dd-sdk-android/pull/2895)
* [FEATURE] Feature flags: Add a persistence layer. See [#2898](https://github.com/DataDog/dd-sdk-android/pull/2898)
* [FEATURE] Feature flags: `DatadogSite` extension for Flags endpoint. See [#2922](https://github.com/DataDog/dd-sdk-android/pull/2922)
* [FEATURE] Feature flags: `Flags.enable` and `FlagsClient` APIs. See [#2900](https://github.com/DataDog/dd-sdk-android/pull/2900)
* [FEATURE] Feature flags: Support custom endpoints for exposures. See [#2942](https://github.com/DataDog/dd-sdk-android/pull/2942)
* [FEATURE] Feature flags: Custom flagging endpoint and assignment download refactoring. See [#2917](https://github.com/DataDog/dd-sdk-android/pull/2917)
* [FEATURE] Feature flags: RUM Evaluation Tracking. See [#2926](https://github.com/DataDog/dd-sdk-android/pull/2926)
* [FEATURE] Feature flags: Add `CountDownLatch` to `FlagsRepository`. See [#2947](https://github.com/DataDog/dd-sdk-android/pull/2947)
* [FEATURE] Feature flags: Add telemetry for critical paths. See [#2952](https://github.com/DataDog/dd-sdk-android/pull/2952)
* [FEATURE] Feature flags: Generic resolve method. See [#2923](https://github.com/DataDog/dd-sdk-android/pull/2923)
* [FEATURE] Feature flags: Generate `ExposureEvent` from schema. See [#2957](https://github.com/DataDog/dd-sdk-android/pull/2957)
* [FEATURE] Feature flags: Remove redundant `featureflags` subpackage. See [#2966](https://github.com/DataDog/dd-sdk-android/pull/2966)
* [FEATURE] Feature flags: Support for `PROVIDER_NOT_READY` state. See [#2967](https://github.com/DataDog/dd-sdk-android/pull/2967)
* [FEATURE] Feature flags: Graceful mode and error logging policies. See [#2963](https://github.com/DataDog/dd-sdk-android/pull/2963)
* [FEATURE] Feature flags: Update documentation. See [#2955](https://github.com/DataDog/dd-sdk-android/pull/2955)
* [FEATURE] Feature flags: Allow blank targeting keys. See [#2981](https://github.com/DataDog/dd-sdk-android/pull/2981)
* [BUGFIX] Fix GraphQL operation type header. See [#2956](https://github.com/DataDog/dd-sdk-android/pull/2956)
* [BUGFIX] Fix synthetic ids logging in `RumViewScope`. See [#2958](https://github.com/DataDog/dd-sdk-android/pull/2958)
* [BUGFIX] Fix `RumWindowCallbacksRegistry` for multiple SDK instances. See [#3003](https://github.com/DataDog/dd-sdk-android/pull/3003)
* [BUGFIX] Fix vital events duplication in Feature Operations. See [#2977](https://github.com/DataDog/dd-sdk-android/pull/2977)
* [IMPROVEMENT] Support sending anonymous user ids in logs. See [#2945](https://github.com/DataDog/dd-sdk-android/pull/2945)
* [IMPROVEMENT] Feature flags: Fix and improve tests, context management. See [#2896](https://github.com/DataDog/dd-sdk-android/pull/2896)
* [IMPROVEMENT] Refactor `FlagsProvider` and `FlagsClient` into one. See [#2899](https://github.com/DataDog/dd-sdk-android/pull/2899)
* [IMPROVEMENT] Support long task reporting for multiple SDK instances. See [#2934](https://github.com/DataDog/dd-sdk-android/pull/2934)
* [IMPROVEMENT] `MIGRATION.MD` update for missing SDK v3 changes. See [#2936](https://github.com/DataDog/dd-sdk-android/pull/2936)
* [IMPROVEMENT] Update RUM Schema to include app launch vitals. See [#2937](https://github.com/DataDog/dd-sdk-android/pull/2937)
* [IMPROVEMENT] Trace: Handle OTEL reserved attributes when using `AttributeKeys`. See [#2946](https://github.com/DataDog/dd-sdk-android/pull/2946)
* [IMPROVEMENT] Use stub `Executor` for `WorkerParameters` forgery factory. See [#2949](https://github.com/DataDog/dd-sdk-android/pull/2949)
* [IMPROVEMENT] Do not create a new session for TTID. See [#2954](https://github.com/DataDog/dd-sdk-android/pull/2954)
* [IMPROVEMENT] Add support of `oneOf(primitive|object)` in the json parser generator. See [#2972](https://github.com/DataDog/dd-sdk-android/pull/2972)
* [IMPROVEMENT] Pass synthetic ids to RUM earlier in benchmark app. See [#2959](https://github.com/DataDog/dd-sdk-android/pull/2959)
* [IMPROVEMENT] Update RUM schema. See [#2976](https://github.com/DataDog/dd-sdk-android/pull/2976)
* [IMPROVEMENT] Updating `MIGRATION.MD` with the default sampling rate. See [#2995](https://github.com/DataDog/dd-sdk-android/pull/2995)
* [IMPROVEMENT] Add internal `disableJankStats` config option. See [#3000](https://github.com/DataDog/dd-sdk-android/pull/3000)
* [MAINTENANCE] Provide SDK commit SHA1 to the Shopist App. See [#2993](https://github.com/DataDog/dd-sdk-android/pull/2993)
* [MAINTENANCE] Fix detekt issues. See [#2885](https://github.com/DataDog/dd-sdk-android/pull/2885)
* [MAINTENANCE] Remove unused `isConstantClass` variable. See [#2984](https://github.com/DataDog/dd-sdk-android/pull/2984)

# 3.2.0 / 2025-10-13

* [FEATURE] Support Apollo GraphQL. See [#2845](https://github.com/DataDog/dd-sdk-android/pull/2845)
* [FEATURE] Trace: Account ID and User ID propagation support via `baggage` header. See [#2911](https://github.com/DataDog/dd-sdk-android/pull/2911)
* [FEATURE] TTID (Time To Initial Display) reporting support. See [#2921](https://github.com/DataDog/dd-sdk-android/pull/2921)
* [BUGFIX] Fix tags which were missing in Vital event reported for Feature Operations. See [#2928](https://github.com/DataDog/dd-sdk-android/pull/2928)
* [BUGFIX] Fix RUM `sessionId` which was missing for automatic HTTP tracing via `baggage` header. See [#2904](https://github.com/DataDog/dd-sdk-android/pull/2904)
* [IMPROVEMENT] Move session properties to `ddtags` over query parameters. See [#2866](https://github.com/DataDog/dd-sdk-android/pull/2866)
* [IMPROVEMENT] Trace: Support `baggage` header updates. See [#2881](https://github.com/DataDog/dd-sdk-android/pull/2881)
* [IMPROVEMENT] Mute some Compose Reflection telemetry errors in Session Replay. See [#2901](https://github.com/DataDog/dd-sdk-android/pull/2901)
* [IMPROVEMENT] RUM: Set initialized flag to false when stop `RumFeature`. See [#2903](https://github.com/DataDog/dd-sdk-android/pull/2903)
* [IMPROVEMENT] RUM: Update doc of `addViewLoadingTime`. See [#2909](https://github.com/DataDog/dd-sdk-android/pull/2909)
* [IMPROVEMENT] Minor code improvements. See [#2913](https://github.com/DataDog/dd-sdk-android/pull/2913)
* [IMPROVEMENT] Session Replay: Extend resource handling to support multiple MIME types. See [#2914](https://github.com/DataDog/dd-sdk-android/pull/2914)
* [MAINTENANCE] Add `libs.versions.toml` in `GenerateTransitiveDependenciesTask` as input. See [#2905](https://github.com/DataDog/dd-sdk-android/pull/2905)
* [MAINTENANCE] Move `TimeProvider` into `dd-sdk-android-internal`. See [#2906](https://github.com/DataDog/dd-sdk-android/pull/2906)
* [MAINTENANCE] Bump `dd-trace-java` version to `1.54.0`. See [#2916](https://github.com/DataDog/dd-sdk-android/pull/2916)
* [MAINTENANCE] Enhancing check last release script. See [#2927](https://github.com/DataDog/dd-sdk-android/pull/2927)

# 3.1.0 / 2025-09-18

* [FEATURE] RUM: Feature Operations public API. See [#2814](https://github.com/DataDog/dd-sdk-android/pull/2814)
* [FEATURE] RUM: Feature Operations DTO schema integration. See [#2816](https://github.com/DataDog/dd-sdk-android/pull/2816)
* [FEATURE] RUM: Feature Operations user debug logs support. See [#2819](https://github.com/DataDog/dd-sdk-android/pull/2819)
* [FEATURE] RUM: Feature Operations usage telemetry support. See [#2818](https://github.com/DataDog/dd-sdk-android/pull/2818)
* [FEATURE] RUM: Feature Operations parameters validation support. See [#2835](https://github.com/DataDog/dd-sdk-android/pull/2835)
* [FEATURE] RUM: Feature Operations background processing support. See [#2887](https://github.com/DataDog/dd-sdk-android/pull/2887)
* [FEATURE] RUM: Feature Operations synthetics attribute support. See [#2888](https://github.com/DataDog/dd-sdk-android/pull/2888)
* [IMPROVEMENT] RUM: Feature Operations Fix RumVitalEvent serialization logic. See [#2828](https://github.com/DataDog/dd-sdk-android/pull/2828)
* [IMPROVEMENT] Refactor the vitals screen in the sample application. See [#2820](https://github.com/DataDog/dd-sdk-android/pull/2820)
* [IMPROVEMENT] Add feature operation block to the `VitalsFragment`. See [#2821](https://github.com/DataDog/dd-sdk-android/pull/2821)
* [IMPROVEMENT] RUM: Replace `RumVitalEvent` with `VitalEvent`. See [#2831](https://github.com/DataDog/dd-sdk-android/pull/2831)
* [IMPROVEMENT] RUM: Fix the feature context in the telemetry. See [#2857](https://github.com/DataDog/dd-sdk-android/pull/2857)
* [IMPROVEMENT] Use single source of truth for `os` and `device` properties definitions for `Logs` and `Traces`. See [#2859](https://github.com/DataDog/dd-sdk-android/pull/2859)
* [IMPROVEMENT] Safe serialization of `account.extraInfo`. See [#2862](https://github.com/DataDog/dd-sdk-android/pull/2862)
* [IMPROVEMENT] Update MIGRATION.MD. See [#2858](https://github.com/DataDog/dd-sdk-android/pull/2858)
* [IMPROVEMENT] Fix for `VitalEvent` date. See [#2875](https://github.com/DataDog/dd-sdk-android/pull/2875)
* [IMPROVEMENT] Make `AndroidMDrawableToColorMapper` and `AndroidQDrawableToColorMapper` internal. See [#2873](https://github.com/DataDog/dd-sdk-android/pull/2873)
* [IMPROVEMENT] Trace: Add `@JvmStatic` to kotlin objects for cleaner interop with Java language. See [#2876](https://github.com/DataDog/dd-sdk-android/pull/2876)
* [IMPROVEMENT] RUM: Check for result of `activity.intent`. See [#2877](https://github.com/DataDog/dd-sdk-android/pull/2877)
* [IMPROVEMENT] Add documentation to the public API members where missing. See [#2880](https://github.com/DataDog/dd-sdk-android/pull/2880)
* [MAINTENANCE] Change the order of executors shutdown in `drainAndShutdownExecutors` to fix flaky integration tests. See [#2884](https://github.com/DataDog/dd-sdk-android/pull/2884)
* [MAINTENANCE] Bump `dd-trace-java` version to `1.53.0`. See [#2860](https://github.com/DataDog/dd-sdk-android/pull/2860)
* [MAINTENANCE] Split detekt custom rules to handle code point limit. See [#2863](https://github.com/DataDog/dd-sdk-android/pull/2863)
* [MAINTENANCE] Update Node version. See [#2864](https://github.com/DataDog/dd-sdk-android/pull/2864)
* [MAINTENANCE] Fix link to `CONTRIBUTING` doc from PR template. See [#2869](https://github.com/DataDog/dd-sdk-android/pull/2869)
* [MAINTENANCE] Update `CONTRIBUTING` doc with new modules. See [#2870](https://github.com/DataDog/dd-sdk-android/pull/2870)
* [MAINTENANCE] Bump language and API versions to 1.8. See [#2865](https://github.com/DataDog/dd-sdk-android/pull/2865)

# 3.0.0 / 2025-09-04

This is the first official production version of SDK v3 containing the new architecture for tracing feature. See the [migration guide](https://github.com/DataDog/dd-sdk-android/blob/develop/MIGRATION.MD) for details.

* [FEATURE] RUM: Create view attributes update methods. See [#2655](https://github.com/DataDog/dd-sdk-android/pull/2655)
* [IMPROVEMENT] Trace: Using `100%` instead of `20%` for the default network tracing sampling rate. Using `SAMPLED` instead of `ALL` as the default `TraceContextInjection` strategy. See [#2542](https://github.com/DataDog/dd-sdk-android/pull/2542)
* [IMPROVEMENT] Trace: Using session consistent trace sampling. See [#2544](https://github.com/DataDog/dd-sdk-android/pull/2544)
* [IMPROVEMENT] Core: Resolve batch file only during the actual write call. See [#2619](https://github.com/DataDog/dd-sdk-android/pull/2619)
* [IMPROVEMENT] Remove `forceNewBatch` API. See [#2621](https://github.com/DataDog/dd-sdk-android/pull/2621)
* [IMPROVEMENT] Core: Resolve file orchestrator for write operation from `DatadogContext`. See [#2624](https://github.com/DataDog/dd-sdk-android/pull/2624)
* [IMPROVEMENT] Introduce event processing thread. See [#2631](https://github.com/DataDog/dd-sdk-android/pull/2631)
* [IMPROVEMENT] Core: Push context changes from public API to the context thread. See [#2635](https://github.com/DataDog/dd-sdk-android/pull/2635)
* [IMPROVEMENT] Core: Make `getDatadogContext` read on the context thread. See [#2645](https://github.com/DataDog/dd-sdk-android/pull/2645)
* [IMPROVEMENT] RUM: Update RUM feature context only after event processing completion. See [#2650](https://github.com/DataDog/dd-sdk-android/pull/2650)
* [IMPROVEMENT] RUM: Align attribute propagation mechanism. See [#2654](https://github.com/DataDog/dd-sdk-android/pull/2654)
* [IMPROVEMENT] Trace: Perform lazy capture of `DatadogContext` at the span creation. See [#2662](https://github.com/DataDog/dd-sdk-android/pull/2662)
* [IMPROVEMENT] Trace: Remove deprecated `DatadogInterceptor` constructors. See [#2665](https://github.com/DataDog/dd-sdk-android/pull/2665)
* [IMPROVEMENT] Read RUM context in Session Replay in non-blocking manner. See [#2666](https://github.com/DataDog/dd-sdk-android/pull/2666)
* [IMPROVEMENT] RUM: Propagate `has_replay` flag to `RumContext` object. See [#2668](https://github.com/DataDog/dd-sdk-android/pull/2668)
* [IMPROVEMENT] RUM: Remove deprecated `startResource`. See [#2671](https://github.com/DataDog/dd-sdk-android/pull/2671)
* [IMPROVEMENT] RUM: Remove deprecated `userInfo` methods. See [#2672](https://github.com/DataDog/dd-sdk-android/pull/2672)
* [IMPROVEMENT] Custom endpoint URL are taken as is. See [#2685](https://github.com/DataDog/dd-sdk-android/pull/2685)
* [IMPROVEMENT] Logs: Don't send fatal errors to Logs, only send them to RUM. See [#2675](https://github.com/DataDog/dd-sdk-android/pull/2675)
* [IMPROVEMENT] Process feature context on the context thread. See [#2704](https://github.com/DataDog/dd-sdk-android/pull/2704)
* [IMPROVEMENT] Read feature context only when explicitly requested by the caller. See [#2716](https://github.com/DataDog/dd-sdk-android/pull/2716)
* [IMPROVEMENT] Avoid polling for `RumContext` in `VitalReaderRunnable`. See [#2728](https://github.com/DataDog/dd-sdk-android/pull/2728)
* [IMPROVEMENT] Remove feature name argument from APIs to set/remove feature context update listener. See [#2729](https://github.com/DataDog/dd-sdk-android/pull/2729)
* [IMPROVEMENT] Core: Mark `CoreFeature` properties used to create `DatadogContext` as volatile. See [#2738](https://github.com/DataDog/dd-sdk-android/pull/2738)
* [IMPROVEMENT] Core: Handle the case when `DatadogContext` is requested when SDK is getting deinitialized. See [#2740](https://github.com/DataDog/dd-sdk-android/pull/2740)
* [IMPROVEMENT] Core: Monitor backpressure of context executor. See [#2745](https://github.com/DataDog/dd-sdk-android/pull/2745)
* [IMPROVEMENT] Core: Remove default value for the `addAccountExtraInfo` call. See [#2759](https://github.com/DataDog/dd-sdk-android/pull/2759)
* [IMPROVEMENT] RUM: Make attributes argument optional in the event-related methods of RUM monitor. See [#2760](https://github.com/DataDog/dd-sdk-android/pull/2760)
* [IMPROVEMENT] Trace: Remove OpenTracing dependencies . See [#2783](https://github.com/DataDog/dd-sdk-android/pull/2783)
* [IMPROVEMENT] Trace: Update OpenTelemetry version. See [#2786](https://github.com/DataDog/dd-sdk-android/pull/2786)
* [IMPROVEMENT] Trace: Isolate implementation layer from integration modules. See [#2773](https://github.com/DataDog/dd-sdk-android/pull/2773)
* [IMPROVEMENT] Properties referencing support. See [#2793](https://github.com/DataDog/dd-sdk-android/pull/2793)
* [IMPROVEMENT] Use common-schema for common object generation. See [#2794](https://github.com/DataDog/dd-sdk-android/pull/2794)
* [IMPROVEMENT] Move session properties to `ddtags` over query parameters. See [#2812](https://github.com/DataDog/dd-sdk-android/pull/2812)
* [IMPROVEMENT] Trace: `TracingInterceptor` migration from OpenTracing to internal implementation. See [#2708](https://github.com/DataDog/dd-sdk-android/pull/2708)
* [IMPROVEMENT] Update Session Replay batch max age to 5h. See [#2842](https://github.com/DataDog/dd-sdk-android/pull/2842)
* [IMPROVEMENT] Core: Fix `clearUserInfo` API by adapting it to the context queue. See [#2847](https://github.com/DataDog/dd-sdk-android/pull/2847)
* [MAINTENANCE] Fix flaky `DatadogRumMonitor` tests. See [#2663](https://github.com/DataDog/dd-sdk-android/pull/2663)
* [MAINTENANCE] Minor cleanup. See [#2669](https://github.com/DataDog/dd-sdk-android/pull/2669)
* [MAINTENANCE] Update sample to use non-null user id. See [#2682](https://github.com/DataDog/dd-sdk-android/pull/2682)
* [MAINTENANCE] Bump Kotlin version used to `2.0.21`. See [#2766](https://github.com/DataDog/dd-sdk-android/pull/2766)
* [MAINTENANCE] Bump `minSdk` version to 23. See [#2844](https://github.com/DataDog/dd-sdk-android/pull/2844)

# 2.26.2 / 2025-10-09

* [IMPROVEMENT] Extend resource handling to support multiple MIME types in RN. See [#2914](https://github.com/DataDog/dd-sdk-android/pull/2914)

# 2.26.1 / 2025-09-11

* [BUGFIX] RUM: Move session properties to `ddtags` over query parameters. See [#2812](https://github.com/DataDog/dd-sdk-android/pull/2812)

# 2.26.0 / 2025-08-27

* [FEATURE] RUM: Add battery and display attributes. See [#2815](https://github.com/DataDog/dd-sdk-android/pull/2815)
* [FEATURE] RUM: Implement `Navigation 3` view tracking side effect. See [#2830](https://github.com/DataDog/dd-sdk-android/pull/2830)
* [FEATURE] RUM: Make `Navigation 3` tracking listen to lifecycle. See [#2832](https://github.com/DataDog/dd-sdk-android/pull/2832)
* [IMPROVEMENT] Session Replay: `DrawableUtils` performance improvement. See [#2808](https://github.com/DataDog/dd-sdk-android/pull/2808)
* [IMPROVEMENT] RUM: Make accessibility send only mutations. See [#2806](https://github.com/DataDog/dd-sdk-android/pull/2806)
* [IMPROVEMENT] RUM: Create `Navigation 3` demo screen in sample app. See [#2825](https://github.com/DataDog/dd-sdk-android/pull/2825)
* [IMPROVEMENT] Move `OkHttp` client initialization to background thread. See [#2829](https://github.com/DataDog/dd-sdk-android/pull/2829)
* [MAINTENANCE] Add Github action to close stale issues. See [#2826](https://github.com/DataDog/dd-sdk-android/pull/2826)
* [MAINTENANCE] Add a schedule for the stale issues Github action. See [#2827](https://github.com/DataDog/dd-sdk-android/pull/2827)
* [MAINTENANCE] Remove outdated experimental annotations. See [#2833](https://github.com/DataDog/dd-sdk-android/pull/2833)
* [MAINTENANCE] Remove generation of models from internal schemas for RUM. See [#2834](https://github.com/DataDog/dd-sdk-android/pull/2834)
* [MAINTENANCE] Some additional accessibility test coverage. See [#2823](https://github.com/DataDog/dd-sdk-android/pull/2823)

# 2.25.0 / 2025-07-28

* [FEATURE] RUM: Collect `Locale` attributes. See [#2797](https://github.com/DataDog/dd-sdk-android/pull/2797)
* [FEATURE] RUM: Add accessibility attributes. See [#2787](https://github.com/DataDog/dd-sdk-android/pull/2787)
* [BUGFIX] Fix `WindowCallbackWrapper` NPE. See [#2800](https://github.com/DataDog/dd-sdk-android/pull/2800)
* [MAINTENANCE] Fix release checking script. See [#2799](https://github.com/DataDog/dd-sdk-android/pull/2799)
* [MAINTENANCE] Next dev iteration. See [#2789](https://github.com/DataDog/dd-sdk-android/pull/2789)
* [MAINTENANCE] Merge `release/2.24.0` branch into `develop` branch. See [#2792](https://github.com/DataDog/dd-sdk-android/pull/2792)
* [MAINTENANCE] Update RUM schema. See [#2795](https://github.com/DataDog/dd-sdk-android/pull/2795)

# 2.24.0 / 2025-07-16

* [FEATURE] Add Clear User Info API. See [#2768](https://github.com/DataDog/dd-sdk-android/pull/2768)
* [BUGFIX] Shallow copy node wireframes before iterating in `NodeFlattener`. See [#2736](https://github.com/DataDog/dd-sdk-android/pull/2736)
* [BUGFIX] Fix Session Replay NPE when getting `TextView` padding. See [#2784](https://github.com/DataDog/dd-sdk-android/pull/2784)
* [IMPROVEMENT] Stop posting recorded data item from main thread. See [#2763](https://github.com/DataDog/dd-sdk-android/pull/2763)
* [IMPROVEMENT] Stop telemetry for Compose `CheckBox` and `RadioButton`. See [#2775](https://github.com/DataDog/dd-sdk-android/pull/2775)
* [IMPROVEMENT] Introduce `_RumInternalProxy.setRumSessionTypeOverride`. See [#2776](https://github.com/DataDog/dd-sdk-android/pull/2776)
* [IMPROVEMENT] Add `updateExternalRefreshRate` to internal RUM API. See [#2772](https://github.com/DataDog/dd-sdk-android/pull/2772)
* [MAINTENANCE] Next dev iteration. See [#2752](https://github.com/DataDog/dd-sdk-android/pull/2752)
* [MAINTENANCE] Merge `release/2.23.0` branch into `develop` branch. See [#2755](https://github.com/DataDog/dd-sdk-android/pull/2755)
* [MAINTENANCE] Remove non-existent Gitlab file reference. See [#2753](https://github.com/DataDog/dd-sdk-android/pull/2753)
* [MAINTENANCE] Remove workaround when checking `dd-sdk-android-benchmark-internal` is published. See [#2758](https://github.com/DataDog/dd-sdk-android/pull/2758)
* [MAINTENANCE] Add `DDOCTOSTS_ID_TOKEN` to `dogfood-app` and `dogfood-demo`. See [#2757](https://github.com/DataDog/dd-sdk-android/pull/2757)
* [MAINTENANCE] Update `CONTRIBUTING` doc with missing modules. See [#2762](https://github.com/DataDog/dd-sdk-android/pull/2762)
* [MAINTENANCE] Update base Docker image to `Jammy`. See [#2761](https://github.com/DataDog/dd-sdk-android/pull/2761)
* [MAINTENANCE] Update docker image used in `ci-image` job. See [#2764](https://github.com/DataDog/dd-sdk-android/pull/2764)
* [MAINTENANCE] Use Datadog Gradle Plugin version 1.18.0. See [#2769](https://github.com/DataDog/dd-sdk-android/pull/2769)
* [MAINTENANCE] Migrate publishing from OSSRH to Central Publisher portal. See [#2770](https://github.com/DataDog/dd-sdk-android/pull/2770)
* [MAINTENANCE] Close Sonatype staging repo after publishing. See [#2774](https://github.com/DataDog/dd-sdk-android/pull/2774)
* [MAINTENANCE] Run unit tests from samples folder and for `tools:benchmark` module. See [#2777](https://github.com/DataDog/dd-sdk-android/pull/2777)
* [MAINTENANCE] Update `gradle-dependency-license` plugin to version 0.4.0. See [#2788](https://github.com/DataDog/dd-sdk-android/pull/2788)

# 2.23.0 / 2025-06-23

* [FEATURE] Global: Add public APIs for set account information. See [#2694](https://github.com/DataDog/dd-sdk-android/pull/2694)
* [FEATURE] Global: Add `AccountInfo` data class and provider. See [#2696](https://github.com/DataDog/dd-sdk-android/pull/2696)
* [FEATURE] Global: Add `AccountInfo` into `CoreFeature` and `DatadogContext`. See [#2702](https://github.com/DataDog/dd-sdk-android/pull/2702)
* [FEATURE] RUM: Add account information into RUM events. See [#2706](https://github.com/DataDog/dd-sdk-android/pull/2706)
* [FEATURE] Logs: Add Account Information in Logs. See [#2710](https://github.com/DataDog/dd-sdk-android/pull/2710)
* [FEATURE] Traces: Add account information in Trace. See [#2709](https://github.com/DataDog/dd-sdk-android/pull/2709)
* [FEATURE] Global: Add `AP2` datacenter support. See [#2734](https://github.com/DataDog/dd-sdk-android/pull/2734)
* [BUGFIX] RUM: Report resource with size 0. See [#2688](https://github.com/DataDog/dd-sdk-android/pull/2688)
* [BUGFIX] Session Replay: Fix `NullPointerException` in `isOnSecondaryDisplay` method. See [#2701](https://github.com/DataDog/dd-sdk-android/pull/2701)
* [BUGFIX] Session Replay: Defer drawable copy to work thread in Session Replay. See [#2723](https://github.com/DataDog/dd-sdk-android/pull/2723)
* [BUGFIX] RUM: Create a new `RumViewScope` when the session is renewed. See [#2699](https://github.com/DataDog/dd-sdk-android/pull/2699)
* [BUGFIX] RUM: Fix effective sample rate calculation for `SessionEndedMetricDispatcher`. See [#2744](https://github.com/DataDog/dd-sdk-android/pull/2744)
* [IMPROVEMENT] RUM: Allow 24h batch backlog for RUM. See [#2690](https://github.com/DataDog/dd-sdk-android/pull/2690)
* [IMPROVEMENT] RumAuto scenario for Android Benchmark app. See [#2689](https://github.com/DataDog/dd-sdk-android/pull/2689)
* [IMPROVEMENT] Fix Proguard rules for Method Called Metrics. See [#2691](https://github.com/DataDog/dd-sdk-android/pull/2691)
* [IMPROVEMENT] RUM: Enhancement of Compose Actions tracking reflection. See [#2692](https://github.com/DataDog/dd-sdk-android/pull/2692)
* [IMPROVEMENT] Add Account Info fragment for sample app. See [#2703](https://github.com/DataDog/dd-sdk-android/pull/2703)
* [IMPROVEMENT] Add Android TV sample app. See [#2697](https://github.com/DataDog/dd-sdk-android/pull/2697)
* [IMPROVEMENT] Session Replay: Remove `ContentPainterElement` Class Reflection from Telemetry. See [#2714](https://github.com/DataDog/dd-sdk-android/pull/2714)
* [IMPROVEMENT] Global: Update `setUserInfo` and `setAccountInfo` documentation. See [#2715](https://github.com/DataDog/dd-sdk-android/pull/2715)
* [IMPROVEMENT] Session Replay: Avoid copying hardware bitmap in Session Replay. See [#2732](https://github.com/DataDog/dd-sdk-android/pull/2732)
* [IMPROVEMENT] Add integration tests of set account information in `reliability` module. See [#2725](https://github.com/DataDog/dd-sdk-android/pull/2725)
* [IMPROVEMENT] Fix Jetpack Compose Auto instrumentation telemetry in benchmark app. See [#2737](https://github.com/DataDog/dd-sdk-android/pull/2737)
* [MAINTENANCE] Next dev iteration 2.23.0. See [#2678](https://github.com/DataDog/dd-sdk-android/pull/2678)
* [MAINTENANCE] Add BackPressured Dump information into Telemetry log. See [#2673](https://github.com/DataDog/dd-sdk-android/pull/2673)
* [MAINTENANCE] Change Benchmark artifact Id to `dd-sdk-android-benchmark`. See [#2686](https://github.com/DataDog/dd-sdk-android/pull/2686)
* [MAINTENANCE] Add Method Called Metric on Rum event handling. See [#2687](https://github.com/DataDog/dd-sdk-android/pull/2687)
* [MAINTENANCE] Bump Datadog Gradle Plugin to 1.17.0. See [#2693](https://github.com/DataDog/dd-sdk-android/pull/2693)
* [MAINTENANCE] Generate checksum xml. See [#2695](https://github.com/DataDog/dd-sdk-android/pull/2695)
* [MAINTENANCE] Generate `verification-metadata` with pgp information. See [#2698](https://github.com/DataDog/dd-sdk-android/pull/2698)
* [MAINTENANCE] Move `LocalAttribute` class and related extension methods to the `internal` module. See [#2705](https://github.com/DataDog/dd-sdk-android/pull/2705)
* [MAINTENANCE] Move public top-level extension functions and properties from `core` module to `internal` module. See [#2707](https://github.com/DataDog/dd-sdk-android/pull/2707)
* [MAINTENANCE] Remove `Project.exec` usage. See [#2674](https://github.com/DataDog/dd-sdk-android/pull/2674)
* [MAINTENANCE] Improve speed of running `core-it` suite. See [#2711](https://github.com/DataDog/dd-sdk-android/pull/2711)
* [MAINTENANCE] Fix `GsonExt` flaky test. See [#2719](https://github.com/DataDog/dd-sdk-android/pull/2719)
* [MAINTENANCE] Add Android Automotive sample. See [#2724](https://github.com/DataDog/dd-sdk-android/pull/2724)
* [MAINTENANCE] GitHub app migration for PAT. See [#2726](https://github.com/DataDog/dd-sdk-android/pull/2726)
* [MAINTENANCE] Fix `RumSessionScope` flaky test. See [#2730](https://github.com/DataDog/dd-sdk-android/pull/2730)
* [MAINTENANCE] Introduce check release pipeline. See [#2731](https://github.com/DataDog/dd-sdk-android/pull/2731)
* [MAINTENANCE] Remove unnecessary comment. See [#2735](https://github.com/DataDog/dd-sdk-android/pull/2735)
* [MAINTENANCE] Add `dd-octo-sts` to Dockerfile. See [#2739](https://github.com/DataDog/dd-sdk-android/pull/2739)
* [MAINTENANCE] Add `dd-octo-sts` policy for read access. See [#2741](https://github.com/DataDog/dd-sdk-android/pull/2741)
* [MAINTENANCE] Fix `dd-octo-sts` pattern. See [#2743](https://github.com/DataDog/dd-sdk-android/pull/2743)
* [MAINTENANCE] Use `dd-octo-sts` to check release. See [#2742](https://github.com/DataDog/dd-sdk-android/pull/2742)
* [MAINTENANCE] Use `dd-octo-sts` to create PRs in `dd-sdk-android-gradle-plugin`. See [#2746](https://github.com/DataDog/dd-sdk-android/pull/2746)
* [MAINTENANCE] Use `dd-octo-sts` to create PRs in Shopist and Mobile app. See [#2750](https://github.com/DataDog/dd-sdk-android/pull/2750)
* [DOCS] Update Publish Changelog to Confluence: Fix issue with already present page. See [#2683](https://github.com/DataDog/dd-sdk-android/pull/2683)
* [DOCS] Update `changelog-to-confluence`: Update secret names. See [#2727](https://github.com/DataDog/dd-sdk-android/pull/2727)

# 2.22.0 / 2025-05-28

* [FEATURE] Session Replay: Support Coil3 for Session Replay image recording. See [#2648](https://github.com/DataDog/dd-sdk-android/pull/2648)
* [FEATURE] RUM: Add Compose custom attributes for actions tracking. See [#2661](https://github.com/DataDog/dd-sdk-android/pull/2661)
* [BUGFIX] RUM: Fix background session start reason. See [#2623](https://github.com/DataDog/dd-sdk-android/pull/2623)
* [BUGFIX] Core: Catch exceptions during the Power or Battery broadcast intents processing. See [#2642](https://github.com/DataDog/dd-sdk-android/pull/2642)
* [IMPROVEMENT] `LogsCustom` scenario for Android benchmark app. See [#2625](https://github.com/DataDog/dd-sdk-android/pull/2625)
* [IMPROVEMENT] `LogsHeavyTraffic` scenario for Android benchmarks. See [#2629](https://github.com/DataDog/dd-sdk-android/pull/2629)
* [IMPROVEMENT] `Trace` scenario for Android benchmark app. See [#2637](https://github.com/DataDog/dd-sdk-android/pull/2637)
* [IMPROVEMENT] Replace `addFirst` usage in `PendingTrace`. See [#2638](https://github.com/DataDog/dd-sdk-android/pull/2638)
* [IMPROVEMENT] `RumManual` scenario for Android benchmark app. See [#2644](https://github.com/DataDog/dd-sdk-android/pull/2644)
* [IMPROVEMENT] Align Datadog initialization with iOS for benchmark app. See [#2647](https://github.com/DataDog/dd-sdk-android/pull/2647)
* [IMPROVEMENT] Fix Datadog core creation in baseline benchmark run. See [#2649](https://github.com/DataDog/dd-sdk-android/pull/2649)
* [IMPROVEMENT] RUM: Add Jetpack Compose specific log in gesture listener if target not found. See [#2651](https://github.com/DataDog/dd-sdk-android/pull/2651)
* [IMPROVEMENT] Add sample screen for Compose image content scale. See [#2659](https://github.com/DataDog/dd-sdk-android/pull/2659)
* [IMPROVEMENT] Remove `addFirst`, `removeFirst`, `removeLast` usages. See [#2664](https://github.com/DataDog/dd-sdk-android/pull/2664)
* [IMPROVEMENT] RUM: Use reflection to retrieve semantics information in modifier. See [#2667](https://github.com/DataDog/dd-sdk-android/pull/2667)
* [MAINTENANCE] Next dev iteration. See [#2630](https://github.com/DataDog/dd-sdk-android/pull/2630)
* [MAINTENANCE] Merge `release/2.21.0` into develop. See [#2632](https://github.com/DataDog/dd-sdk-android/pull/2632)
* [MAINTENANCE] Update `unMock` plugin version, remove `me.xdrop:fuzzywuzzy` dependency, remove deprecated Gradle APIs. See [#2634](https://github.com/DataDog/dd-sdk-android/pull/2634)
* [MAINTENANCE] Speed up some tests in `FeatureScopeTest` by reducing unconditional wait time. See [#2643](https://github.com/DataDog/dd-sdk-android/pull/2643)
* [MAINTENANCE] Fix logging format for error messages in `PlainBatchFileReaderWriter`. See [#2652](https://github.com/DataDog/dd-sdk-android/pull/2652)
* [MAINTENANCE] Remove telemetry target from error logging in `PlainBatchFileReaderWriter`. See [#2653](https://github.com/DataDog/dd-sdk-android/pull/2653)
* [MAINTENANCE] Better project-type dependency resolution for Detekt custom rules execution. See [#2670](https://github.com/DataDog/dd-sdk-android/pull/2670)

# 2.21.0 / 2025-05-06

* [FEATURE] Add Compose instrumentation API for view tracking and image recording. See [#2570](https://github.com/DataDog/dd-sdk-android/pull/2570)
* [FEATURE] Add `ActionTrackingStrategy` interface to decouple find view logic. See [#2573](https://github.com/DataDog/dd-sdk-android/pull/2573)
* [FEATURE] Add Compose actions tracking strategy API in `RumConfiguration`. See [#2575](https://github.com/DataDog/dd-sdk-android/pull/2575)
* [FEATURE] Implement Compose actions tracking strategy. See [#2586](https://github.com/DataDog/dd-sdk-android/pull/2586)
* [FEATURE] Change `TrackViews` and `RecordImages` annotations to `ComposeInstrumentation`. See [#2595](https://github.com/DataDog/dd-sdk-android/pull/2595)
* [BUGFIX] Fix Rum Action Tap is added twice for every `ACTION_UP`. See [#2579](https://github.com/DataDog/dd-sdk-android/pull/2579)
* [BUGFIX] Cover `IndexOutOfBoundsException` in `DrawableUtils`. See [#2604](https://github.com/DataDog/dd-sdk-android/pull/2604)
* [BUGFIX] Let `AndroidTracer.logErrorMessage()` send an ERROR log. See [#2605](https://github.com/DataDog/dd-sdk-android/pull/2605)
* [BUGFIX] Fix artifacts in Jetpack Compose scrolling. See [#2610](https://github.com/DataDog/dd-sdk-android/pull/2610)
* [BUGFIX] Fix `ViewTarget` is garbage collected during actions tracking. See [#2608](https://github.com/DataDog/dd-sdk-android/pull/2608)
* [BUGFIX] Fix the memory leak in the `PendingTrace#cleaner`. See [#2607](https://github.com/DataDog/dd-sdk-android/pull/2607)
* [BUGFIX] Fix Session Replay is not resumed after the session has expired before. See [#2611](https://github.com/DataDog/dd-sdk-android/pull/2611)
* [BUGFIX] Catch NPE when drawing cloned drawable in Session Replay. See [#2622](https://github.com/DataDog/dd-sdk-android/pull/2622)
* [BUGFIX] Revert: Remove shared `ThreadLocal` scopes. See [#2603](https://github.com/DataDog/dd-sdk-android/pull/2603)
* [IMPROVEMENT] Remove test fixtures content root duplication in `dd-sdk-android-session-replay-compose` module. See [#2592](https://github.com/DataDog/dd-sdk-android/pull/2592)
* [IMPROVEMENT] Minor improvements. See [#2609](https://github.com/DataDog/dd-sdk-android/pull/2609)
* [IMPROVEMENT] Propagate session ID in baggage header. See [#2602](https://github.com/DataDog/dd-sdk-android/pull/2602)
* [MAINTENANCE] Add workflow: Changelog update to Confluence. See [#2596](https://github.com/DataDog/dd-sdk-android/pull/2596)
* [MAINTENANCE] Add telemetry for Compose instrumentation functions. See [#2601](https://github.com/DataDog/dd-sdk-android/pull/2601)
* [MAINTENANCE] Add Android Auto and Android XR support to the sample app. See [#2606](https://github.com/DataDog/dd-sdk-android/pull/2606)
* [MAINTENANCE] Add metrics for internal benchmarking. See [#2581](https://github.com/DataDog/dd-sdk-android/pull/2581)
* [MAINTENANCE] Sample telemetry for `RecordedDataQueueHandler`. See [#2600](https://github.com/DataDog/dd-sdk-android/pull/2600)
* [MAINTENANCE] Remove the noisy warning log as for some views it is normal to not have ITV. See [#2617](https://github.com/DataDog/dd-sdk-android/pull/2617)
* [MAINTENANCE] Fix semantics of `ExecutorService.submit` vs `Executor.execute` usage. See [#2616](https://github.com/DataDog/dd-sdk-android/pull/2616)
* [MAINTENANCE] Integrate Datadog Plugin in benchmark application. See [#2618](https://github.com/DataDog/dd-sdk-android/pull/2618)
* [MAINTENANCE] Merge `feature/compose-instrumentation-api` into `feature/actions-tracking`. See [#2583](https://github.com/DataDog/dd-sdk-android/pull/2583)
* [MAINTENANCE] Merge 2.20.0 into `develop`. See [#2588](https://github.com/DataDog/dd-sdk-android/pull/2588)
* [MAINTENANCE] Merge `Feature/actions-tracking` into `develop`. See [#2598](https://github.com/DataDog/dd-sdk-android/pull/2598)
* [MAINTENANCE] Bump version to 2.21.0-SNAPSHOT. See [#2585](https://github.com/DataDog/dd-sdk-android/pull/2585)
* [MAINTENANCE] Bump `targetSdk` to 36. See [#2589](https://github.com/DataDog/dd-sdk-android/pull/2589)

# 2.20.0 / 2025-04-07

* [FEATURE] Slow frames collection support. See [#2518](https://github.com/DataDog/dd-sdk-android/pull/2518)
* [FEATURE] Introduce `UISlownessMetricDispatcher`. See [#2567](https://github.com/DataDog/dd-sdk-android/pull/2567)
* [BUGFIX] Remove double computation of the `RUM` payload. See [#2528](https://github.com/DataDog/dd-sdk-android/pull/2528)
* [BUGFIX] Add try-catch in `drawOnCanvas` in order to catch exceptions from `draw(canvas)` method. See [#2549](https://github.com/DataDog/dd-sdk-android/pull/2549)
* [BUGFIX] Fix issue with missing freeze rate and slow frames rate. See [#2557](https://github.com/DataDog/dd-sdk-android/pull/2557)
* [BUGFIX] Ignore secondary displays in `Session Replay`. See [#2574](https://github.com/DataDog/dd-sdk-android/pull/2574)
* [IMPROVEMENT] Set the `local-ci` script to check for specific version of KtLint. See [#2526](https://github.com/DataDog/dd-sdk-android/pull/2526)
* [IMPROVEMENT] Add missing builder function for anonymous user tracking. See [#2540](https://github.com/DataDog/dd-sdk-android/pull/2540)
* [IMPROVEMENT] Add telemetry for pending batch files. See [#2548](https://github.com/DataDog/dd-sdk-android/pull/2548)
* [IMPROVEMENT] Remove the possibility to read the `Tracer` config from `env` and from the config file. See [#2564](https://github.com/DataDog/dd-sdk-android/pull/2564)
* [IMPROVEMENT] Add `traceSampleRate` to the telemetry `Configuration` events. See [#2563](https://github.com/DataDog/dd-sdk-android/pull/2563)
* [IMPROVEMENT] Report configured distributed tracing headers as part of `Configuration` telemetry. See [#2572](https://github.com/DataDog/dd-sdk-android/pull/2572)
* [IMPROVEMENT] Optimize features context reads in `TelemetryEventHandler`. See [#2576](https://github.com/DataDog/dd-sdk-android/pull/2576)
* [IMPROVEMENT] Optimize `OkHttp` configuration telemetry. See [#2578](https://github.com/DataDog/dd-sdk-android/pull/2578)
* [IMPROVEMENT] Make SDK support 16Kb page sizes. See [#2580](https://github.com/DataDog/dd-sdk-android/pull/2580)
* [MAINTENANCE] Update AndroidX `Metrics` library to 1.0.0-beta02. See [#2546](https://github.com/DataDog/dd-sdk-android/pull/2546) 
* [MAINTENANCE] Remove `RUM` feature check in `AndroidTracer` builder. [#2539](https://github.com/DataDog/dd-sdk-android/pull/2539)
* [MAINTENANCE] Change `TraceWriter#write` type from `MutableList` to `List`. See [#2568](https://github.com/DataDog/dd-sdk-android/pull/2568)
* [MAINTENANCE] Fix flaky `TraceWriterTest` M log error and proceed W write() { serialization failed }. See [#2565](https://github.com/DataDog/dd-sdk-android/pull/2565)
* [MAINTENANCE] Fix flaky tests in `OtelTraceWriter`. See [#2571](https://github.com/DataDog/dd-sdk-android/pull/2571)
* [MAINTENANCE] Change `OtelTraceWriter#write type` from `MutableList` to `List`. See [#2577](https://github.com/DataDog/dd-sdk-android/pull/2577)
* [MAINTENANCE] Fix negative values in slow frames, adjusting telemetry. See [#2582](https://github.com/DataDog/dd-sdk-android/pull/2582)

# 2.19.2 / 2025-03-20

* [BUGFIX] Fix NPE with Metrics listener on older APIs. See[#2558](https://github.com/DataDog/dd-sdk-android/pull/2558)

# 2.19.1 / 2025-03-17

* [BUGFIX] Fix NPE when `Drawable.getCurrent` returns null. See[#2545](https://github.com/DataDog/dd-sdk-android/pull/2545)

# 2.19.0 / 2025-03-10

* [FEATURE] Core: Introduce anonymous RUM Identifier. See [#2487](https://github.com/DataDog/dd-sdk-android/pull/2487)
* [BUGFIX] Fixing telemetry sampling rate reporting. See [#2503](https://github.com/DataDog/dd-sdk-android/pull/2503)
* [BUGFIX] Allow first build complete to be any number format. See [#2527](https://github.com/DataDog/dd-sdk-android/pull/2527)
* [IMPROVEMENT] RUM View Ended Telemetry now includes TNS and INV. See [#2495](https://github.com/DataDog/dd-sdk-android/pull/2495)
* [IMPROVEMENT] Trace: Forward RUM Session ID in trace headers. See [#2502](https://github.com/DataDog/dd-sdk-android/pull/2502)
* [IMPROVEMENT] View ended instrumentation type attribute support. See [#2504](https://github.com/DataDog/dd-sdk-android/pull/2504)
* [IMPROVEMENT] Support for configuration schema updates for time based strategy of TNS and INV metrics. See [#2505](https://github.com/DataDog/dd-sdk-android/pull/2505)
* [IMPROVEMENT] Core: Change `UploadWorker` visibility from `internal` to `public`. See [#2511](https://github.com/DataDog/dd-sdk-android/pull/2511)
* [IMPROVEMENT] Ensure span logs use 128 bits trace id as hex string. See [#2512](https://github.com/DataDog/dd-sdk-android/pull/2512)
* [IMPROVEMENT] RUM: Refactor `JankStatsActivityLifecycleListener`. See [#2513](https://github.com/DataDog/dd-sdk-android/pull/2513)
* [IMPROVEMENT] Core: Update `UserInfo` API to make id mandatory. See [#2509](https://github.com/DataDog/dd-sdk-android/pull/2509)
* [IMPROVEMENT] Improvements to the upload mechanism. See [#2514](https://github.com/DataDog/dd-sdk-android/pull/2514)
* [IMPROVEMENT] Catch Coroutines errors while getting all threads stacktraces. See [#2522](https://github.com/DataDog/dd-sdk-android/pull/2522)
* [IMPROVEMENT] Support Flutter's FBC and custom INV values. See [#2520](https://github.com/DataDog/dd-sdk-android/pull/2520)
* [IMPROVEMENT] RUM: Add ability to manually add an activity to `JankStats`. See [#2524](https://github.com/DataDog/dd-sdk-android/pull/2524)
* [IMPROVEMENT] Session Replay: Allow definition of custom implementations of specific Session Replay methods. See [#2516](https://github.com/DataDog/dd-sdk-android/pull/2516)
* [IMPROVEMENT] Session Replay: Improve `StateListDrawable` support in session replay. See [#2531](https://github.com/DataDog/dd-sdk-android/pull/2531)
* [MAINTENANCE] Next dev iteration `2.19.0`. See [#2498](https://github.com/DataDog/dd-sdk-android/pull/2498)
* [MAINTENANCE] Fix flaky test in Head-based sampling test suite. See [#2499](https://github.com/DataDog/dd-sdk-android/pull/2499)
* [MAINTENANCE] Session Replay: Add support for Detekt checks for Session Replay Compose module. See [#2507](https://github.com/DataDog/dd-sdk-android/pull/2507)
* [MAINTENANCE] Update AGP version to `8.8.2`. See [#2515](https://github.com/DataDog/dd-sdk-android/pull/2515)
* [MAINTENANCE] RUM: Avoid logging initial `null` `viewLoadingTime` on first call to `addViewLoadingTime`. See [#2517](https://github.com/DataDog/dd-sdk-android/pull/2517)
* [MAINTENANCE] Upgrade github action to use `ubuntu-latest`. See [#2523](https://github.com/DataDog/dd-sdk-android/pull/2523)
* [DOCS] Update SDK performance doc with Session Replay measurements. See [#2481](https://github.com/DataDog/dd-sdk-android/pull/2481)

# 2.18.0 / 2025-02-03

* [FEATURE] Allow disabling 404 span redaction. See [#2496](https://github.com/DataDog/dd-sdk-android/pull/2496)
* [IMPROVEMENT] Improve telemetry on invalid view duration. See [#2466](https://github.com/DataDog/dd-sdk-android/pull/2466)
* [IMPROVEMENT] Improve the view duration accuracy. See [#2467](https://github.com/DataDog/dd-sdk-android/pull/2467)
* [IMPROVEMENT] Fix internal telemetry on invalid loading time usage. See [#2468](https://github.com/DataDog/dd-sdk-android/pull/2468)
* [IMPROVEMENT] Add `Slider` semantics node mapper. See [#2459](https://github.com/DataDog/dd-sdk-android/pull/2459)
* [IMPROVEMENT] Fix ProGuard rules for Compose `Checkbox`. See [#2470](https://github.com/DataDog/dd-sdk-android/pull/2470)
* [IMPROVEMENT] Remove non-critical Compose reflection error from telemetry. See [#2476](https://github.com/DataDog/dd-sdk-android/pull/2476)
* [IMPROVEMENT] Add Semantics mapper for `Switch`. See [#2471](https://github.com/DataDog/dd-sdk-android/pull/2471)
* [IMPROVEMENT] Apply contrasting color to `Semantics` component. See [#2477](https://github.com/DataDog/dd-sdk-android/pull/2477)
* [IMPROVEMENT] Fix center crop image is not cropped in wireframe. See [#2479](https://github.com/DataDog/dd-sdk-android/pull/2479)
* [IMPROVEMENT] Add `RadioButton` color. See [#2478](https://github.com/DataDog/dd-sdk-android/pull/2478)
* [IMPROVEMENT] Update enums to match RUM event schema. See [#2482](https://github.com/DataDog/dd-sdk-android/pull/2482)
* [IMPROVEMENT] Fix `_dd.rule_psr` attribute calculation for RUM. See [#2485](https://github.com/DataDog/dd-sdk-android/pull/2485)
* [IMPROVEMENT] Implement Head-based sampling for network instrumentation. See [#2483](https://github.com/DataDog/dd-sdk-android/pull/2483)
* [IMPROVEMENT] Add OpenTracing API as exported dependency to OkHttp instrumentation. See [#2488](https://github.com/DataDog/dd-sdk-android/pull/2488)
* [IMPROVEMENT] Improve `updateFeatureContext` performances. See [#2489](https://github.com/DataDog/dd-sdk-android/pull/2489)
* [IMPROVEMENT] Adjust telemetry metrics sampling rates. See [#2490](https://github.com/DataDog/dd-sdk-android/pull/2490)
* [MAINTENANCE] Bump develop version to 2.18.0 snapshot. See [#2465](https://github.com/DataDog/dd-sdk-android/pull/2465)
* [MAINTENANCE] Update dependencies, adjusting detekt rules, fix tests. See [#2463](https://github.com/DataDog/dd-sdk-android/pull/2463)
* [MAINTENANCE] Merge release/2.17.0 into develop. See [#2473](https://github.com/DataDog/dd-sdk-android/pull/2473)
* [MAINTENANCE] Update AGP to version 8.7.3. See [#2484](https://github.com/DataDog/dd-sdk-android/pull/2484)
* [MAINTENANCE] Include Java API surface file in the API changes check. See [#2493](https://github.com/DataDog/dd-sdk-android/pull/2493)
* [MAINTENANCE] Update RUM Schema. See [#2492](https://github.com/DataDog/dd-sdk-android/pull/2492)
* [MAINTENANCE] Pin github actions to exact commit hash. See [#2494](https://github.com/DataDog/dd-sdk-android/pull/2494)
* [DOCS] Fix KDoc for `RumMonitor#stopSession`. See [#2480](https://github.com/DataDog/dd-sdk-android/pull/2480)

# 2.17.0 / 2025-01-02

* [FEATURE] Implement the basic logic for `time-to-network-settle` view metric. See [#2397](https://github.com/DataDog/dd-sdk-android/pull/2392)
* [FEATURE] Add a Jetpack Compose fine grained masking override API. See [#2416](https://github.com/DataDog/dd-sdk-android/pull/2416)
* [FEATURE] Implement the basic logic for `interaction-to-next-view-metric`. See [#2417](https://github.com/DataDog/dd-sdk-android/pull/2417)
* [FEATURE] Support `is_main_process` property in telemetry configuration. See [#2422](https://github.com/DataDog/dd-sdk-android/pull/2422)
* [FEATURE] Introduce the `setNetworkSettledInitialResourceIdentifier` API. See [#2424](https://github.com/DataDog/dd-sdk-android/pull/2424)
* [FEATURE] Introduce the `setLastInteractionIdentifier` public API. See [#2428](https://github.com/DataDog/dd-sdk-android/pull/2428)
* [IMPROVEMENT] Refactor `TextSemanticsNodeMapper` to commonize the text wireframe logic. See [#2401](https://github.com/DataDog/dd-sdk-android/pull/2401)
* [IMPROVEMENT] Add `TextField` semantics mapper for Session Replay Compose. See [#2406](https://github.com/DataDog/dd-sdk-android/pull/2406) 
* [IMPROVEMENT] Decouple Jetpack Compose reflection functions and report to Telemetry. See [#2415](https://github.com/DataDog/dd-sdk-android/pull/2415)
* [IMPROVEMENT] Move `ImageSemanticsMapper` reflection functions into `ReflectionUtils`. See [#2419](https://github.com/DataDog/dd-sdk-android/pull/2419)
* [IMPROVEMENT] Handle readOnly `additionalProperties`. See [#2423](https://github.com/DataDog/dd-sdk-android/pull/2423)
* [IMPROVEMENT] Improve the log message when exception happen during upload. See [#2411](https://github.com/DataDog/dd-sdk-android/pull/2411) 
* [IMPROVEMENT] Apply global privacy level to semantics node mappers. See [#2413](https://github.com/DataDog/dd-sdk-android/pull/2413) 
* [IMPROVEMENT] Apply touch privacy override in `RootSemanticsMapper`. See [#2421](https://github.com/DataDog/dd-sdk-android/pull/2421)
* [IMPROVEMENT] Get rid of `Thread.sleep(SHORT_SLEEP_MS)` in unit tests at `DatadogEventListenerTest`. See [#2430](https://github.com/DataDog/dd-sdk-android/pull/2430)
* [IMPROVEMENT] Add backwards compatibility for Coil `AsyncImage`. See [#2432](https://github.com/DataDog/dd-sdk-android/pull/2432)
* [IMPROVEMENT] Change the `logApiUsage` method signature - making event parameter computation lazy. See [#2433](https://github.com/DataDog/dd-sdk-android/pull/2433)
* [IMPROVEMENT] Apply the `hide` view override on Semantics nodes. See [#2434](https://github.com/DataDog/dd-sdk-android/pull/2434)
* [IMPROVEMENT] Correctly handle `TTNS` when a resource was stopped with an error. See [#2444](https://github.com/DataDog/dd-sdk-android/pull/2444)
* [IMPROVEMENT] Add integration tests for the `TTNS` metric. See [#2442](https://github.com/DataDog/dd-sdk-android/pull/2442)
* [IMPROVEMENT] Add integration tests for `ITNV` metric. See [#2445](https://github.com/DataDog/dd-sdk-android/pull/2445)
* [IMPROVEMENT] Display captured text when the text has `Ellipsis` overflow. See [#2446](https://github.com/DataDog/dd-sdk-android/pull/2446)
* [IMPROVEMENT] Support interop view from Jetpack Compose. See [#2452](https://github.com/DataDog/dd-sdk-android/pull/2452)
* [IMPROVEMENT] Add an "effective sample rate" to telemetry events. See [#2453](https://github.com/DataDog/dd-sdk-android/pull/2453)
* [IMPROVEMENT] Handle traces with coroutines. See [#2457](https://github.com/DataDog/dd-sdk-android/pull/2457)
* [IMPROVEMENT] Add support for Jetpack Compose Checkbox. See [#2414](https://github.com/DataDog/dd-sdk-android/pull/2414)
* [IMPROVEMENT] Replace `joinToString` when possible. See [#2456](https://github.com/DataDog/dd-sdk-android/pull/2456)
* [MAINTENANCE] Fix flaky test in the Deterministic Sampler. See [#2412](https://github.com/DataDog/dd-sdk-android/pull/2412) 
* [MAINTENANCE] Fix `TextFieldSemanticsNodeMapper` flaky test. See [#2410](https://github.com/DataDog/dd-sdk-android/pull/2410)
* [MAINTENANCE] Fix potential issues with subdomain host lookups. See [#2436](https://github.com/DataDog/dd-sdk-android/pull/2436)
* [MAINTENANCE] Fix the way we are recording the last interaction for the `ITNV` metric. See [#2431](https://github.com/DataDog/dd-sdk-android/pull/2431)
* [MAINTENANCE] Deprecate Datadog `GlobalTracer` class. See [#2438](https://github.com/DataDog/dd-sdk-android/pull/2438)
* [MAINTENANCE] Correct the way we register the initial resources for the `TTNS` metric. See [#2439](https://github.com/DataDog/dd-sdk-android/pull/2439)
* [MAINTENANCE] Explicit Fragment dependency. See [#2443](https://github.com/DataDog/dd-sdk-android/pull/2443)
* [MAINTENANCE] Don't warn about missing views on `PerformanceMetric` events. See [#2454](https://github.com/DataDog/dd-sdk-android/pull/2454)

# 2.16.1 / 2024-12-18

* [IMPROVEMENT] Refactoring for React Native Session Replay support. See [#2448](https://github.com/DataDog/dd-sdk-android/pull/2448)

# 2.16.0 / 2024-11-20

* [FEATURE] Session Replay: Create Session Replay Compose module.
  See [#1879](https://github.com/DataDog/dd-sdk-android/pull/1879)
* [FEATURE] Session Replay: Add `Tab` and `TabRow` Composable groups mappers.
  See [#2171](https://github.com/DataDog/dd-sdk-android/pull/2171)
* [FEATURE] Session Replay: Add Abstract and Text semantics mapper for Compose Session Replay.
  See [#2292](https://github.com/DataDog/dd-sdk-android/pull/2292)
* [FEATURE] Session Replay: Add Semantics Mapper for Button role.
  See [#2296](https://github.com/DataDog/dd-sdk-android/pull/2296)
* [FEATURE] Session Replay: Add `ImageSemanticsNodeMapper` to support image role for Session Replay.
  See [#2322](https://github.com/DataDog/dd-sdk-android/pull/2322)
* [FEATURE] Session Replay: Add Tab semantics mapper.
  See [#2378](https://github.com/DataDog/dd-sdk-android/pull/2378)
* [FEATURE] Session Replay: Add `RadioButton` Semantics Node Mapper.
  See [#2381](https://github.com/DataDog/dd-sdk-android/pull/2381)
* [FEATURE] Session Replay: Add Material Chip mapper and improve `CompoundButton` telemetry.
  See [#2364](https://github.com/DataDog/dd-sdk-android/pull/2364)
* [FEATURE] Session Replay: Add Compose Session Replay scenario for benchmark sample application.
  See [#2379](https://github.com/DataDog/dd-sdk-android/pull/2379)
* [FEATURE] Session Replay: Add multiple extension support.
  See [#2384](https://github.com/DataDog/dd-sdk-android/pull/2384)
* [FEATURE] Session Replay: Add Compose Session Replay selector sample screen.
  See [#2394](https://github.com/DataDog/dd-sdk-android/pull/2394)
* [FEATURE] Session Replay: Add `AndroidComposeViewMapper` to support popup.
  See [#2395](https://github.com/DataDog/dd-sdk-android/pull/2395)
* [FEATURE] Session Replay: Integrate benchmark profiler in Compose mapper.
  See [#2397](https://github.com/DataDog/dd-sdk-android/pull/2397)
* [IMPROVEMENT] Add `MethodCall` telemetry for compose mapper.
  See [#2123](https://github.com/DataDog/dd-sdk-android/pull/2123)
* [IMPROVEMENT] Apply privacy settings to `TextCompositionGroupMapper` for Compose.
  See [#2121](https://github.com/DataDog/dd-sdk-android/pull/2121)
* [IMPROVEMENT] Use `SurfaceCompositionGroupMapper` to support container components in Session
  Replay.
  See [#2182](https://github.com/DataDog/dd-sdk-android/pull/2182)
* [IMPROVEMENT] Fix padding and resizing issue for `ImageView` mapper.
  See [#2372](https://github.com/DataDog/dd-sdk-android/pull/2372)
* [IMPROVEMENT] Add warning log when initializing the SDK outside of the main process.
  See [#2376](https://github.com/DataDog/dd-sdk-android/pull/2376)
* [IMPROVEMENT] breaking API change: Allow typed `Sampler`.
  See [#2385](https://github.com/DataDog/dd-sdk-android/pull/2385)
* [IMPROVEMENT] Create the `DeterministicSampler`.
  See [#2387](https://github.com/DataDog/dd-sdk-android/pull/2387)
* [IMPROVEMENT] Use deterministic sampling by default when tracing.
  See [#2388](https://github.com/DataDog/dd-sdk-android/pull/2388)
* [IMPROVEMENT] Align log levels for Session Replay already enabled.
  See [#2399](https://github.com/DataDog/dd-sdk-android/pull/2399)
* [IMPROVEMENT] Adjust Webview Replay storage configuration limits.
  See [#2400](https://github.com/DataDog/dd-sdk-android/pull/2400)
* [MAINTENANCE] Update Gradle to version `8.10.2`.
  See [#2359](https://github.com/DataDog/dd-sdk-android/pull/2359)
* [MAINTENANCE] Fix `ButtonCompositionGroupMapper` crash while calculating the corner radius.
  See [#2173](https://github.com/DataDog/dd-sdk-android/pull/2173)
* [MAINTENANCE] Fix Image reflection issue and update ProGuard rules.
  See [#2337](https://github.com/DataDog/dd-sdk-android/pull/2337)
* [MAINTENANCE] Fix `CompoundButton` mapper drawable clone issue.
  See [#2365](https://github.com/DataDog/dd-sdk-android/pull/2365)
* [MAINTENANCE] Fix crash while using recycled bitmap in Session Replay.
  See [#2396](https://github.com/DataDog/dd-sdk-android/pull/2396)
* [MAINTENANCE] Add experimental annotation for Session Replay for Compose.
  See [#2377](https://github.com/DataDog/dd-sdk-android/pull/2377)
* [MAINTENANCE] Lazy RUM raw event creation in event generator methods.
  See [#2363](https://github.com/DataDog/dd-sdk-android/pull/2363)
* [MAINTENANCE] Remove legacy code using Compose `sourceInfo`.
  See [#2386](https://github.com/DataDog/dd-sdk-android/pull/2386)

# 2.15.1 / 2024-11-04

* [MAINTENANCE] Fix `resolveResourceId` not correctly calling job finished when drawable cloning
  failed [#2367](https://github.com/DataDog/dd-sdk-android/pull/2367)

# 2.15.0 / 2024-10-28

* [FEATURE] Add `TimeBank` in Session Replay recorder for dynamic optimisation See [#2247](https://github.com/DataDog/dd-sdk-android/pull/2247)
* [FEATURE] Add Session Replay skipped frames count in `session ended` metrics. See [#2256](https://github.com/DataDog/dd-sdk-android/pull/2256)
* [FEATURE] Add a touch privacy override. See [#2334](https://github.com/DataDog/dd-sdk-android/pull/2334)
* [FEATURE] Add precheck conditions when registering the Session Replay feature. See [#2264](https://github.com/DataDog/dd-sdk-android/pull/2264)
* [FEATURE] Add a privacy override for hidden views. See [#2291](https://github.com/DataDog/dd-sdk-android/pull/2291)
* [FEATURE] Add image and textAndInput privacy overrides. See [#2312](https://github.com/DataDog/dd-sdk-android/pull/2312)
* [IMPROVEMENT] Add a dynamic optimization configuration field in `SessionReplayConfiguration`. See [#2259](https://github.com/DataDog/dd-sdk-android/pull/2259)
* [IMPROVEMENT] Use layout text to display `TextView` overflow correctly. See [#2279](https://github.com/DataDog/dd-sdk-android/pull/2279)
* [IMPROVEMENT] Remove the Session Replay `ButtonMapper` border. See [#2280](https://github.com/DataDog/dd-sdk-android/pull/2280)
* [IMPROVEMENT] Force single core for Session Replay. See [#2324](https://github.com/DataDog/dd-sdk-android/pull/2324)
* [IMPROVEMENT] Add a `ViewGroups` Session Replay demo screen in sample app. See [#2285](https://github.com/DataDog/dd-sdk-android/pull/2285)
* [IMPROVEMENT] Run integration tests on API 35 in the testing pyramid. See [#2272](https://github.com/DataDog/dd-sdk-android/pull/2272)
* [IMPROVEMENT] Add `MaterialCardView` support in the Material Session Replay extension. See [#2290](https://github.com/DataDog/dd-sdk-android/pull/2290)
* [IMPROVEMENT] Use an SDK source value in the Session Replay `MobileSegment.source` property. See [#2293](https://github.com/DataDog/dd-sdk-android/pull/2293)
* [IMPROVEMENT] Update the Session Replay schema with a Kotlin Multiplatform source for Mobile segment. See [#2297](https://github.com/DataDog/dd-sdk-android/pull/2297)
* [IMPROVEMENT] Improve test coverage of core unit tests. See [#2294](https://github.com/DataDog/dd-sdk-android/pull/2294)
* [IMPROVEMENT] Improve unit test coverage for RUM, Logs and Trace features. See [#2299](https://github.com/DataDog/dd-sdk-android/pull/2299)
* [IMPROVEMENT] Send retry information into RUM data upload requests. See [#2298](https://github.com/DataDog/dd-sdk-android/pull/2298)
* [IMPROVEMENT] Make the `DataOkHttpUploader` state volatile. See [#2305](https://github.com/DataDog/dd-sdk-android/pull/2305)
* [IMPROVEMENT] Read Session Replay system requirements synchronously with strict mode allowance. See [#2307](https://github.com/DataDog/dd-sdk-android/pull/2307)
* [IMPROVEMENT] Override process importance for Session Replay integration tests. See [#2304](https://github.com/DataDog/dd-sdk-android/pull/2304)
* [IMPROVEMENT] Detekt the api coverage in integration tests. See [#2300](https://github.com/DataDog/dd-sdk-android/pull/2300)
* [IMPROVEMENT] Resolve `PorterDuffColorFilter` case in drawable to color mapper. See [#2319](https://github.com/DataDog/dd-sdk-android/pull/2319)
* [IMPROVEMENT] Prevent obfuscation of Fine Grained Masking enums. See [#2321](https://github.com/DataDog/dd-sdk-android/pull/2321)
* [IMPROVEMENT] Make sure `ConsentAwareFileOrchestrator` is thread safe. See [#2313](https://github.com/DataDog/dd-sdk-android/pull/2313)
* [IMPROVEMENT] Improve RUM integration tests. See [#2317](https://github.com/DataDog/dd-sdk-android/pull/2317)
* [IMPROVEMENT] Add a default sample rate for Session Replay. See [#2323](https://github.com/DataDog/dd-sdk-android/pull/2323)
* [IMPROVEMENT] Remove batch metrics inner sampler to increase sample rate. See [#2328](https://github.com/DataDog/dd-sdk-android/pull/2328)
* [IMPROVEMENT] Add missing integration test for Logs. See [#2330](https://github.com/DataDog/dd-sdk-android/pull/2330)
* [IMPROVEMENT] Update Session Replay integration test payloads. See [#2318](https://github.com/DataDog/dd-sdk-android/pull/2318)
* [MAINTENANCE] Update Datadog Agent to 1.41.0. See [#2331](https://github.com/DataDog/dd-sdk-android/pull/2331)
* [MAINTENANCE] Fix the decompression in Session Replay instrumented tests for API 21. See [#2341](https://github.com/DataDog/dd-sdk-android/pull/2341)
* [MAINTENANCE] Reactivate Session Replay instrumented test for API 21. See [#2342](https://github.com/DataDog/dd-sdk-android/pull/2342)
* [MAINTENANCE] Fix some flaky tests. See [#2281](https://github.com/DataDog/dd-sdk-android/pull/2281)
* [MAINTENANCE] Fix a StrictMode warning regarding I/O disk operation on the main thread. See [#2284](https://github.com/DataDog/dd-sdk-android/pull/2284)
* [MAINTENANCE] Fix flaky feature context integration tests. See [#2295](https://github.com/DataDog/dd-sdk-android/pull/2295)
* [MAINTENANCE] Fix `SeekBarWireframeMapper` flaky test. See [#2308](https://github.com/DataDog/dd-sdk-android/pull/2308)
* [MAINTENANCE] Fix `SpanEventSerializerTest` flakiness. See [#2311](https://github.com/DataDog/dd-sdk-android/pull/2311)
* [MAINTENANCE] Remove an unnecessary legacy privacy line from the sampleApplication. See [#2314](https://github.com/DataDog/dd-sdk-android/pull/2314)
* [MAINTENANCE] Use Java 11 bytecode for public modules. See [#2315](https://github.com/DataDog/dd-sdk-android/pull/2315)
* [MAINTENANCE] Fix RUM integration test `verifyViewEventsOnSwipe`. See [#2326](https://github.com/DataDog/dd-sdk-android/pull/2326)
* [MAINTENANCE] Fix the regression for the `TelemetryErrorEvent` with throwable. See [#2325](https://github.com/DataDog/dd-sdk-android/pull/2325)
* [MAINTENANCE] Fix the execution of legacy instrumentation tests in CI. See [#2329](https://github.com/DataDog/dd-sdk-android/pull/2329)

# 2.14.0 / 2024-09-25

* [FEATURE] Add stop and start APIs for Session Replay. See [#2169](https://github.com/DataDog/dd-sdk-android/pull/2169)
* [FEATURE] Add touch privacy fine grained masking API to Session Replay. See [#2196](https://github.com/DataDog/dd-sdk-android/pull/2196)
* [FEATURE] Add text and input privacy fine grained masking API to Session Replay. See [#2235](https://github.com/DataDog/dd-sdk-android/pull/2235)
* [FEATURE] Introduce the `RumMonitor#addViewLoadingTime` API. See [#2243](https://github.com/DataDog/dd-sdk-android/pull/2243)
* [FEATURE] Introduce the API usage telemetry event and API. See [#2258](https://github.com/DataDog/dd-sdk-android/pull/2258)
* [IMPROVEMENT] Enable Kotlin test fixtures support. See [#2234](https://github.com/DataDog/dd-sdk-android/pull/2234)
* [IMPROVEMENT] Add `isContainer` attribute to session replay span. See [#2244](https://github.com/DataDog/dd-sdk-android/pull/2244)
* [IMPROVEMENT] Update custom detekt CI Job. See [#2118](https://github.com/DataDog/dd-sdk-android/pull/2118)
* [IMPROVEMENT] Randomize privacy levels to support Fine Grained Masking in E2E. See [#2265](https://github.com/DataDog/dd-sdk-android/pull/2265)
* [IMPROVEMENT] Update AGP to 8.6.1. See [#2269](https://github.com/DataDog/dd-sdk-android/pull/2269)
* [IMPROVEMENT] Add telemetry and logs related with `RumMonitor#addViewLoadingTime` API. See [#2267](https://github.com/DataDog/dd-sdk-android/pull/2267)
* [IMPROVEMENT] Handle SSE requests. See [#2270](https://github.com/DataDog/dd-sdk-android/pull/2270)
* [IMPROVEMENT] Do not use magic numbers in `InternalLogger` API. See [#2271](https://github.com/DataDog/dd-sdk-android/pull/2271)
* [IMPROVEMENT] Optimize MD5 byte array to hex string conversion. See [#2273](https://github.com/DataDog/dd-sdk-android/pull/2273)
* [IMPROVEMENT] `CONTRIBUTING` doc changes. See [#2275](https://github.com/DataDog/dd-sdk-android/pull/2275)
* [IMPROVEMENT] Add env tag in benchmark metrics. See [#2276](https://github.com/DataDog/dd-sdk-android/pull/2276)
* [MAINTENANCE] Make image privacy fine grained masking API public in Session Replay. See [#2204](https://github.com/DataDog/dd-sdk-android/pull/2204)
* [MAINTENANCE] Update benchmark metrics memory reader probe interval. See [#2228](https://github.com/DataDog/dd-sdk-android/pull/2228)
* [MAINTENANCE] Fix the flakiness in the `KioskTrackingTest`. See [#2226](https://github.com/DataDog/dd-sdk-android/pull/2226)
* [MAINTENANCE] Fix placeholder dimensions. See [#2248](https://github.com/DataDog/dd-sdk-android/pull/2248)
* [MAINTENANCE] Send fine grained masking instead of legacy privacy in config telemetry. See [#2253](https://github.com/DataDog/dd-sdk-android/pull/2253)
* [MAINTENANCE] Ensure `UploadWorker` uses the SDK instance name. See [#2257](https://github.com/DataDog/dd-sdk-android/pull/2257)
* [MAINTENANCE] Explicitly set `antlr-runtime` transitive dependency version. See [#2261](https://github.com/DataDog/dd-sdk-android/pull/2261)
* [MAINTENANCE] Add the integration tests related with `RumMonitor#addViewLoadingTime` API. See [#2268](https://github.com/DataDog/dd-sdk-android/pull/2268)
* [MAINTENANCE] Fix `DatadogInterceptor` flaky test. See [#2274](https://github.com/DataDog/dd-sdk-android/pull/2274)
* [MAINTENANCE] Fix typos and links in Github issue templates. See [#2277](https://github.com/DataDog/dd-sdk-android/pull/2277)

# 2.13.1 / 2024-09-09

* [BUGFIX] Stop upload worker on upload failure. See [#2242](https://github.com/DataDog/dd-sdk-android/pull/2242)

# 2.13.0 / 2024-09-03

* [FEATURE] Create Benchmark module to collect performance metrics. See [#2141](https://github.com/DataDog/dd-sdk-android/pull/2141)
* [BUGFIX] Use NO_EXPORT_FLAG for BroadcastReceiver on API above 26. See [#2170](https://github.com/DataDog/dd-sdk-android/pull/2170)
* [BUGFIX] Fix integration tests pipeline for API 21. See [#2197](https://github.com/DataDog/dd-sdk-android/pull/2197)
* [IMPROVEMENT] Added setSyntheticsAttribute in RumInternalProxy. See [#2133](https://github.com/DataDog/dd-sdk-android/pull/2133)
* [IMPROVEMENT] Use macos runner. See [#2154](https://github.com/DataDog/dd-sdk-android/pull/2154)
* [IMPROVEMENT] Remove obsolete nightly test references. See [#2157](https://github.com/DataDog/dd-sdk-android/pull/2157)
* [IMPROVEMENT] Add the integration tests for the SdkCore APIs. See [#2145](https://github.com/DataDog/dd-sdk-android/pull/2145)
* [IMPROVEMENT] Update link to troubleshooting documentation. See [#2164](https://github.com/DataDog/dd-sdk-android/pull/2164) (Thanks [@mateo-villa](https://github.com/mateo-villa))
* [IMPROVEMENT] Reset developerMode status when Datadog stop. See [#2174](https://github.com/DataDog/dd-sdk-android/pull/2174)
* [IMPROVEMENT] Extract logic to pull publishing credentials into a dedicated snippet. See [#2176](https://github.com/DataDog/dd-sdk-android/pull/2176)
* [IMPROVEMENT] Remove redundant build configuration in new reliability modules. See [#2178](https://github.com/DataDog/dd-sdk-android/pull/2178)
* [IMPROVEMENT] Remove image property from macOS-based jobs. See [#2181](https://github.com/DataDog/dd-sdk-android/pull/2181)
* [IMPROVEMENT] Update OkHttp to 4.12.0. See [#1975](https://github.com/DataDog/dd-sdk-android/pull/1975)
* [IMPROVEMENT] Speed up `IdGenerationStrategy` test. See [#2187](https://github.com/DataDog/dd-sdk-android/pull/2187)
* [IMPROVEMENT] Add integration tests for internal sdk core. See [#2177](https://github.com/DataDog/dd-sdk-android/pull/2177)
* [IMPROVEMENT] Update Gradle to 8.9 and AGP to 8.5.2. See [#2192](https://github.com/DataDog/dd-sdk-android/pull/2192)
* [IMPROVEMENT] Speed up generated files/licenses checks. See [#2188](https://github.com/DataDog/dd-sdk-android/pull/2188)
* [IMPROVEMENT] Log Timber tag. See [#2202](https://github.com/DataDog/dd-sdk-android/pull/2202)
* [IMPROVEMENT] Make sure user properties are immutable when setUserInfo. See [#2203](https://github.com/DataDog/dd-sdk-android/pull/2203)
* [IMPROVEMENT] Add the integration tests for FeatureScope public API. See [#2209](https://github.com/DataDog/dd-sdk-android/pull/2209)
* [IMPROVEMENT] Include optional exception in Upload Status. See [#2221](https://github.com/DataDog/dd-sdk-android/pull/2221)
* [IMPROVEMENT] Create UploadSchedulerStrategy interface and default implementation. See [#2222](https://github.com/DataDog/dd-sdk-android/pull/2222)
* [IMPROVEMENT] Add configuration to set uploadSchedulerStrategy. See [#2224](https://github.com/DataDog/dd-sdk-android/pull/2224)
* [IMPROVEMENT] Update `kotlinx.ast` dependency. See [#2231](https://github.com/DataDog/dd-sdk-android/pull/2231)

# 2.12.1 / 2024-08-13

* [BUGFIX] RUM: Make no-op RUM monitor implementation returned by default to be `NoOpAdvancedRumMonitor`. See [#2185](https://github.com/DataDog/dd-sdk-android/pull/2185)

# 2.12.0 / 2024-07-30

* [FEATURE] Trace: Add the `SessionEndedMetric` into sdk core. See [#2090](https://github.com/DataDog/dd-sdk-android/pull/2090)
* [FEATURE] SessionReplay: Use the datastore for Session Replay resources. See [#2041](https://github.com/DataDog/dd-sdk-android/pull/2041)
* [FEATURE] Trace: Provide 128 bits support for the trace ids in the Tracing sdk. See [#2089](https://github.com/DataDog/dd-sdk-android/pull/2089)
* [FEATURE] SessionReplay: Add api to clear all datastore data. See [#2096](https://github.com/DataDog/dd-sdk-android/pull/2096)
* [FEATURE] SessionReplay: Add `CompoundButton` mapper. See [#2120](https://github.com/DataDog/dd-sdk-android/pull/2120)
* [FEATURE] SessionReplay: Add API to configure the Image Privacy. See [#2125](https://github.com/DataDog/dd-sdk-android/pull/2125)
* [FEATURE] Trace: Introduce the `TraceContextInjection` to handle sampling in distributed traces. See [#2111](https://github.com/DataDog/dd-sdk-android/pull/2111)
* [IMPROVEMENT] Trace: Improve unit tests in Session metrics. See [#2095](https://github.com/DataDog/dd-sdk-android/pull/2095)
* [IMPROVEMENT] SessionReplay: Fix flaky test in `SeekBarWireframeMapperTest`. See [#2099](https://github.com/DataDog/dd-sdk-android/pull/2099)
* [IMPROVEMENT] Trace: Fix the Okhttp Otel parent span feature when not using RUM. See [#2100](https://github.com/DataDog/dd-sdk-android/pull/2100)
* [IMPROVEMENT] SessionReplay: Fix units for dropped nodes. See [#2107](https://github.com/DataDog/dd-sdk-android/pull/2107)
* [IMPROVEMENT] SessionReplay: Add TLVFormat DataStore persistence. See [#2038](https://github.com/DataDog/dd-sdk-android/pull/2038)
* [IMPROVEMENT] InternalMetrics: Add sampling rate to internal metrics. See [#2108](https://github.com/DataDog/dd-sdk-android/pull/2108)
* [IMPROVEMENT] SessionReplay: Fix `RumSessionEnded` metric flaky test. See [#2114](https://github.com/DataDog/dd-sdk-android/pull/2114)
* [IMPROVEMENT] SessionReplay: Use `BackpressureExecutor` for SessionReplay event processing. See [#2116](https://github.com/DataDog/dd-sdk-android/pull/2116)
* [IMPROVEMENT] SessionReplay: Improve CheckableTextViewMapper. See [#2115](https://github.com/DataDog/dd-sdk-android/pull/2115)
* [IMPROVEMENT] SessionReplay: `SwitchCompat` mapper improvement. See [#2117](https://github.com/DataDog/dd-sdk-android/pull/2117)
* [IMPROVEMENT] RUM: Fix the racing condition in the `RotatingDnsResolver` logic. See [#2127](https://github.com/DataDog/dd-sdk-android/pull/2127)
* [IMPROVEMENT] RUM: Add request id in okhttp request. See [#2126](https://github.com/DataDog/dd-sdk-android/pull/2126)
* [IMPROVEMENT] Trace: Make sure network local spans have `kind:client` tag. See [#2136](https://github.com/DataDog/dd-sdk-android/pull/2136)
* [IMPROVEMENT] Core: Increase retry delay on DNS error. See [#2135](https://github.com/DataDog/dd-sdk-android/pull/2135)

# 2.11.0 / 2024-06-20

* [FEATURE] Trace: Bundle `dd-trace-core` code into the `dd-sdk-android-trace` module. See [#1907](https://github.com/DataDog/dd-sdk-android/pull/1907)
* [FEATURE] Trace: Provide the correct sampling priority for our Span events based on APM new rules. See [#1913](https://github.com/DataDog/dd-sdk-android/pull/1913)
* [FEATURE] Trace: Add the `CoreTracer` tests. See [#1924](https://github.com/DataDog/dd-sdk-android/pull/1924)
* [FEATURE] Trace: Provide core tracer logger implementation. See [#1953](https://github.com/DataDog/dd-sdk-android/pull/1953)
* [FEATURE] Trace: Provide the `bundleWithRum` capability for `OtelTracer`. See [#1960](https://github.com/DataDog/dd-sdk-android/pull/1960)
* [FEATURE] Trace: Provide the `DatadogContextStorage` for OpenTelemetry. See [#1970](https://github.com/DataDog/dd-sdk-android/pull/1970)
* [FEATURE] Trace: Provide Otel bundle with logs feature. See [#1979](https://github.com/DataDog/dd-sdk-android/pull/1979)
* [FEATURE] Trace: Setup the trace end tests environment for Otel API. See [#1983](https://github.com/DataDog/dd-sdk-android/pull/1983)
* [FEATURE] Trace: Add the `SpanLink` support for Otel API implementation. See [#1993](https://github.com/DataDog/dd-sdk-android/pull/1993)
* [FEATURE] Trace: Add the Otel API feature integration tests. See [#1995](https://github.com/DataDog/dd-sdk-android/pull/1995)
* [FEATURE] Trace: Report OpenTelemetry data in the configuration telemetry. See [#2006](https://github.com/DataDog/dd-sdk-android/pull/2006)
* [FEATURE] Trace: Extract OpenTelemetry support SDK into a dedicated module. See [#2021](https://github.com/DataDog/dd-sdk-android/pull/2021)
* [FEATURE] Trace: Setup the CI and Gradle tests for the new `dd-sdk-android-trace-otel` module. See [#2035](https://github.com/DataDog/dd-sdk-android/pull/2035)
* [FEATURE] Trace: Enable desugaring for sample and single-fit apps. See [#2036](https://github.com/DataDog/dd-sdk-android/pull/2036)
* [FEATURE] Session Replay: Add support for progress bars. See [#2047](https://github.com/DataDog/dd-sdk-android/pull/2047)
* [FEATURE] Trace: Add OpenTelemetry use case into the Wear sample app. See [#2068](https://github.com/DataDog/dd-sdk-android/pull/2068)
* [FEATURE] Trace: Add OpenTelemetry use case into the `vendor-lib` sample. See [#2069](https://github.com/DataDog/dd-sdk-android/pull/2069)
* [FEATURE] Trace: Add the OkHttp Otel extensions module. See [#2073](https://github.com/DataDog/dd-sdk-android/pull/2073)
* [FEATURE] Trace: `OtelTraceProvider.Builder`: introduce the trace rate limit property. See [#2086](https://github.com/DataDog/dd-sdk-android/pull/2086)
* **WARNING**: Existing `com.datadog.trace` package renamed to `com.datadog.legacy.trace`. `com.datadog.trace` package will contain new members, so update your imports accordingly.
* [BUGFIX] Session Replay: Fix time drift in `RecordedDataQueueHandler`. See [#2075](https://github.com/DataDog/dd-sdk-android/pull/2075)
* [IMPROVEMENT] Trace: Remove some unused IAST/CI Visibility classes. See [#2000](https://github.com/DataDog/dd-sdk-android/pull/2000)
* [IMPROVEMENT] Trace: Remove `moshi` dependency from trace module. See [#2003](https://github.com/DataDog/dd-sdk-android/pull/2003)
* [IMPROVEMENT] Fix some detekt issues. See [#2043](https://github.com/DataDog/dd-sdk-android/pull/2043)
* [IMPROVEMENT] Session Replay: Delegate `Drawable` copy to background thread. See [#2048](https://github.com/DataDog/dd-sdk-android/pull/2048)
* [IMPROVEMENT] Trace: Make `CoreTracer` code Java 7 compatible. See [#2051](https://github.com/DataDog/dd-sdk-android/pull/2051)
* [IMPROVEMENT] Session Replay: Improve telemetry from `RecordedDataQueueHandler`. See [#2053](https://github.com/DataDog/dd-sdk-android/pull/2053)
* [IMPROVEMENT] Global: Fix thread safety warnings. See [#2056](https://github.com/DataDog/dd-sdk-android/pull/2056)
* [IMPROVEMENT] Trace: Remove the `dd-sketches` dependency and related logic. See [#2062](https://github.com/DataDog/dd-sdk-android/pull/2062)
* [IMPROVEMENT] Trace: Fix the `jctools` Proguard rules. See [#2063](https://github.com/DataDog/dd-sdk-android/pull/2063)
* [IMPROVEMENT] Add ProGuard rules to sample app. See [#2067](https://github.com/DataDog/dd-sdk-android/pull/2067)
* [IMPROVEMENT] Session Replay: Improve `ButtonMapper`. See [#2070](https://github.com/DataDog/dd-sdk-android/pull/2070)
* [IMPROVEMENT] Trace: Remove some unused code from tracing module. See [#2079](https://github.com/DataDog/dd-sdk-android/pull/2079)
* [IMPROVEMENT] Trace: Add OpenTelemetry Proguard rules for compile-only annotations. See [#2080](https://github.com/DataDog/dd-sdk-android/pull/2080)
* [IMPROVEMENT] Trace: Fix the `CoreTracer` flaky tests. See [#2081](https://github.com/DataDog/dd-sdk-android/pull/2081)
* [IMPROVEMENT] Trace: Remove System and Environment config source in the `CoreTracer`. See [#2084](https://github.com/DataDog/dd-sdk-android/pull/2084)
* [IMPROVEMENT] Remove duplicated Proguard configuration in the sample app. See [#2088](https://github.com/DataDog/dd-sdk-android/pull/2088)
* [IMPROVEMENT] Session Replay: Granular telemetry sampling for mappers. See [#2087](https://github.com/DataDog/dd-sdk-android/pull/2087)
* [MAINTENANCE] Merge develop branch. See [#1948](https://github.com/DataDog/dd-sdk-android/pull/1948)
* [MAINTENANCE] Merge `develop` branch into `feature/otel-support` branch. See [#1998](https://github.com/DataDog/dd-sdk-android/pull/1998)
* [MAINTENANCE] Next dev iteration 2.11.0. See [#2050](https://github.com/DataDog/dd-sdk-android/pull/2050)
* [MAINTENANCE] Merge `release/2.10.0` branch into `develop` branch. See [#2054](https://github.com/DataDog/dd-sdk-android/pull/2054)
* [MAINTENANCE] Merge `develop` branch into `feature/otel-support` branch. See [#2058](https://github.com/DataDog/dd-sdk-android/pull/2058)
* [MAINTENANCE] Merge release `2.10.1` into `develop` branch. See [#2065](https://github.com/DataDog/dd-sdk-android/pull/2065)
* [MAINTENANCE] Merge develop branch. See [#2076](https://github.com/DataDog/dd-sdk-android/pull/2076)
* [MAINTENANCE] Merge Otel feature branch. See [#2077](https://github.com/DataDog/dd-sdk-android/pull/2077)

# 2.10.1 / 2024-05-30

* [IMPROVEMENT] Reduce Method Call Sample Rate. See [#2060](https://github.com/DataDog/dd-sdk-android/pull/2060)
* [IMPROVEMENT] Limit total telemetry events sent per session. See [#2061](https://github.com/DataDog/dd-sdk-android/pull/2061)

# 2.10.0 / 2024-05-23

* [FEATURE] Global: Add Method Call Telemetry. See [#1940](https://github.com/DataDog/dd-sdk-android/pull/1940)
* [FEATURE] Session Replay: Add support to the `Toolbar` in Session Replay. See [#2024](https://github.com/DataDog/dd-sdk-android/pull/2024)
* [IMPROVEMENT] Session Replay: Improve masking arch. See [#2011](https://github.com/DataDog/dd-sdk-android/pull/2011)
* [IMPROVEMENT] Session Replay: Simplify generic type in mappers. See [#2015](https://github.com/DataDog/dd-sdk-android/pull/2015)
* [IMPROVEMENT] Global: Support additional properties in Telemetry Error events. See [#2025](https://github.com/DataDog/dd-sdk-android/pull/2025)
* [IMPROVEMENT] Session Replay: Add telemetry on SR resources track. See [#2027](https://github.com/DataDog/dd-sdk-android/pull/2027)
* [IMPROVEMENT] Session Replay: Add telemetry to detect uncovered View/Drawable in Session Replay. See [#2028](https://github.com/DataDog/dd-sdk-android/pull/2028)
* [IMPROVEMENT] Session Replay: Improve `SeekBarMapper`. See [#2037](https://github.com/DataDog/dd-sdk-android/pull/2037)
* [IMPROVEMENT] RUM: Flag critical events in custom persistence. See [#2044](https://github.com/DataDog/dd-sdk-android/pull/2044)
* [IMPROVEMENT] Delegate Drawable copy to background thread. See [#2048](https://github.com/DataDog/dd-sdk-android/pull/2048)
* [MAINTENANCE] Next dev iteration. See [#2020](https://github.com/DataDog/dd-sdk-android/pull/2020)
* [MAINTENANCE] Merge release `2.9.0` into `develop` branch. See [#2023](https://github.com/DataDog/dd-sdk-android/pull/2023)
* [MAINTENANCE] Session Replay: Improve UT for SR Obfuscators. See [#2031](https://github.com/DataDog/dd-sdk-android/pull/2031)
* [MAINTENANCE] Create package name consistency rule. See [#2032](https://github.com/DataDog/dd-sdk-android/pull/2032)
* [MAINTENANCE] Session Replay: Improve the `TextViewMapper` unit tests. See [#2034](https://github.com/DataDog/dd-sdk-android/pull/2034)
* [MAINTENANCE] Fix KtLint version in `local_ci` script. See [#2039](https://github.com/DataDog/dd-sdk-android/pull/2039)
* [MAINTENANCE] Session Replay: Fix SR flaky test. See [#2042](https://github.com/DataDog/dd-sdk-android/pull/2042)
* [MAINTENANCE] Global: Update the Method Call metric usage. See [#2040](https://github.com/DataDog/dd-sdk-android/pull/2040)
* [MAINTENANCE] Update static analysis pipeline version. See [#2045](https://github.com/DataDog/dd-sdk-android/pull/2045)
* [MAINTENANCE] Fix flaky test regarding `PerformanceMeasure` sampling rate. See [#2046](https://github.com/DataDog/dd-sdk-android/pull/2046)

# 2.9.0 / 2024-05-02

* [BUGFIX] RUM: Prevent crash in `JankStats` listener. See [#1981](https://github.com/DataDog/dd-sdk-android/pull/1981)
* [BUGFIX] RUM: Unregister vital listeners when view is stopped. See [#2009](https://github.com/DataDog/dd-sdk-android/pull/2009)
* [BUGFIX] Core: Fix `ConcurrentModificationException` during features iteration. See [#2012](https://github.com/DataDog/dd-sdk-android/pull/2012)
* [IMPROVEMENT] RUM: Optimise `BatchFileOrchestator` performance. See [#1968](https://github.com/DataDog/dd-sdk-android/pull/1968)
* [IMPROVEMENT] Use custom naming for threads created inside SDK. See [#1987](https://github.com/DataDog/dd-sdk-android/pull/1987)
* [IMPROVEMENT] Synchronize SR info with webviews. See [#1990](https://github.com/DataDog/dd-sdk-android/pull/1990)
* [IMPROVEMENT] Core: Start sending batches immediately after feature is initialized. See [#1991](https://github.com/DataDog/dd-sdk-android/pull/1991)
* [IMRPOVEMENT] Create RUM Feature Integration Tests. See [#2004](https://github.com/DataDog/dd-sdk-android/pull/2004)
* [IMRROVEMENT] Make constructors of `DatadogSite` private. See [#2010](https://github.com/DataDog/dd-sdk-android/pull/2010)
* [IMRROVEMENT] Log warning about tag modification only once. See [#2017](https://github.com/DataDog/dd-sdk-android/pull/2017)
* [IMRROVEMENT] Add status code in user-facing message in case of `UnknownError` during batch upload. See [#2018](https://github.com/DataDog/dd-sdk-android/pull/2018)
* [MAINTENANCE] Next dev iteration. See [#1972](https://github.com/DataDog/dd-sdk-android/pull/1972)
* [MAINTENANCE] Remove non-ASCII characters from test names. See [#1973](https://github.com/DataDog/dd-sdk-android/pull/1973)
* [MAINTENANCE] Update Kotlin to 1.8.22, Gradle to 8.2.1, update related tooling. See [#1974](https://github.com/DataDog/dd-sdk-android/pull/1974)
* [MAINTENANCE] Merge `release/2.8.0` branch into `develop` branch. See [#1977](https://github.com/DataDog/dd-sdk-android/pull/1977)
* [MAINTENANCE] Switch to the Golden Base Image for Docker. See [#1982](https://github.com/DataDog/dd-sdk-android/pull/1982)
* [MAINTENANCE] Remove unused Maven Model dependency. See [#1989](https://github.com/DataDog/dd-sdk-android/pull/1989)
* [MAINTENANCE] Update testing ci steps to limit OOM and memory usage. See [#1986](https://github.com/DataDog/dd-sdk-android/pull/1986)
* [MAINTENANCE] Upload sample app to rum playground. See [#1994](https://github.com/DataDog/dd-sdk-android/pull/1994)
* [MAINTENANCE] Update copyright. See [#1992](https://github.com/DataDog/dd-sdk-android/pull/1992)
* [MAINTENANCE] Don't mark internal extension functions for 3rd party types as 3rd party. See [#1996](https://github.com/DataDog/dd-sdk-android/pull/1996)
* [MAINTENANCE] Use credentials for the right org. See [#1997](https://github.com/DataDog/dd-sdk-android/pull/1997)
* [MAINTENANCE] Update Detekt API version used to 1.23.0. See [#1988](https://github.com/DataDog/dd-sdk-android/pull/1988)
* [MAINTENANCE] Remove the usage of deprecated `TestConfig` constructor. See [#1999](https://github.com/DataDog/dd-sdk-android/pull/1999)
* [MAINTENANCE] Fix flakyness in SR unit tests. See [#2001](https://github.com/DataDog/dd-sdk-android/pull/2001)
* [MAINTENANCE] Remove legacy nightly tests. See [#2005](https://github.com/DataDog/dd-sdk-android/pull/2005)
* [MAINTENANCE] Redirect slack notif to mobile-sdk-ops channel. See [#2007](https://github.com/DataDog/dd-sdk-android/pull/2007)

# 2.8.0 / 2024-04-09

* [FEATURE] Add `buildId` to the RUM error and Log events. See [#1756](https://github.com/DataDog/dd-sdk-android/pull/1756)
* [FEATURE] WebView Session Replay: Implement WebView bridge getCapabilities. See [#1871](https://github.com/DataDog/dd-sdk-android/pull/1871)
* [FEATURE] RUM: Call RUM error mapper even for crashes. See [#1945](https://github.com/DataDog/dd-sdk-android/pull/1945)
* [FEATURE] RUM: Report time since the application start for crashes in RUM. See [#1961](https://github.com/DataDog/dd-sdk-android/pull/1961)
* [BUGFIX] RUM: Fix application startup time regression. See [#1935](https://github.com/DataDog/dd-sdk-android/pull/1935)
* [BUGFIX] Session Replay: Prevent crashing the host app in the `ViewOnDrawInterceptor`. See [#1951](https://github.com/DataDog/dd-sdk-android/pull/1951)
* [BUGFIX] Session Replay: Prevent crash in Canvas Wrapper. See [#1954](https://github.com/DataDog/dd-sdk-android/pull/1954)
* [BUGFIX] RUM: Safe getting of Intent extras. See [#1950](https://github.com/DataDog/dd-sdk-android/pull/1950)
* [BUGFIX] RUM: Don't traverse non-visible ViewGroups for searching user interaction targets. See [#1969](https://github.com/DataDog/dd-sdk-android/pull/1969)
* [IMPROVEMENT] WebView Session Replay: Introduce the `FeatureContextUpdateListener` API. See [#1829](https://github.com/DataDog/dd-sdk-android/pull/1829)
* [IMPROVEMENT] WebView Session Replay: Provide the parent container information for browser rum events. See [#1831](https://github.com/DataDog/dd-sdk-android/pull/1831)
* [IMPROVEMENT] WebView Session Replay: Detect full snapshot from WebView session replay. See [#1908](https://github.com/DataDog/dd-sdk-android/pull/1908)
* [IMPROVEMENT] Session Replay: Refactor and split classes. See [#1873](https://github.com/DataDog/dd-sdk-android/pull/1873)
* [IMPROVEMENT] WebView Session Replay: Keep WebView wireframe hidden. See [#1949](https://github.com/DataDog/dd-sdk-android/pull/1949)
* [IMPROVEMENT] Remove Runtime shutdown hook when SDK instance is stopped. See [#1956](https://github.com/DataDog/dd-sdk-android/pull/1956)
* [IMPROVEMENT] Fix message when writer is NoOp. See [#1963](https://github.com/DataDog/dd-sdk-android/pull/1963)
* [IMPROVEMENT] Global: Make sure `error.threads` always have content from `error.stack`. See [#1964](https://github.com/DataDog/dd-sdk-android/pull/1964)
* [MAINTENANCE] Merge develop branch. See [#1849](https://github.com/DataDog/dd-sdk-android/pull/1849)
* [MAINTENANCE] Merge develop. See [#1915](https://github.com/DataDog/dd-sdk-android/pull/1915)
* [MAINTENANCE] Merge develop into Session Replay WebView feature branch. See [#1917](https://github.com/DataDog/dd-sdk-android/pull/1917)
* [MAINTENANCE] Merge develop into `feature/sr-webview`. See [#1922](https://github.com/DataDog/dd-sdk-android/pull/1922)
* [MAINTENANCE] Next dev iteration. See [#1928](https://github.com/DataDog/dd-sdk-android/pull/1928)
* [MAINTENANCE] Merge release 2.7.0 into `develop` branch. See [#1930](https://github.com/DataDog/dd-sdk-android/pull/1930)
* [MAINTENANCE] Address some flaky tests. See [#1934](https://github.com/DataDog/dd-sdk-android/pull/1934)
* [MAINTENANCE] Add a test for the safe events serialization produced by `RumViewScope` in multi-threaded environment. See [#1933](https://github.com/DataDog/dd-sdk-android/pull/1933)
* [MAINTENANCE] Fix mime type for nightly tests. See [#1936](https://github.com/DataDog/dd-sdk-android/pull/1936)
* [MAINTENANCE] Disable some Session Replay integration tests temporarily due to flakiness. See [#1941](https://github.com/DataDog/dd-sdk-android/pull/1941)
* [MAINTENANCE] Merge 2.7.1 on develop. See [#1947](https://github.com/DataDog/dd-sdk-android/pull/1947)
* [MAINTENANCE] Improve TODO detekt rule. See [#1955](https://github.com/DataDog/dd-sdk-android/pull/1955)
* [MAINTENANCE] Disable flaky Session Replay test. See [#1957](https://github.com/DataDog/dd-sdk-android/pull/1957)
* [MAINTENANCE] Merge develop. See [#1958](https://github.com/DataDog/dd-sdk-android/pull/1958)
* [MAINTENANCE] Merge `feature/sr-web-view-support`. See [#1959](https://github.com/DataDog/dd-sdk-android/pull/1959)
* [MAINTENANCE] Fix flaky `TodoWithoutTask` tests. See [#1962](https://github.com/DataDog/dd-sdk-android/pull/1962)
* [MAINTENANCE] Fix flaky `DatadogCore` test. See [#1965](https://github.com/DataDog/dd-sdk-android/pull/1965)
* [MAINTENANCE] Update actions for running CodeQL workflow. See [#1966](https://github.com/DataDog/dd-sdk-android/pull/1966)
* [MAINTENANCE] Fix flaky tests. See [#1967](https://github.com/DataDog/dd-sdk-android/pull/1967)

# 2.7.1 / 2024-03-27

* [BUGFIX] RUM: Improve adding Feature Flag evaluation(s) performance.
  See [#1932](https://github.com/DataDog/dd-sdk-android/pull/1932)
* [MAINTENANCE] Core: add a BackPressure strategy to limit the load on background threads and get notified when capacity is reached.
  See [#1938](https://github.com/DataDog/dd-sdk-android/pull/1938) and [#1939](https://github.com/DataDog/dd-sdk-android/pull/1939)

# 2.7.0 / 2024-03-21

* [FEATURE] Session Replay: Add a request builder for resources. See [#1827](https://github.com/DataDog/dd-sdk-android/pull/1827)
* [FEATURE] Session Replay: Add Resources feature. See [#1840](https://github.com/DataDog/dd-sdk-android/pull/1840)
* [FEATURE] Session Replay: Implement resource capture during traversal. See [#1854](https://github.com/DataDog/dd-sdk-android/pull/1854)
* [FEATURE] Add `source_type` when sent from cross platform logs. See [#1895](https://github.com/DataDog/dd-sdk-android/pull/1895)
* [FEATURE] Session Replay: Enable Resource Endpoint by default. See [#1858](https://github.com/DataDog/dd-sdk-android/pull/1858)
* [FEATURE] Logs: Add support for global attributes on logs. See [#1900](https://github.com/DataDog/dd-sdk-android/pull/1900)
* [FEATURE] RUM: Allow setting custom error fingerprint. See [#1911](https://github.com/DataDog/dd-sdk-android/pull/1911)
* [FEATURE] RUM: Report all threads for non-fatal ANRs. See [#1912](https://github.com/DataDog/dd-sdk-android/pull/1912)
* [FEATURE] RUM: Report fatal ANRs. See [#1909](https://github.com/DataDog/dd-sdk-android/pull/1909)
* [BUGFIX] Session Replay: Avoid crash when `applicationContext` is `null`. See [#1864](https://github.com/DataDog/dd-sdk-android/pull/1864)
* [BUGFIX] Session Replay: Fix image resizing issue. See [#1897](https://github.com/DataDog/dd-sdk-android/pull/1897)
* [BUGFIX] Fix typo in source type. See [#1904](https://github.com/DataDog/dd-sdk-android/pull/1904)
* [BUGFIX] RUM: Prevent `ConcurrentModificationException` when reading feature flags. See [#1925](https://github.com/DataDog/dd-sdk-android/pull/1925)
* [IMPROVEMENT] RUM: Disable non-fatal ANR reporting by default. See [#1914](https://github.com/DataDog/dd-sdk-android/pull/1914)
* [IMPROVEMENT] RUM: Introduce `error.category` attribute for exceptions, categorize ANRs separately. See [#1918](https://github.com/DataDog/dd-sdk-android/pull/1918)
* [MAINTENANCE] Next dev iteration. See [#1861](https://github.com/DataDog/dd-sdk-android/pull/1861)
* [MAINTENANCE] Merge `release/2.6.0` in `develop`. See [#1862](https://github.com/DataDog/dd-sdk-android/pull/1862)
* [MAINTENANCE] Merge `release/2.6.1` changes into `develop` branch. See [#1868](https://github.com/DataDog/dd-sdk-android/pull/1868)
* [MAINTENANCE] Update telemetry schema. See [#1874](https://github.com/DataDog/dd-sdk-android/pull/1874)
* [MAINTENANCE] Merge Hotfix 2.6.2. See [#1890](https://github.com/DataDog/dd-sdk-android/pull/1890)
* [MAINTENANCE] Add signed commits requirement to `CONTRIBUTING.md`. See [#1905](https://github.com/DataDog/dd-sdk-android/pull/1905)
* [MAINTENANCE] Session Replay: Cleanup SR code. See [#1910](https://github.com/DataDog/dd-sdk-android/pull/1910)
* [MAINTENANCE] Session Replay: Fix integration tests post Session Replay refactoring. See [#1916](https://github.com/DataDog/dd-sdk-android/pull/1916)
* [MAINTENANCE] Session Replay: Fix `SrImageButtonsMaskUserInputTest`. See [#1920](https://github.com/DataDog/dd-sdk-android/pull/1920)
* [MAINTENANCE] Adjust `ktlint` formatting rules. See [#1919](https://github.com/DataDog/dd-sdk-android/pull/1919)
* [MAINTENANCE] Fix formatting. See [#1921](https://github.com/DataDog/dd-sdk-android/pull/1921)

# 2.6.2 / 2024-02-23

* [BUGFIX] RUM: Fix crash in frame rate vital detection. See [#1872](https://github.com/DataDog/dd-sdk-android/pull/1872)

# 2.6.1 / 2024-02-21

* [BUGFIX] RUM: Fix missing source in telemetry json schema. See [#1865](https://github.com/DataDog/dd-sdk-android/pull/1865)
* [MAINTENANCE] RUM: Remove stale json schema file. See [#1866](https://github.com/DataDog/dd-sdk-android/pull/1866)

# 2.6.0 / 2024-02-19

* [FEATURE] RUM\Logs: Report all threads in case of crash. See [#1848](https://github.com/DataDog/dd-sdk-android/pull/1848)
* [BUGFIX] RUM: Make a copy of attributes before passing them to RUM event. See [#1830](https://github.com/DataDog/dd-sdk-android/pull/1830)
* [BUGFIX] Session Replay: Add traversal flag to snapshot items. See [#1837](https://github.com/DataDog/dd-sdk-android/pull/1837)
* [BUGFIX] Drop batch telemetry where duration or age have negative values. See [#1850](https://github.com/DataDog/dd-sdk-android/pull/1850)
* [BUGFIX] RUM: Do not update RUM View global properties after the view is stopped. See [#1851](https://github.com/DataDog/dd-sdk-android/pull/1851)
* [IMPROVEMENT] RUM: Improve vital support for higher refresh rate devices. See [#1806](https://github.com/DataDog/dd-sdk-android/pull/1806)
* [IMPROVEMENT] RUM: Add more HTTP methods to RUM. See [#1826](https://github.com/DataDog/dd-sdk-android/pull/1826)
* [IMPROVEMENT] RUM: Start session when RUM is initialized. See [#1832](https://github.com/DataDog/dd-sdk-android/pull/1832)
* [IMPROVEMENT] RUM: Add new error source types to RUM schema. See [#1855](https://github.com/DataDog/dd-sdk-android/pull/1855)
* [IMPROVEMENT] RUM: Set `source_type` on native crashes to `ndk`. See [#1856](https://github.com/DataDog/dd-sdk-android/pull/1856)
* [MAINTENANCE] Next dev iteration 2.6.0. See [#1823](https://github.com/DataDog/dd-sdk-android/pull/1823)
* [MAINTENANCE] Merge `release/2.5.0` branch into `develop` branch. See [#1825](https://github.com/DataDog/dd-sdk-android/pull/1825)
* [MAINTENANCE] Update RUM Schema. See [#1828](https://github.com/DataDog/dd-sdk-android/pull/1828)
* [MAINTENANCE] Merge 2.5.1 into develop. See [#1842](https://github.com/DataDog/dd-sdk-android/pull/1842)
* [MAINTENANCE] Introduce github issue forms. See [#1852](https://github.com/DataDog/dd-sdk-android/pull/1852)

# 2.5.1 / 2024-01-24

* [BUGFIX] RUM: Prevent crash due to concurrent modification of custom attributes. See [#1838](https://github.com/DataDog/dd-sdk-android/pull/1838)

# 2.5.0 / 2024-01-15

* [FEATURE] Add accessor for current session id. See [#1810](https://github.com/DataDog/dd-sdk-android/pull/1810)
* [BUGFIX] Session Replay: Enable recording session if first RUM message happened before init. See [#1777](https://github.com/DataDog/dd-sdk-android/pull/1777)
* [BUGFIX] RUM: Fix view url in case of `NavigationViewTrackingStrategy` usage. See [#1791](https://github.com/DataDog/dd-sdk-android/pull/1791)
* [BUGFIX] Session Replay: Fix `ConcurrentModificationException` in `BitmapPool`. See [#1798](https://github.com/DataDog/dd-sdk-android/pull/1798)
* [BUGFIX] RUM: Use internal key for View Scopes. See [#1812](https://github.com/DataDog/dd-sdk-android/pull/1812)
* [BUGFIX] `getCurrentSessionId` returns correct value. See [#1817](https://github.com/DataDog/dd-sdk-android/pull/1817)
* [IMPROVEMENT] RUM: Better handling of event write errors in RUM. See [#1766](https://github.com/DataDog/dd-sdk-android/pull/1766)
* [IMPROVEMENT] Single Feature Integration Tests: Trace. See [#1786](https://github.com/DataDog/dd-sdk-android/pull/1786)
* [IMPROVEMENT] Optimize response body length reporting in OkHttp instrumentation. See [#1790](https://github.com/DataDog/dd-sdk-android/pull/1790)
* [IMPROVEMENT] RUM/Synthetics: Make synthetics logs more verbose. See [#1813](https://github.com/DataDog/dd-sdk-android/pull/1813)
* [IMPROVEMENT] Prevent false positive warning. See [#1815](https://github.com/DataDog/dd-sdk-android/pull/1815)
* [IMPROVEMENT] RUM: Safe serialization of user-provided attributes. See [#1818](https://github.com/DataDog/dd-sdk-android/pull/1818)
* [IMPROVEMENT] RUM: Add additional status codes as retryable. See [#1819](https://github.com/DataDog/dd-sdk-android/pull/1819)
* [MAINTENANCE] Merge `release/2.4.0` into `develop` branch. See [#1784](https://github.com/DataDog/dd-sdk-android/pull/1784)
* [MAINTENANCE] Add delay before executors are flushed and stopped in nightly tests. See [#1783](https://github.com/DataDog/dd-sdk-android/pull/1783)
* [MAINTENANCE] Upgrade shared CI pipeline. See [#1789](https://github.com/DataDog/dd-sdk-android/pull/1789)
* [MAINTENANCE] Add telemetry point for null file content. See [#1792](https://github.com/DataDog/dd-sdk-android/pull/1792)
* [MAINTENANCE] RUM: Migrate Realm from KAPT to KSP. See [#1794](https://github.com/DataDog/dd-sdk-android/pull/1794)
* [MAINTENANCE] Fix OOM in CI jobs. See [#1796](https://github.com/DataDog/dd-sdk-android/pull/1796)
* [MAINTENANCE] Increase wait time in NightlyTestRule. See [#1799](https://github.com/DataDog/dd-sdk-android/pull/1799)
* [MAINTENANCE] Use Datadog Agent 1.26.1. See [#1800](https://github.com/DataDog/dd-sdk-android/pull/1800)
* [MAINTENANCE] Move reading `BUILDENV_HOST_IP` variable to the job script definition. See [#1801](https://github.com/DataDog/dd-sdk-android/pull/1801)
* [MAINTENANCE] Use automatic Gradle daemon instrumentation with CI Visibility instead of manual test tasks instrumentation. See [#1804](https://github.com/DataDog/dd-sdk-android/pull/1804)

# 2.4.0 / 2023-12-21

* [FEATURE] Global: Create `PersistenceStrategy` interface. See [#1745](https://github.com/DataDog/dd-sdk-android/pull/1745)
* [FEATURE] Global: Let customer set custom persistence strategy in configuration. See [#1746](https://github.com/DataDog/dd-sdk-android/pull/1746)
* [FEATURE] Global: Implement `AbstractStorage`. See [#1747](https://github.com/DataDog/dd-sdk-android/pull/1747)
* [FEATURE] Global: Use `AbstractStorage` when custom persistence strategy provided. See [#1748](https://github.com/DataDog/dd-sdk-android/pull/1748)
* [FEATURE] RUM: Print RUM app, session and view ID in LogCat. See [#1760](https://github.com/DataDog/dd-sdk-android/pull/1760)
* [BUGFIX] Session Replay: Fix duplicate wireframes issue. See [#1761](https://github.com/DataDog/dd-sdk-android/pull/1761)
* [BUGFIX] Global: Fix `ConcurrentModificationException` during `ConsentAwareStorage.dropAll` call. See [#1764](https://github.com/DataDog/dd-sdk-android/pull/1764)
* [BUGFIX] RUM: Convert pending resource to pending error when Resource scope completes with an error. See [#1776](https://github.com/DataDog/dd-sdk-android/pull/1776)
* [BUGFIX] RUM: Fix leak caused by repeated calls to `WeakReference.get()`. See [#1779](https://github.com/DataDog/dd-sdk-android/pull/1779)
* [IMPROVEMENT] Session Replay: Add `resourceId` to `ImageWireframe`. See [#1690](https://github.com/DataDog/dd-sdk-android/pull/1690)
* [IMPROVEMENT] `Logger` integration tests. See [#1735](https://github.com/DataDog/dd-sdk-android/pull/1735)
* [IMPROVEMENT] Add regression test for `Gson#toString` method. See [#1742](https://github.com/DataDog/dd-sdk-android/pull/1742)
* [IMPROVEMENT] Create Stub Core module. See [#1740](https://github.com/DataDog/dd-sdk-android/pull/1740)
* [IMPROVEMENT] Fix flaky test in `WireframeUtils`. See [#1743](https://github.com/DataDog/dd-sdk-android/pull/1743)
* [IMPROVEMENT] Session Replay: Remove `resourceId` field from e2e payloads. See [#1754](https://github.com/DataDog/dd-sdk-android/pull/1754)
* [IMPROVEMENT] RUM: Add session start reason to events. See [#1755](https://github.com/DataDog/dd-sdk-android/pull/1755)
* [IMPROVEMENT] Session Replay: Open text masking classes for extension. See [#1757](https://github.com/DataDog/dd-sdk-android/pull/1757)
* [IMPROVEMENT] Tracing: Update RUM attributes in spans. See [#1758](https://github.com/DataDog/dd-sdk-android/pull/1758)
* [IMPROVEMENT] Add the synchronous equivalent of `readNextBatch` and `confirmBatchRead` in Storage API. See [#1768](https://github.com/DataDog/dd-sdk-android/pull/1768)
* [IMPROVEMENT] Add all Logs Feature integration tests. See [#1769](https://github.com/DataDog/dd-sdk-android/pull/1769)
* [IMPROVEMENT] Remove the v1 data upload components. See [#1774](https://github.com/DataDog/dd-sdk-android/pull/1774)
* [IMPROVEMENT] Add text overflow examples in sample app. See [#1775](https://github.com/DataDog/dd-sdk-android/pull/1775)
* [IMPROVEMENT] Remove data store/upload config from feature configuration. See [#1778](https://github.com/DataDog/dd-sdk-android/pull/1778)
* [MAINTENANCE] Bump dev version to 2.4.0. See [#1738](https://github.com/DataDog/dd-sdk-android/pull/1738)
* [MAINTENANCE] Merge `release/2.3.0` branch into `develop` branch. See [#1739](https://github.com/DataDog/dd-sdk-android/pull/1739)
* [MAINTENANCE] Update RUM schema. See [#1752](https://github.com/DataDog/dd-sdk-android/pull/1752)
* [MAINTENANCE] Remove obsolete integration tests. See [#1770](https://github.com/DataDog/dd-sdk-android/pull/1770)
* [MAINTENANCE] Update obsolete nightly logs test. See [#1771](https://github.com/DataDog/dd-sdk-android/pull/1771)
* [MAINTENANCE] Add artifacts in Gitlab test jobs. See [#1772](https://github.com/DataDog/dd-sdk-android/pull/1772)
* [DOCS] Mention `DatadogTree` in README.md. See [#1744](https://github.com/DataDog/dd-sdk-android/pull/1744)

# 2.3.0 / 2023-11-21

* [FEATURE] Global: Support returning event metadata to the readers. See [#1670](https://github.com/DataDog/dd-sdk-android/pull/1670)
* [FEATURE] Add mapper interface for traversing all children. See [#1684](https://github.com/DataDog/dd-sdk-android/pull/1684)
* [FEATURE] Global: Introduce the `BatchProcessingLevel` API. See [#1686](https://github.com/DataDog/dd-sdk-android/pull/1686)
* [FEATURE] Session Replay: Support `ImageView` views. See [#1677](https://github.com/DataDog/dd-sdk-android/pull/1677)
* [FEATURE] RUM: Create a `SetSyntheticsTestAttribute` event. See [#1714](https://github.com/DataDog/dd-sdk-android/pull/1714)
* [FEATURE] Add synthetics information to the RUM Context. See [#1715](https://github.com/DataDog/dd-sdk-android/pull/1715)
* [FEATURE] Store the synthetics test info in the RUM Context. See [#1716](https://github.com/DataDog/dd-sdk-android/pull/1716)
* [FEATURE] Add synthetics info to RUM Views. See [#1717](https://github.com/DataDog/dd-sdk-android/pull/1717)
* [FEATURE] Add synthetics info to RUM Actions. See [#1718](https://github.com/DataDog/dd-sdk-android/pull/1718)
* [FEATURE] Add synthetics info to RUM Errors. See [#1719](https://github.com/DataDog/dd-sdk-android/pull/1719)
* [FEATURE] Add synthetics info to RUM Resources. See [#1720](https://github.com/DataDog/dd-sdk-android/pull/1720)
* [FEATURE] Add synthetics info to RUM Long Tasks. See [#1721](https://github.com/DataDog/dd-sdk-android/pull/1721)
* [FEATURE] RUM: Track synthetics info from activity extras. See [#1722](https://github.com/DataDog/dd-sdk-android/pull/1722)
* [BUGFIX] Fix the issue of missing cpu/memory info with RUM view events. See [#1693](https://github.com/DataDog/dd-sdk-android/pull/1693)
* [BUGFIX] Fix batch processing level reporting in core configuration telemetry. See [#1698](https://github.com/DataDog/dd-sdk-android/pull/1698)
* [BUGFIX] Unregister RUM monitor when associated RUM feature is stopped. See [#1725](https://github.com/DataDog/dd-sdk-android/pull/1725)
* [BUGFIX] Session Replay: Generate wireframe IDs as 32bit integer. See [#1736](https://github.com/DataDog/dd-sdk-android/pull/1736)
* [IMPROVEMENT] Unit test to confirm Session Replay records order is kept when having same timestamps. See [#1659](https://github.com/DataDog/dd-sdk-android/pull/1659)
* [IMPROVEMENT] Global: Handle Android Strict Mode. See [#1663](https://github.com/DataDog/dd-sdk-android/pull/1663)
* [IMPROVEMENT] Make sure we use try-locks in our NDK signal catcher. See [#1665](https://github.com/DataDog/dd-sdk-android/pull/1665)
* [IMPROVEMENT] RUM: Introduce view event filtering in upload pipeline, remove view event throttling in write pipeline. See [#1678](https://github.com/DataDog/dd-sdk-android/pull/1678)
* [IMPROVEMENT] Make NDK stack traces more standard. See [#1683](https://github.com/DataDog/dd-sdk-android/pull/1683)
* [IMPROVEMENT] Have more consistent results when using the load picture sample screen. See [#1692](https://github.com/DataDog/dd-sdk-android/pull/1692)
* [IMPROVEMENT] Add the `batchProcessingLevel` value to the Configuration Telemetry. See [#1691](https://github.com/DataDog/dd-sdk-android/pull/1691)
* [IMPROVEMENT] Tracing: Update default propagation style from `Datadog` to `Datadog`+`TraceContext`. See [#1696](https://github.com/DataDog/dd-sdk-android/pull/1696)
* [IMPROVEMENT] Tracing: Use `tracestate` header to supply vendor-specific information. See [#1694](https://github.com/DataDog/dd-sdk-android/pull/1694)
* [IMPROVEMENT] Global: Lower the upload frequency and batch size enum values. See [#1733](https://github.com/DataDog/dd-sdk-android/pull/1733)
* [MAINTENANCE] Prepare release 2.2.0. See [#1650](https://github.com/DataDog/dd-sdk-android/pull/1650)
* [MAINTENANCE] Next dev iteration. See [#1651](https://github.com/DataDog/dd-sdk-android/pull/1651)
* [MAINTENANCE] Merge release 2.2.0 branch into develop. See [#1657](https://github.com/DataDog/dd-sdk-android/pull/1657)
* [MAINTENANCE] Fix Session Replay functional tests payloads after develop rollback. See [#1660](https://github.com/DataDog/dd-sdk-android/pull/1660)
* [MAINTENANCE] Create core `testFixtures` source set. See [#1666](https://github.com/DataDog/dd-sdk-android/pull/1666)
* [MAINTENANCE] Refactor shared android library build script. See [#1667](https://github.com/DataDog/dd-sdk-android/pull/1667)
* [MAINTENANCE] Let all modules use the shared fixtures. See [#1668](https://github.com/DataDog/dd-sdk-android/pull/1668)
* [MAINTENANCE] Update testing conventions. See [#1661](https://github.com/DataDog/dd-sdk-android/pull/1661)
* [MAINTENANCE] Disable warning as errors locally. See [#1664](https://github.com/DataDog/dd-sdk-android/pull/1664)
* [MAINTENANCE] Add test pyramid scaffolding. See [#1674](https://github.com/DataDog/dd-sdk-android/pull/1674)
* [MAINTENANCE] Share `RawBatchEvent` forgery for tests between the modules. See [#1680](https://github.com/DataDog/dd-sdk-android/pull/1680)
* [MAINTENANCE] Calculate API coverage. See [#1681](https://github.com/DataDog/dd-sdk-android/pull/1681)
* [MAINTENANCE] Improve `LogsFragment` in sample app. See [#1685](https://github.com/DataDog/dd-sdk-android/pull/1685)
* [MAINTENANCE] Add CI task to update E2E sample app. See [#1688](https://github.com/DataDog/dd-sdk-android/pull/1688)
* [MAINTENANCE] Include `rum-mobile-android` as codeowner. See [#1695](https://github.com/DataDog/dd-sdk-android/pull/1695)
* [MAINTENANCE] Fix flaky test in `WebViewRumEventConsumerTest`. See [#1724](https://github.com/DataDog/dd-sdk-android/pull/1724)
* [MAINTENANCE] Fix flaky test in RumEventDeserializer. See [#1727](https://github.com/DataDog/dd-sdk-android/pull/1727)
* [MAINTENANCE] Fix flaky test in DatadogContextProvider. See [#1726](https://github.com/DataDog/dd-sdk-android/pull/1726)
* [MAINTENANCE] Fix flaky test in `TelemetryEventHandlerTest`. See [#1729](https://github.com/DataDog/dd-sdk-android/pull/1729)
* [MAINTENANCE] Fix flaky test in `BatchFileOrchestratorTest`. See [#1732](https://github.com/DataDog/dd-sdk-android/pull/1732)
* [MAINTENANCE] Reduce noise in logs when building the project. See [#1731](https://github.com/DataDog/dd-sdk-android/pull/1731)
* [MAINTENANCE] Fix flaky test in `MainLooperLongTaskStrategyTest`. See [#1730](https://github.com/DataDog/dd-sdk-android/pull/1730)
* [MAINTENANCE] Create `SDKCore` stub classes. See [#1734](https://github.com/DataDog/dd-sdk-android/pull/1734)

# 2.2.0 / 2023-10-04

* [FEATURE] Session Replay: Serialize TextViews/Buttons to base64. See [#1592](https://github.com/DataDog/dd-sdk-android/pull/1592)
* [FEATURE] WebView Tracking: Add sampler to `WebViewLogEventConsumer`. See [#1629](https://github.com/DataDog/dd-sdk-android/pull/1629)
* [FEATURE] RUM: Add cross platform GraphQL attributes. See [#1631](https://github.com/DataDog/dd-sdk-android/pull/1631)
* [FEATURE] Trace: Add `networkInfoEnabled` option in `TraceConfiguration`. See [#1636](https://github.com/DataDog/dd-sdk-android/pull/1636)
* [FEATURE] Logs: Add `isEnabled` to Logs. See [#1648](https://github.com/DataDog/dd-sdk-android/pull/1648)
* [BUGFIX] Session Replay: Fix `RippleDrawables`. See [#1600](https://github.com/DataDog/dd-sdk-android/pull/1600)
* [BUGFIX] Session Replay: Fix Base64 issues with multithreading. See [#1613](https://github.com/DataDog/dd-sdk-android/pull/1613)
* [BUGFIX] RUM: Treat scroll on non-scrollable view as tap. See [#1622](https://github.com/DataDog/dd-sdk-android/pull/1622)
* [BUGFIX] Trace: Fix `PendingTrace` `ConcurrentModificationException`. See [#1623](https://github.com/DataDog/dd-sdk-android/pull/1623)
* [BUGFIX] RUM: Propagate session state and view type as Strings. See [#1625](https://github.com/DataDog/dd-sdk-android/pull/1625)
* [BUGFIX] Fix the WebView fragment in sample app. See [#1627](https://github.com/DataDog/dd-sdk-android/pull/1627)
* [BUGFIX] RUM: Prevent NPE in `GestureListener`. See [#1634](https://github.com/DataDog/dd-sdk-android/pull/1634)
* [BUGFIX] RUM: Fix duplicate views in `MixedViewTrackingStrategy`. See [#1639](https://github.com/DataDog/dd-sdk-android/pull/1639)
* [BUGFIX] Telemetry: Fix the batch duration value in `batch_close` telemetry event. See [#1633](https://github.com/DataDog/dd-sdk-android/pull/1633)
* [BUGFIX] Global: Make `FeatureFileOrchesrator` use file persistence config created from user/feature settings. See [#1643](https://github.com/DataDog/dd-sdk-android/pull/1643)
* [BUGFIX] Telemetry: Fix RegEx in `FeatureFileOrchestrator` to resolve file consent type. See [#1645](https://github.com/DataDog/dd-sdk-android/pull/1645)
* [IMPROVEMENT] Session Replay: Base64 Caching Mechanism. See [#1534](https://github.com/DataDog/dd-sdk-android/pull/1534)
* [IMPROVEMENT] Session Replay: Implement bitmap downscaling. See [#1546](https://github.com/DataDog/dd-sdk-android/pull/1546)
* [IMPROVEMENT] Session Replay: Implement pool of reusable bitmaps. See [#1554](https://github.com/DataDog/dd-sdk-android/pull/1554)
* [IMPROVEMENT] Session Replay: Refactor caches from singletons to class instances. See [#1564](https://github.com/DataDog/dd-sdk-android/pull/1564)
* [IMPROVEMENT] Session Replay: Optimize bitmap processing. See [#1576](https://github.com/DataDog/dd-sdk-android/pull/1576)
* [IMPROVEMENT] Session Replay: Add the Session Replay functional tests for sensitive input fields. See [#1601](https://github.com/DataDog/dd-sdk-android/pull/1601)
* [IMPROVEMENT] Session Replay: Add the Session Replay functional tests for checkboxes and radiobuttons. See [#1609](https://github.com/DataDog/dd-sdk-android/pull/1609)
* [IMPROVEMENT] Add sample showing how to listen to memory events. See [#1621](https://github.com/DataDog/dd-sdk-android/pull/1621))
* [IMPROVEMENT] WebView Tracking: Only send Webview RUM events when Native Session exists and is tracked. See [#1626](https://github.com/DataDog/dd-sdk-android/pull/1626)
* [IMPROVEMENT] Session Replay: Fix the async image loading logic inside the Session Replay view mappers. See [#1619](https://github.com/DataDog/dd-sdk-android/pull/1619)
* [IMPROVEMENT] RUM: Let exceptions from `Window.Callback` to propagate. See [#1632](https://github.com/DataDog/dd-sdk-android/pull/1632)
* [IMPROVEMENT] Session Replay: Add Session Replay functional tests for `ImageButtons` and `ImageViews`. See [#1630](https://github.com/DataDog/dd-sdk-android/pull/1630)
* [IMPROVEMENT] Trace: Make network info optional in span schema. See [#1635](https://github.com/DataDog/dd-sdk-android/pull/1635)
* [IMPROVEMENT] Trace: Use `networkInfoEnabled` to serialize or not network info in spans. See [#1637](https://github.com/DataDog/dd-sdk-android/pull/1637)
* [IMPROVEMENT] Telemetry: Add more information into the batch telemetry. See [#1641](https://github.com/DataDog/dd-sdk-android/pull/1641)
* [IMPROVEMENT] Session Replay: Implement heuristic image classification. See [#1640](https://github.com/DataDog/dd-sdk-android/pull/1640)
* [IMPROVEMENT] Global: `DataUploadWorker` is scheduled every time and on non-roaming network. See [#1647](https://github.com/DataDog/dd-sdk-android/pull/1647)
* [IMPROVEMENT] RUM: Use enum for HTTP method parameter of `RumMonitor#startResource API`. See [#1653](https://github.com/DataDog/dd-sdk-android/pull/1653)
* [MAINTENANCE] Align the Base64 feature branch with develop. See [#1594](https://github.com/DataDog/dd-sdk-android/pull/1594)
* [MAINTENANCE] Integrate latest changes from develop into base64 feature. See [#1599](https://github.com/DataDog/dd-sdk-android/pull/1599)
* [MAINTENANCE] Base64 feature branch integration. See [#1597](https://github.com/DataDog/dd-sdk-android/pull/1597)
* [MAINTENANCE] Session Replay: Implement the Session Replay payloads update `local_ci` task. See [#1598](https://github.com/DataDog/dd-sdk-android/pull/1598)
* [MAINTENANCE] Fix Android Studio 'Rebuild Project'. See [#1602](https://github.com/DataDog/dd-sdk-android/pull/1602)
* [MAINTENANCE] Next dev iteration 2.2.0. See [#1604](https://github.com/DataDog/dd-sdk-android/pull/1604)
* [MAINTENANCE] Merge release 2.1.0 into develop branch. See [#1607](https://github.com/DataDog/dd-sdk-android/pull/1607)
* [MAINTENANCE] Use shared Android Lint check. See [#1608](https://github.com/DataDog/dd-sdk-android/pull/1608)
* [MAINTENANCE] Provide session replay data in configuration telemetry. See [#1611](https://github.com/DataDog/dd-sdk-android/pull/1611)
* [MAINTENANCE] Fix unit test issues caused by git merge. See [#1618](https://github.com/DataDog/dd-sdk-android/pull/1618)
* [MAINTENANCE] Session Replay: Update functional tests due to `ImageView` support. See [#1646](https://github.com/DataDog/dd-sdk-android/pull/1646)
* [MAINTENANCE] Target Android 14 (API 34). See [#1649](https://github.com/DataDog/dd-sdk-android/pull/1649)

# 2.1.0 / 2023-09-07

* [BUGFIX] Session Replay: Do not resolve `WindowManager` from `Application` context. See [#1558](https://github.com/DataDog/dd-sdk-android/pull/1558)
* [BUGFIX] RUM: Report `ApplicationLaunch` view even if first RUM event is not interaction. See [#1591](https://github.com/DataDog/dd-sdk-android/pull/1591)
* [BUGFIX] RUM: Fix crash when disabling `JankStats` tracking. See [#1596](https://github.com/DataDog/dd-sdk-android/pull/1596)
* [IMPROVEMENT] RUM: Add sample rate to reported RUM events. See [#1566](https://github.com/DataDog/dd-sdk-android/pull/1566)
* [IMPROVEMENT] Session Replay: Remove the query parameters from SR requests. See [#1568](https://github.com/DataDog/dd-sdk-android/pull/1568)
* [IMPROVEMENT] Session Replay: Use `internalLogger` in SR modules. See [#1574](https://github.com/DataDog/dd-sdk-android/pull/1574)
* [IMPROVEMENT] Add the `additionalProperties` capability to telemetry debug log event. See [#1575](https://github.com/DataDog/dd-sdk-android/pull/1575)
* [IMPROVEMENT] Global: Collect the `batch_deleted` telemetry. See [#1577](https://github.com/DataDog/dd-sdk-android/pull/1577)
* [IMPROVEMENT] RUM: Fix view tracking gap. See [#1578](https://github.com/DataDog/dd-sdk-android/pull/1578)
* [IMPROVEMENT] Fix tests around `InternalLogger`. See [#1579](https://github.com/DataDog/dd-sdk-android/pull/1579)
* [IMPROVEMENT] Introduce the new `InternalLogger#metric` API. See [#1581](https://github.com/DataDog/dd-sdk-android/pull/1581)
* [IMPROVEMENT] Global: Collect the `batch_closed` telemetry. See [#1586](https://github.com/DataDog/dd-sdk-android/pull/1586)
* [IMPROVEMENT] Add multiple instance sample. See [#1587](https://github.com/DataDog/dd-sdk-android/pull/1587)
* [IMPROVEMENT] Global: Provide the `inBackground` property for `batch_delete` metric. See [#1588](https://github.com/DataDog/dd-sdk-android/pull/1588)
* [IMPROVEMENT] Global: Unregister process lifecycle monitor in core instance stop. See [#1589](https://github.com/DataDog/dd-sdk-android/pull/1589)
* [IMPROVEMENT] Session Replay: Add SR integration tests for `TextView` and `EditText` view type. See [#1593](https://github.com/DataDog/dd-sdk-android/pull/1593)
* [MAINTENANCE] Mention Datadog SDK explicitly in dogfood script. See [#1557](https://github.com/DataDog/dd-sdk-android/pull/1557)
* [MAINTENANCE] Remove redundant `sqlite` product flavour folder in the sample app. See [#1559](https://github.com/DataDog/dd-sdk-android/pull/1559)
* [MAINTENANCE] Next dev cycle 2.1.0. See [#1562](https://github.com/DataDog/dd-sdk-android/pull/1562)
* [MAINTENANCE] Remove the bridge dogfooding step, bridge repo is archived. See [#1571](https://github.com/DataDog/dd-sdk-android/pull/1571)
* [MAINTENANCE] Update gitlab CI env variables for gitlab 16. See [#1595](https://github.com/DataDog/dd-sdk-android/pull/1595)
* [DOCS] Session Replay: Add the `README` files for SR modules. See [#1567](https://github.com/DataDog/dd-sdk-android/pull/1567)

# 2.0.0 / 2023-07-31

This is the first official production version of SDK v2 containing the new architecture for features initialisation and dependencies distribution. See the [migration guide](https://github.com/DataDog/dd-sdk-android/blob/62aac79c3c68c4da02c96ab1071fb5e63f1b8b89/MIGRATION.MD) for details.

Below you can find the change logs in comparison with out last stable version `1.19.3`:

* [FEATURE] RUM: Introduce Mobile Session Replay (in Beta).
* [IMPROVEMENT] RUM: Remove tracking of view loading time and fix unit tests. See [#1545](https://github.com/DataDog/dd-sdk-android/pull/1545)
* [IMPROVEMENT] Don't report OkHttp throwables to telemetry. See [#1548](https://github.com/DataDog/dd-sdk-android/pull/1548)
* [IMPROVEMENT] Use `implementation` dependency for features in integrations modules. See [#1552](https://github.com/DataDog/dd-sdk-android/pull/1552)
* [IMPROVEMENT] Remove `dd-sdk-android-ktx` module. See [#1555](https://github.com/DataDog/dd-sdk-android/pull/1555)
* [BUGFIX] RUM: Fix memory leak in `JankStats` usage. See [#1553](https://github.com/DataDog/dd-sdk-android/pull/1553)
* [DOCS] Remove redundant docs. See [#1540](https://github.com/DataDog/dd-sdk-android/pull/1540)
* [DOCS] Update documentation for SDK v2. See [#1549](https://github.com/DataDog/dd-sdk-android/pull/1549)
* [IMPROVEMENT] Global: Provide the `uploadFrequency` per feature. See [#1533](https://github.com/DataDog/dd-sdk-android/pull/1533)
* [IMPROVEMENT] RUM: Update documentation of `ViewEventMapper`. See [#1537](https://github.com/DataDog/dd-sdk-android/pull/1537)
* [IMPROVEMENT] RUM: Support `navHost` hosted by `FragmentContainerView` for `NavigationViewTrackingStrategy`. See [#1538](https://github.com/DataDog/dd-sdk-android/pull/1538)
* [IMPROVEMENT] Session Replay: Always listen and react to RUM session state. See [#1539](https://github.com/DataDog/dd-sdk-android/pull/1539)
* [IMPROVEMENT] Session Replay: Remove explicit dependency on RUM module from Session Replay. See [#1541](https://github.com/DataDog/dd-sdk-android/pull/1541)
* [IMPROVEMENT] Update Compose Navigation version to 2.6.0. See [#1542](https://github.com/DataDog/dd-sdk-android/pull/1542)
* [IMPROVEMENT] Don't reexport `OkHttp` from `Glide`. See [#1543](https://github.com/DataDog/dd-sdk-android/pull/1543)
* [IMPROVEMENT] Introduce known file cache and cleanup throttling in `BatchFileOrchestrator` in order to reduce the number of syscalls. See [#1506](https://github.com/DataDog/dd-sdk-android/pull/1506)
* [IMPROVEMENT] Logs: Alter public API of `Logger` to receive `Any` data type. See [#1324](https://github.com/DataDog/dd-sdk-android/pull/1324)
* [IMPROVEMENT] RUM: Use `JankStats` for FPS measuring. See [#1405](https://github.com/DataDog/dd-sdk-android/pull/1405)
* [IMPROVEMENT] RUM: Fix `JankStats` usage. See [#1512](https://github.com/DataDog/dd-sdk-android/pull/1512)
* [BUGFIX] RUM: Keep old `viewId`s for view scope. See [#1448](https://github.com/DataDog/dd-sdk-android/pull/1448)

# 2.0.0-beta3 / 2023-07-26

This is a beta release of SDK v2. Compared to SDK v1 it contains breaking changes related to the SDK setup and APIs. See the [migration guide](https://github.com/DataDog/dd-sdk-android/blob/5c9feb900856a6d7b3623820dade1eaead1498b9/CHANGELOG.md) for details.

Changes in comparison with `2.0.0-beta2`:

* [IMPROVEMENT] RUM: Remove tracking of view loading time and fix unit tests. See [#1545](https://github.com/DataDog/dd-sdk-android/pull/1545)
* [IMPROVEMENT] Don't report OkHttp throwables to telemetry. See [#1548](https://github.com/DataDog/dd-sdk-android/pull/1548)
* [IMPROVEMENT] Use `implementation` dependency for features in integrations modules. See [#1552](https://github.com/DataDog/dd-sdk-android/pull/1552)
* [IMPROVEMENT] Remove `dd-sdk-android-ktx` module. See [#1555](https://github.com/DataDog/dd-sdk-android/pull/1555)
* [BUGFIX] RUM: Fix memory leak in `JankStats` usage. See [#1553](https://github.com/DataDog/dd-sdk-android/pull/1553)
* [DOCS] Remove redundant docs. See [#1540](https://github.com/DataDog/dd-sdk-android/pull/1540)
* [DOCS] Update documentation for SDK v2. See [#1549](https://github.com/DataDog/dd-sdk-android/pull/1549)

# 2.0.0-beta2 / 2023-07-17

This is a beta release of SDK v2. Compared to SDK v1 it contains breaking changes related to the SDK setup and APIs. See the [migration guide](https://github.com/DataDog/dd-sdk-android/blob/8d1f9abb101039abcd44ffed2823655c33e5129f/MIGRATION.MD) for details.

Changes in comparison with `2.0.0-beta1`:

* [IMPROVEMENT] Global: Provide the `uploadFrequency` per feature. See [#1533](https://github.com/DataDog/dd-sdk-android/pull/1533)
* [IMPROVEMENT] RUM: Update documentation of `ViewEventMapper`. See [#1537](https://github.com/DataDog/dd-sdk-android/pull/1537)
* [IMPROVEMENT] RUM: Support `navHost` hosted by `FragmentContainerView` for `NavigationViewTrackingStrategy`. See [#1538](https://github.com/DataDog/dd-sdk-android/pull/1538)
* [IMPROVEMENT] Session Replay: Always listen and react to RUM session state. See [#1539](https://github.com/DataDog/dd-sdk-android/pull/1539)
* [IMPROVEMENT] Session Replay: Remove explicit dependency on RUM module from Session Replay. See [#1541](https://github.com/DataDog/dd-sdk-android/pull/1541)
* [IMPROVEMENT] Update Compose Navigation version to 2.6.0. See [#1542](https://github.com/DataDog/dd-sdk-android/pull/1542)
* [IMPROVEMENT] Don't reexport `OkHttp` from `Glide`. See [#1543](https://github.com/DataDog/dd-sdk-android/pull/1543)

# 1.19.3 / 2023-07-11

* [IMPROVEMENT] RUM: Introduce known file cache and cleanup throttling in `BatchFileOrchestrator` in order to reduce the number of syscalls. See [#1506](https://github.com/DataDog/dd-sdk-android/pull/1506)

# 2.0.0-beta1 / 2023-07-07

This is the first release of SDK v2. It contains breaking changes related to the SDK setup and APIs. See the [migration guide](https://github.com/DataDog/dd-sdk-android/blob/026fc30f5c28226b244a0f6884841cbcac9c864b/MIGRATION.MD) for details.

Functional changes in comparison with `1.19.2`:

* [IMPROVEMENT] Introduce known file cache and cleanup throttling in `BatchFileOrchestrator` in order to reduce the number of syscalls. See [#1506](https://github.com/DataDog/dd-sdk-android/pull/1506)
* [IMPROVEMENT] Logs: Alter public API of `Logger` to receive `Any` data type. See [#1324](https://github.com/DataDog/dd-sdk-android/pull/1324)
* [IMPROVEMENT] RUM: Use `JankStats` for FPS measuring. See [#1405](https://github.com/DataDog/dd-sdk-android/pull/1405)
* [IMPROVEMENT] RUM: Fix `JankStats` usage. See [#1512](https://github.com/DataDog/dd-sdk-android/pull/1512)
* [BUGFIX] RUM: Keep old `viewId`s for view scope. See [#1448](https://github.com/DataDog/dd-sdk-android/pull/1448)

# 1.19.2 / 2023-06-05

* [REVERT] RUM: Force new session at SDK initialization. See [#1399](https://github.com/DataDog/dd-sdk-android/pull/1399)

# 1.19.1 / 2023-05-30

* [IMPROVEMENT] RUM: Force new session at SDK initialization. See [#1399](https://github.com/DataDog/dd-sdk-android/pull/1399)
* [BUGFIX] RUM: Ignore adding custom timings and feature flags for the stopped view. See [#1433](https://github.com/DataDog/dd-sdk-android/pull/1433)

# 1.19.0 / 2023-04-24

* [FEATURE] RUM: Allow users to stop a RUM session. See [#1356](https://github.com/DataDog/dd-sdk-android/pull/1356)
* [FEATURE] APM: Add tracer sampling rate. See [#1393](https://github.com/DataDog/dd-sdk-android/pull/1393)
* [IMPROVEMENT] Create a minimal WearOS sample to test compatibility. See [#1384](https://github.com/DataDog/dd-sdk-android/pull/1384)
* [BUGFIX] RUM: Fix stopped `RUMViewManager` from being able to start new views. See [#1381](https://github.com/DataDog/dd-sdk-android/pull/1381)
* [MAINTENANCE] Update RUM Event Schema. See [#1383](https://github.com/DataDog/dd-sdk-android/pull/1383)
* [DOCS] Delete referenced docs and update README. See [#1376](https://github.com/DataDog/dd-sdk-android/pull/1376)

# 1.18.1 / 2023-03-30

* [IMPROVEMENT] RUM: Remove extra telemetry sent when detecting refresh rate scale. See [#1358](https://github.com/DataDog/dd-sdk-android/pull/1358)

# 1.18.0 / 2023-03-21

* [FEATURE] RUM: Add `addFeatureFlagEvaluation` function for RUM. See [#1265](https://github.com/DataDog/dd-sdk-android/pull/1265)
* [FEATURE] RUM: Implement webview proxy for cross platform. See [#1290](https://github.com/DataDog/dd-sdk-android/pull/1290)
* [IMPROVEMENT] RUM: Add support to `AP1`. See [#1268](https://github.com/DataDog/dd-sdk-android/pull/1268)
* [IMPROVEMENT] RUM `ApplicationLaunch` logic changes. See [#1278](https://github.com/DataDog/dd-sdk-android/pull/1278)
* [IMPROVEMENT] RUM: Add internal telemetry configuration sampling rate. See [#1310](https://github.com/DataDog/dd-sdk-android/pull/1310)
* [BUGFIX] RUM: Prevent reporting invalid cpu ticks per seconds. See [#1308](https://github.com/DataDog/dd-sdk-android/pull/1308)
* [BUGFIX] RUM: Fix timing of `ApplicationLaunch` view and `application_start` events. See [#1305](https://github.com/DataDog/dd-sdk-android/pull/1305)
* [BUGFIX] RUM: Fix telemetry sampling internal configuration for Flutter. See [#1326](https://github.com/DataDog/dd-sdk-android/pull/1326)
* [MAINTENANCE] Make tests more accurate with url case sensitivity. See [#1263](https://github.com/DataDog/dd-sdk-android/pull/1263)
* [MAINTENANCE] Update E2E tests with valid resource (as to not get 404). See [#1266](https://github.com/DataDog/dd-sdk-android/pull/1266)
* [MAINTENANCE] Update RUM Telemetry event schema to latest. See [#1319](https://github.com/DataDog/dd-sdk-android/pull/1319)
* [MAINTENANCE] Stabilize integration tests. See [#1329](https://github.com/DataDog/dd-sdk-android/pull/1329)
* [MAINTENANCE] Update static analysis dependency. See [#1342](https://github.com/DataDog/dd-sdk-android/pull/1342)
* [DOCS] Fix numbering in Android tracing instructions markdown. See [#1227](https://github.com/DataDog/dd-sdk-android/pull/1227)
* [DOCS] Updated privacy controls in application setup. See [#1281](https://github.com/DataDog/dd-sdk-android/pull/1281)
* [DOCS] Add app variant definition in docs. See [#1296](https://github.com/DataDog/dd-sdk-android/pull/1296)
* [DOCS] Add link explaining how to stop collecting geolocation data. See [#1327](https://github.com/DataDog/dd-sdk-android/pull/1327)
* [DOCS] Note about how to stop collecting geolocation data. See [#1328](https://github.com/DataDog/dd-sdk-android/pull/1328)

# 1.17.2 / 2023-03-06

* [BUGFIX] Global: Handle devices not reported properly their power source. See [#1315](https://github.com/DataDog/dd-sdk-android/pull/1315)
* [BUGFIX] RUM: Detect device's refresh rate with NavigationViewTrackingStrategy. See [#1312](https://github.com/DataDog/dd-sdk-android/pull/1312)

# 1.17.1 / 2023-02-20

* [BUGFIX] RUM: Revert: Detect device's refresh rate from vital monitor. See [#1251](https://github.com/DataDog/dd-sdk-android/pull/1251)
* [BUGFIX] RUM: The `RumEventMapper` checks `ViewEvent`s by reference. See [#1279](https://github.com/DataDog/dd-sdk-android/pull/1279)
* [BUGFIX] Global: Remove `okhttp3.internal` package usage. See [#1288](https://github.com/DataDog/dd-sdk-android/pull/1288)

# 1.17.0 / 2023-01-30

* [FEATURE] Tracing: Allow the usage of OTel headers in distributed tracing. See [#1229](https://github.com/DataDog/dd-sdk-android/pull/1229)
* [IMPROVEMENT] RUM: Remove cross platform duplicates crashes. See [#1215](https://github.com/DataDog/dd-sdk-android/pull/1215)
* [IMPROVEMENT] RUM: Prevent reporting ANR when app is in background. See [#1239](https://github.com/DataDog/dd-sdk-android/pull/1239)
* [BUGFIX] Use lazy initialization of network-related properties in SampleApplication to be able to pick global first party hosts. See [#1218](https://github.com/DataDog/dd-sdk-android/pull/1218)
* [BUGFIX] Detect device's refresh rate from vital monitor. See [#1251](https://github.com/DataDog/dd-sdk-android/pull/1251)
* [SDK v2] Remove unused `PayloadFormat` and `SdkEndpoint` classes from SDK v2 APIs. See [#1161](https://github.com/DataDog/dd-sdk-android/pull/1161)
* [SDK v2] Make a local copy of tags before creating `LogEvent`. See [#1171](https://github.com/DataDog/dd-sdk-android/pull/1171)
* [SDK v2] Remove duplication of `UserInfo` and `NetworkInfo` classes. See [#1170](https://github.com/DataDog/dd-sdk-android/pull/1170)
* [SDK v2] Use message bus to report Java crashes to RUM. See [#1173](https://github.com/DataDog/dd-sdk-android/pull/1173)
* [SDK v2] Add the `forceNewBatch` option into the `FeatureScope`. See [#1174](https://github.com/DataDog/dd-sdk-android/pull/1174)
* [SDK v2] Use message bus to report NDK crashes to RUM. See [#1177](https://github.com/DataDog/dd-sdk-android/pull/1177)
* [SDK v2] Remove site property from `DatadogContext`. See [#1181](https://github.com/DataDog/dd-sdk-android/pull/1181)
* [SDK v2] Delete obsolete feature-specific uploaders. See [#1199](https://github.com/DataDog/dd-sdk-android/pull/1199)
* [SDK v2] Use `InternalLogger`. See [#1200](https://github.com/DataDog/dd-sdk-android/pull/1200)
* [SDK v2] Remove `Companion` objects with non-public member from Public API. See [#1207](https://github.com/DataDog/dd-sdk-android/pull/1207)
* [SDK v2] Send logs for `Span` using message bus. See [#1211](https://github.com/DataDog/dd-sdk-android/pull/1211)
* [SDK v2] `RequestFactory` can throw exceptions. See [#1214](https://github.com/DataDog/dd-sdk-android/pull/1214)
* [SESSION REPLAY] Fix NPE in `ScreenRecorder` when wrapping a null `window.callback`. See [#1164](https://github.com/DataDog/dd-sdk-android/pull/1164)
* [SESSION REPLAY] Handle SR requests through `SessionReplayRequestsFactory`. See [#1176](https://github.com/DataDog/dd-sdk-android/pull/1176)
* [SESSION REPLAY] Provide SR touch data following the new proposed format. See [#1187](https://github.com/DataDog/dd-sdk-android/pull/1187)
* [SESSION REPLAY] Drop the covered wireframes only if top ones have a background. See [#1198](https://github.com/DataDog/dd-sdk-android/pull/1198)
* [SESSION REPLAY] Fix flaky `WireframeUtils` test. See [#1208](https://github.com/DataDog/dd-sdk-android/pull/1208)
* [SESSION REPLAY] Add dialogs recording support. See [#1206](https://github.com/DataDog/dd-sdk-android/pull/1206)
* [SESSION REPLAY] `RequestFactory` allow to throw exceptions. See [#1217](https://github.com/DataDog/dd-sdk-android/pull/1217)
* [SESSION REPLAY] Use case insensitive when checking wireframe background color opacity. See [#1223](https://github.com/DataDog/dd-sdk-android/pull/1223)
* [SESSION REPLAY] Resolve view snapshot background from theme color. See [#1230](https://github.com/DataDog/dd-sdk-android/pull/1230)
* [MAINTENANCE] Merge `develop` branch into SDK v2 branch. See [#1168](https://github.com/DataDog/dd-sdk-android/pull/1168)
* [MAINTENANCE] Next dev version 1.17.0. See [#1190](https://github.com/DataDog/dd-sdk-android/pull/1190)
* [MAINTENANCE] Upgrade detekt pipeline version. See [#1192](https://github.com/DataDog/dd-sdk-android/pull/1192)
* [MAINTENANCE] Update `apiSurface`. See [#1193](https://github.com/DataDog/dd-sdk-android/pull/1193)
* [MAINTENANCE] Fix flaky `rum_rummonitor_add_background_custom_action_with_outcome` nightly test. See [#1195](https://github.com/DataDog/dd-sdk-android/pull/1195)
* [MAINTENANCE] Merge `release/1.16.0` branch into develop branch. See [#1194](https://github.com/DataDog/dd-sdk-android/pull/1194)
* [MAINTENANCE] Merge `develop` branch into SDK v2 branch. See [#1196](https://github.com/DataDog/dd-sdk-android/pull/1196)
* [MAINTENANCE] Fix flaky telemetry test. See [#1197](https://github.com/DataDog/dd-sdk-android/pull/1197)
* [MAINTENANCE] Use latest version of shared pipeline. See [#1201](https://github.com/DataDog/dd-sdk-android/pull/1201)
* [MAINTENANCE] Enable CodeQL analysis. See [#1204](https://github.com/DataDog/dd-sdk-android/pull/1204)
* [MAINTENANCE] Speed up build of sample app for CodeQL scan. See [#1221](https://github.com/DataDog/dd-sdk-android/pull/1221)
* [MAINTENANCE] Merge release 1.16.0 branch into develop. See [#1228](https://github.com/DataDog/dd-sdk-android/pull/1228)
* [MAINTENANCE] Merge develop into SDK v2 branch. See [#1224](https://github.com/DataDog/dd-sdk-android/pull/1224)
* [MAINTENANCE] Gradle 7.6 & AGP 7.4.0. See [#1232](https://github.com/DataDog/dd-sdk-android/pull/1232)
* [MAINTENANCE] Merge SDK v2 branch into develop branch. See [#1237](https://github.com/DataDog/dd-sdk-android/pull/1237)
* [MAINTENANCE] Use custom detekt rule. See [#1233](https://github.com/DataDog/dd-sdk-android/pull/1233)

# 1.16.0 / 2023-01-10

* [BUGFIX] Global: Use safe context for directBootAware host apps. See [#1209](https://github.com/DataDog/dd-sdk-android/pull/1209)
* [BUGFIX] Global: Provide frozen snapshot of features context when requested. See [#1213](https://github.com/DataDog/dd-sdk-android/pull/1213)
* [IMPROVEMENT] Tracing: Tracing feature stores context in the common context storage. See [#1216](https://github.com/DataDog/dd-sdk-android/pull/1216)
* [IMPROVEMENT] Telemetry: Apply extra sampling rate to the configuration telemetry. See [#1222](https://github.com/DataDog/dd-sdk-android/pull/1222)

# 1.16.0-beta1 / 2022-12-13

* [FEATURE] Global: Unlock encryption API for SDK v2. See [#935](https://github.com/DataDog/dd-sdk-android/pull/935)
* [FEATURE] RUM: Add telemetry configuration mapper. See [#1142](https://github.com/DataDog/dd-sdk-android/pull/1142)
* [FEATURE] Logs: Add a logger method to log error information from strings. See [#1143](https://github.com/DataDog/dd-sdk-android/pull/1143)
* [IMPROVEMENT] Global: Ensure thread safety. See [#936](https://github.com/DataDog/dd-sdk-android/pull/936)
* [IMPROVEMENT] RUM: Use RumFeature#context instead of CoreFeature#contextRef in RumFeature. See [#982](https://github.com/DataDog/dd-sdk-android/pull/982)
* [IMPROVEMENT] Global: Observe uncaught exception in executors. See [#1125](https://github.com/DataDog/dd-sdk-android/pull/1125)
* [IMPROVEMENT] RUM: Update default values for RUM events. See [#1139](https://github.com/DataDog/dd-sdk-android/pull/1139)
* [IMPROVEMENT] Logs: Add device.architecture to logs. See [#1140](https://github.com/DataDog/dd-sdk-android/pull/1140)
* [BUGFIX] Logs: Make a local copy of tags before creating LogEvent. See [#1172](https://github.com/DataDog/dd-sdk-android/pull/1172)
* [BUGFIX] RUM: Synchronize access to DatadogRumMonitor#rootScope when processing fatal error. See [#1186](https://github.com/DataDog/dd-sdk-android/pull/1186)
* [DOCS] Small Link Nit. See [#1028](https://github.com/DataDog/dd-sdk-android/pull/1028)
* [DOCS] Android Data Collected Edits. See [#1059](https://github.com/DataDog/dd-sdk-android/pull/1059)
* [DOCS] Fix sample in README. See [#1141](https://github.com/DataDog/dd-sdk-android/pull/1141)
* [DOCS] Fix sample code in addAction API. See [#1046](https://github.com/DataDog/dd-sdk-android/pull/1046)
* [DOCS] Fix link to setup facets and measures. See [#1179](https://github.com/DataDog/dd-sdk-android/pull/1179)
* [DOCS] Fix typo in CONTRIBUTING.md. See [#1188](https://github.com/DataDog/dd-sdk-android/pull/1188)
* [SDK v2] Datadog singleton. See [#918](https://github.com/DataDog/dd-sdk-android/pull/918)
* [SDK v2] Make SDK Features simple classes. See [#928](https://github.com/DataDog/dd-sdk-android/pull/928)
* [SDK v2] Use TLV format for data storage. See [#931](https://github.com/DataDog/dd-sdk-android/pull/931)
* [SDK v2] Single Storage. See [#932](https://github.com/DataDog/dd-sdk-android/pull/932)
* [SDK v2] Create Feature configuration interfaces. See [#933](https://github.com/DataDog/dd-sdk-android/pull/933)
* [SDK v2] Write batch metadata. See [#943](https://github.com/DataDog/dd-sdk-android/pull/943)
* [SDK v2] Rework file persistence layer. See [#947](https://github.com/DataDog/dd-sdk-android/pull/947)
* [SDK v2] SDK v2 upload pipeline. See [#956](https://github.com/DataDog/dd-sdk-android/pull/956)
* [SDK v2] Data is written in the SDK specific location. See [#975](https://github.com/DataDog/dd-sdk-android/pull/975)
* [SDK v2] Bring tests back. See [#977](https://github.com/DataDog/dd-sdk-android/pull/977)
* [SDK v2] Provide core SDK context. See [#988](https://github.com/DataDog/dd-sdk-android/pull/988)
* [SDK v2] Improvement to the reading batch logic. See [#992](https://github.com/DataDog/dd-sdk-android/pull/992)
* [SDK v2] Features can store their context in SDK context. See [#1036](https://github.com/DataDog/dd-sdk-android/pull/1036)
* [SDK v2] Use SDK v2 components in the upload pipeline. See [#1040](https://github.com/DataDog/dd-sdk-android/pull/1040)
* [SDK v2] Switch to the SDK v2 storage component. See [#1051](https://github.com/DataDog/dd-sdk-android/pull/1051)
* [SDK v2] Update DatadogCore initialization tests. See [#1056](https://github.com/DataDog/dd-sdk-android/pull/1056)
* [SDK v2] Register V1 features as V2. See [#1069](https://github.com/DataDog/dd-sdk-android/pull/1069)
* [SDK v2] Create storage and uploader outside of the feature. See [#1070](https://github.com/DataDog/dd-sdk-android/pull/1070)
* [SDK v2] Remove DataReader v1 usages. See [#1071](https://github.com/DataDog/dd-sdk-android/pull/1071)
* [SDK v2] Use SDK v2 configuration interfaces for features. See [#1079](https://github.com/DataDog/dd-sdk-android/pull/1079)
* [SDK v2] Simple message bus for cross-feature communication. See [#1087](https://github.com/DataDog/dd-sdk-android/pull/1087)
* [SDK v2] Make Storage#writeCurrentBatch async. See [#1094](https://github.com/DataDog/dd-sdk-android/pull/1094)
* [SDK v2] Use event write context for Logs. See [#1103](https://github.com/DataDog/dd-sdk-android/pull/1103)
* [SDK v2] Use event write context for Traces. See [#1106](https://github.com/DataDog/dd-sdk-android/pull/1106)
* [SDK v2] Use event write context for Session Replay. See [#1107](https://github.com/DataDog/dd-sdk-android/pull/1107)
* [SDK v2] Use event write context in RUM. See [#1117](https://github.com/DataDog/dd-sdk-android/pull/1117)
* [SDK v2] Remove RumEventSourceProvider. See [#1119](https://github.com/DataDog/dd-sdk-android/pull/1119)
* [SDK v2] Use event write context in WebView Logs. See [#1121](https://github.com/DataDog/dd-sdk-android/pull/1121)
* [SDK v2] Make implementations of EventBatchWriter return result instead of using listener. See [#1097](https://github.com/DataDog/dd-sdk-android/pull/1097)
* [SDK v2] Avoid capturing shared state by Event Write Context. See [#1126](https://github.com/DataDog/dd-sdk-android/pull/1126)
* [SDK v2] Move global RUM context into generic feature context storage. See [#1146](https://github.com/DataDog/dd-sdk-android/pull/1146)
* [SDK v2] Improve SDK performance a bit. See [#1153](https://github.com/DataDog/dd-sdk-android/pull/1153)
* [SDK v2] Create implementation of InternalLogger. See [#1155](https://github.com/DataDog/dd-sdk-android/pull/1155)
* [SDK v2] Fix devLogger. See [#1156](https://github.com/DataDog/dd-sdk-android/pull/1156)
* [SDK v2] Prepare merge of SDK v2 branch into develop branch. See [#1158](https://github.com/DataDog/dd-sdk-android/pull/1158)
* [SDK v2] Fix flaky TLV format reader test. See [#1166](https://github.com/DataDog/dd-sdk-android/pull/1166)
* [SDK v2] Improve batch upload wait timeout handling. See [#1182](https://github.com/DataDog/dd-sdk-android/pull/1182)
* [SDK v2] Fix possible crash during the telemetry processing. See [#1184](https://github.com/DataDog/dd-sdk-android/pull/1184)
* [SESSION REPLAY] Setup dd-sdk-android-session-replay module. See [#953](https://github.com/DataDog/dd-sdk-android/pull/953)
* [SESSION REPLAY] Add Session Replay Public API. See [#974](https://github.com/DataDog/dd-sdk-android/pull/974)
* [SESSION REPLAY] Add Session Replay Public API tests. See [#985](https://github.com/DataDog/dd-sdk-android/pull/985)
* [SESSION REPLAY] Generate Session Replay modes based on the JSON schemas. See [#986](https://github.com/DataDog/dd-sdk-android/pull/986)
* [SESSION REPLAY] Add Session Replay lifecycle callbacks. See [#993](https://github.com/DataDog/dd-sdk-android/pull/993)
* [SESSION REPLAY] Adapt PokoGenerator and Session Replay models generator to new schemas. See [#1002](https://github.com/DataDog/dd-sdk-android/pull/1002)
* [SESSION REPLAY] Add session replay recorder basic logic. See [#1007](https://github.com/DataDog/dd-sdk-android/pull/1007)
* [SESSION REPLAY] Intercept window touch events as Session Replay TouchData. See [#1009](https://github.com/DataDog/dd-sdk-android/pull/1009)
* [SESSION REPLAY] Processor - process FullSnapshotRecords and dispatch to persister. See [#1013](https://github.com/DataDog/dd-sdk-android/pull/1013)
* [SESSION REPLAY] Process Session Replay touch and orientation change events. See [#1014](https://github.com/DataDog/dd-sdk-android/pull/1014)
* [SESSION REPLAY] SnapshotProcessor - process wireframe mutations. See [#1033](https://github.com/DataDog/dd-sdk-android/pull/1033)
* [SESSION REPLAY] Add the Session Replay MASK_ALL/ALLOW_ALL privacy strategies. See [#1035](https://github.com/DataDog/dd-sdk-android/pull/1035)
* [SESSION REPLAY] Use View hashcode as unique identifier for mapped Wireframe. See [#1037](https://github.com/DataDog/dd-sdk-android/pull/1037)
* [SESSION REPLAY] SnapshotProcessor - do not write anything if there was no mutation detected. See [#1038](https://github.com/DataDog/dd-sdk-android/pull/1038)
* [SESSION REPLAY] Create the Session Replay Writer component. See [#1041](https://github.com/DataDog/dd-sdk-android/pull/1041)
* [SESSION REPLAY] Send hasReplay property for RUM events. See [#1054](https://github.com/DataDog/dd-sdk-android/pull/1054)
* [SESSION REPLAY] Add Session Replay Uploader. See [#1063](https://github.com/DataDog/dd-sdk-android/pull/1063)
* [SESSION REPLAY] Fix the mutation resolver alg based on the Heckels definition. See [#1065](https://github.com/DataDog/dd-sdk-android/pull/1065)
* [SESSION REPLAY] Use RUM timestamp offset when resolving Session Replay timestamp. See [#1068](https://github.com/DataDog/dd-sdk-android/pull/1068)
* [SESSION REPLAY] Correct the way we handle orientation change events in SR. See [#1073](https://github.com/DataDog/dd-sdk-android/pull/1073)
* [SESSION REPLAY] Optimize BaseWireframeMapper#colorAndAlphaAsStringHexa function. See [#1077](https://github.com/DataDog/dd-sdk-android/pull/1077)
* [SESSION REPLAY] Accept optional Typeface when resolving fontStyle. See [#1082](https://github.com/DataDog/dd-sdk-android/pull/1082)
* [SESSION REPLAY] Skip new lines and spaces when obfuscating texts. See [#1078](https://github.com/DataDog/dd-sdk-android/pull/1078)
* [SESSION REPLAY] Correctly handle clipped elements and scrollable lists. See [#1101](https://github.com/DataDog/dd-sdk-android/pull/1101)
* [SESSION REPLAY] Flush buffered motion event positions periodically. See [#1108](https://github.com/DataDog/dd-sdk-android/pull/1108)
* [SESSION REPLAY] Fix source key in SR upload form. See [#1109](https://github.com/DataDog/dd-sdk-android/pull/1109)
* [SESSION REPLAY] Increase the screen snapshot frequency. See [#1110](https://github.com/DataDog/dd-sdk-android/pull/1110)
* [SESSION REPLAY] Start/Stop Session recording based on the RUM session state. See [#1122](https://github.com/DataDog/dd-sdk-android/pull/1122)
* [SESSION REPLAY] Sync SR touch and screen recorders. See [#1150](https://github.com/DataDog/dd-sdk-android/pull/1150)
* [SESSION REPLAY] Correctly resolve ShapeStyle opacity in Wireframes. See [#1152](https://github.com/DataDog/dd-sdk-android/pull/1152)
* [MAINTENANCE] Merge develop into sdkv2 branch. See [#978](https://github.com/DataDog/dd-sdk-android/pull/978)
* [MAINTENANCE] Add support to Json Schema's oneOf syntax. See [#976](https://github.com/DataDog/dd-sdk-android/pull/976)
* [MAINTENANCE] Small fix in the PokoGenerator tool. See [#989](https://github.com/DataDog/dd-sdk-android/pull/989)
* [MAINTENANCE] Use Gradle lazy API more. See [#996](https://github.com/DataDog/dd-sdk-android/pull/996)
* [MAINTENANCE] Gradle 7.5. See [#997](https://github.com/DataDog/dd-sdk-android/pull/997)
* [MAINTENANCE] Merge develop branch into SDK v2 branch. See [#1034](https://github.com/DataDog/dd-sdk-android/pull/1034)
* [MAINTENANCE] Merge 1.14.0 release branch into master branch . See [#1048](https://github.com/DataDog/dd-sdk-android/pull/1048)
* [MAINTENANCE] Merge develop into SDK v2 branch. See [#1052](https://github.com/DataDog/dd-sdk-android/pull/1052)
* [MAINTENANCE] Merge release 1.14.1 into master. See [#1062](https://github.com/DataDog/dd-sdk-android/pull/1062)
* [MAINTENANCE] Merge Session Replay branch into SDK v2 branch. See [#1075](https://github.com/DataDog/dd-sdk-android/pull/1075)
* [MAINTENANCE] Merge develop into SDK v2 branch. See [#1076](https://github.com/DataDog/dd-sdk-android/pull/1076)
* [MAINTENANCE] Apply ktlint 0.45.1 rules. See [#1086](https://github.com/DataDog/dd-sdk-android/pull/1086)
* [MAINTENANCE] Move package from AndroidManifest to namespace plugin config property for Session Replay module. See [#1095](https://github.com/DataDog/dd-sdk-android/pull/1095)
* [MAINTENANCE] Merge develop into SDK v2 branch. See [#1104](https://github.com/DataDog/dd-sdk-android/pull/1104)
* [MAINTENANCE] Fix caching of models generation task. See [#1111](https://github.com/DataDog/dd-sdk-android/pull/1111)
* [MAINTENANCE] Fix WireframeUtils flaky tests. See [#1113](https://github.com/DataDog/dd-sdk-android/pull/1113)
* [MAINTENANCE] Fix flaky tests in WireframeUtilsTest. See [#1128](https://github.com/DataDog/dd-sdk-android/pull/1128)
* [MAINTENANCE] Next dev cycle. See [#1132](https://github.com/DataDog/dd-sdk-android/pull/1132)
* [MAINTENANCE] Suppress the deprecation of Bundle#get in nightly test. See [#1137](https://github.com/DataDog/dd-sdk-android/pull/1137)
* [MAINTENANCE] Remove non-existent function in dogfood script. See [#1136](https://github.com/DataDog/dd-sdk-android/pull/1136)
* [MAINTENANCE] Merge release 1.15.0 into develop. See [#1135](https://github.com/DataDog/dd-sdk-android/pull/1135)
* [MAINTENANCE] Merge release 1.15.0 into master. See [#1134](https://github.com/DataDog/dd-sdk-android/pull/1134)
* [MAINTENANCE] Merge develop branch into SDK v2 branch. See [#1138](https://github.com/DataDog/dd-sdk-android/pull/1138)
* [MAINTENANCE] Suppress the deprecation of Bundle#get in nightly test. See [#1144](https://github.com/DataDog/dd-sdk-android/pull/1144)
* [MAINTENANCE] Update telemetry schema. See [#1145](https://github.com/DataDog/dd-sdk-android/pull/1145)
* [MAINTENANCE] Merge develop into SDK v2 branch. See [#1147](https://github.com/DataDog/dd-sdk-android/pull/1147)
* [MAINTENANCE] Add fromJsonElement method to generated models. See [#1148](https://github.com/DataDog/dd-sdk-android/pull/1148)
* [MAINTENANCE] Fix flakiness in DebouncerTest class. See [#1151](https://github.com/DataDog/dd-sdk-android/pull/1151)
* [MAINTENANCE] Fix unit tests flakiness in MutationResolverTest. See [#1157](https://github.com/DataDog/dd-sdk-android/pull/1157)
* [MAINTENANCE] Merge SDK v2 branch into develop branch. See [#1159](https://github.com/DataDog/dd-sdk-android/pull/1159)
* [MAINTENANCE] Add publish task for the Session Replay module. See [#1162](https://github.com/DataDog/dd-sdk-android/pull/1162)
* [MAINTENANCE] Nightly tests improvements. See [#1163](https://github.com/DataDog/dd-sdk-android/pull/1163)
* [MAINTENANCE] Fix some nightly tests flakiness. See [#1165](https://github.com/DataDog/dd-sdk-android/pull/1165)
* [MAINTENANCE] Update telemetry configuration schema. See [#1175](https://github.com/DataDog/dd-sdk-android/pull/1175)
* [MAINTENANCE] Merge master into develop. See [#1183](https://github.com/DataDog/dd-sdk-android/pull/1183)
* [MAINTENANCE] Apply new detekt configuration. See [#1180](https://github.com/DataDog/dd-sdk-android/pull/1180)
* [MAINTENANCE] Fix flaky BroadcastReceiverSystemInfoProvider test. See [#1185](https://github.com/DataDog/dd-sdk-android/pull/1185)
* [MAINTENANCE] Generated code. See [#1189](https://github.com/DataDog/dd-sdk-android/pull/1189)

# 1.15.0 / 2022-11-09

* [FEATURE] RUM: Add frustration signal 'Error Tap'. See [#1006](https://github.com/DataDog/dd-sdk-android/pull/1006)
* [FEATURE] RUM: Report frustration count on views. See [#1030](https://github.com/DataDog/dd-sdk-android/pull/1030)
* [FEATURE] RUM: Add API to enable/disable tracking of frustration signals. See [#1085](https://github.com/DataDog/dd-sdk-android/pull/1085)
* [FEATURE] RUM: Create internal API for sending technical performance metrics. See [#1083](https://github.com/DataDog/dd-sdk-android/pull/1083)
* [FEATURE] RUM: Configuration Telemetry. See [#1118](https://github.com/DataDog/dd-sdk-android/pull/1118)
* [IMPROVEMENT] Internal: Add internal DNS resolver. See [#991](https://github.com/DataDog/dd-sdk-android/pull/991)
* [IMPROVEMENT] RUM: Support sending CPU architecture as part of device info. See [#1000](https://github.com/DataDog/dd-sdk-android/pull/1000)
* [IMPROVEMENT] Internal: Add checks on intake request headers. See [#1005](https://github.com/DataDog/dd-sdk-android/pull/1005)
* [IMPROVEMENT] RUM: Enable custom application version support. See [#1020](https://github.com/DataDog/dd-sdk-android/pull/1020)
* [IMPROVEMENT] RUM: Add configuration method to disable action tracking. See [#1023](https://github.com/DataDog/dd-sdk-android/pull/1023)
* [IMPROVEMENT] Global: Minor performance optimization during serialization into JSON format. See [#1066](https://github.com/DataDog/dd-sdk-android/pull/1066)
* [IMPROVEMENT] Global: Editable additional attributes. See [#1089](https://github.com/DataDog/dd-sdk-android/pull/1089)
* [IMPROVEMENT] RUM: Add tracing sampling attribute. See [#1092](https://github.com/DataDog/dd-sdk-android/pull/1092)
* [IMPROVEMENT] RUM: Invert frame time to get js refresh rate. See [#1105](https://github.com/DataDog/dd-sdk-android/pull/1105)
* [IMPROVEMENT] Global: Target Android 13. See [#1130](https://github.com/DataDog/dd-sdk-android/pull/1130)
* [BUGFIX] Internal: Fix buttons overlap in the sample app. See [#1004](https://github.com/DataDog/dd-sdk-android/pull/1004)
* [BUGFIX] Global: Prevent crash on peekBody. See [#1080](https://github.com/DataDog/dd-sdk-android/pull/1080)
* [BUGFIX] Shutdown Kronos clock only after executors. See [#1127](https://github.com/DataDog/dd-sdk-android/pull/1127)
* [DOCS] Android and Android TV Monitoring Formatting Edit. See [#966](https://github.com/DataDog/dd-sdk-android/pull/966)
* [DOCS] Update statement about default view tracking strategy in the docs. See [#1003](https://github.com/DataDog/dd-sdk-android/pull/1003)
* [DOCS] Android Monitoring Doc Edit. See [#1010](https://github.com/DataDog/dd-sdk-android/pull/1010)
* [DOCS] Adds Secondary Doc Reviewer. See [#1011](https://github.com/DataDog/dd-sdk-android/pull/1011)
* [DOCS] Replace references to iOS classes with correct Android equivalents. See [#1012](https://github.com/DataDog/dd-sdk-android/pull/1012)
* [DOCS] Add setVitalsUpdateFrequency to the doc. See [#1015](https://github.com/DataDog/dd-sdk-android/pull/1015)
* [DOCS] Android Integrated Libraries Update. See [#1021](https://github.com/DataDog/dd-sdk-android/pull/1021)
* [DOCS] Sync Doc Changes From Master to Develop. See [#1024](https://github.com/DataDog/dd-sdk-android/pull/1024)
* [MAINTENANCE] CI: Use a gitlab template for analysis generated files check. See [#1016](https://github.com/DataDog/dd-sdk-android/pull/1016)
* [MAINTENANCE] Update Cmake to 3.22.1. See [#1032](https://github.com/DataDog/dd-sdk-android/pull/1032)
* [MAINTENANCE] Update CODEOWNERS. See [#1045](https://github.com/DataDog/dd-sdk-android/pull/1045)
* [MAINTENANCE] Update AGP to 7.3.0. See [#1060](https://github.com/DataDog/dd-sdk-android/pull/1060)
* [MAINTENANCE] CI: Use KtLint 0.45.1 and dedicated runner image. See [#1081](https://github.com/DataDog/dd-sdk-android/pull/1081)
* [MAINTENANCE] CI: Migrate ktlint CI job to shared gitlab template. See [#1084](https://github.com/DataDog/dd-sdk-android/pull/1084)
* [MAINTENANCE] Update ktlint to 0.47.1. See [#1091](https://github.com/DataDog/dd-sdk-android/pull/1091)
* [MAINTENANCE] Publish SNAPSHOT builds to sonatype on pushes to develop. See [#1093](https://github.com/DataDog/dd-sdk-android/pull/1093)
* [MAINTENANCE] Add version to top level project for nexusPublishing extension. See [#1096](https://github.com/DataDog/dd-sdk-android/pull/1096)
* [MAINTENANCE] Fix import ordering. See [#1098](https://github.com/DataDog/dd-sdk-android/pull/1098)
* [MAINTENANCE] Deprecate DatadogPlugin class and its usage. See [#1100](https://github.com/DataDog/dd-sdk-android/pull/1100)
* [MAINTENANCE] CI: Update .gitlab-ci.yml to use release image for static-analysis job. See [#1102](https://github.com/DataDog/dd-sdk-android/pull/1102)
* [MAINTENANCE] Suppress DatadogPlugin deprecation for instrumented tests. See [#1114](https://github.com/DataDog/dd-sdk-android/pull/1114)
* [MAINTENANCE] Remove Flutter from Dogfooding scripts. See [#1120](https://github.com/DataDog/dd-sdk-android/pull/1120)
* [MAINTENANCE] Fix flaky ANR detection test. See [#1123](https://github.com/DataDog/dd-sdk-android/pull/1123)
* [MAINTENANCE] Android Gradle Plugin 7.3.1. See [#1124](https://github.com/DataDog/dd-sdk-android/pull/1124)
* [MAINTENANCE] Filter out telemetry in the assertions of instrumented RUM tests. See [#1131](https://github.com/DataDog/dd-sdk-android/pull/1131)

# 1.14.1 / 2022-09-27

* [IMPROVEMENT] Global: Add CPU architecture to the collected device information. See [#1000](https://github.com/DataDog/dd-sdk-android/pull/1000)

# 1.14.0 / 2022-09-20

* [FEATURE] Global: Collect OS and device information instead of relying on User-Agent header. See [#945](https://github.com/DataDog/dd-sdk-android/pull/945)
* [IMPROVEMENT] Logs: Add a possibility to define min log level. See [#920](https://github.com/DataDog/dd-sdk-android/pull/920)
* [IMPROVEMENT] Logs: Add `variant` tag to events. See [#1025](https://github.com/DataDog/dd-sdk-android/pull/1025)
* [IMPROVEMENT] RUM: Add a method to add extra user properties. See [#952](https://github.com/DataDog/dd-sdk-android/pull/952) (Thanks [@JosephRoskopf](https://github.com/JosephRoskopf))
* [IMPROVEMENT] RUM: Allow to configure Vitals collection frequency. See [#926](https://github.com/DataDog/dd-sdk-android/pull/926)
* [IMPROVEMENT] RUM: Improve session management logic. See [#948](https://github.com/DataDog/dd-sdk-android/pull/948)
* [IMPROVEMENT] RUM: Back navigation is reported with `back` type. See [#980](https://github.com/DataDog/dd-sdk-android/pull/980)
* [IMPROVEMENT] RUM: Add a possibility to disable automatic view tracking. See [#981](https://github.com/DataDog/dd-sdk-android/pull/981)
* [IMPROVEMENT] RUM: Add a possibility to disable automatic interactions tracking. See [#1023](https://github.com/DataDog/dd-sdk-android/pull/1023)
* [IMPROVEMENT] Global: Remove deprecated APIs. See [#973](https://github.com/DataDog/dd-sdk-android/pull/973)

# 1.13.0 / 2022-06-27

* [BUGFIX] Core: Prevent a rare race condition in the features folder creation
* [BUGFIX] RUM: Update Global RUM context when view is stopped
* [BUGFIX] RUM: Interactions use the window coordinates, and not the screen ones
* [FEATURE] RUM: Add compatibility with Android TV application (see our dedicated artifact to track TV actions)
* [FEATURE] Global: Provide an internal observability mechanism
* [IMPROVEMENT] Global: improve the local LogCat messages from the SDK
* [IMPROVEMENT] RUM: allow client side sampling for RUM Resource tracing
* [IMPROVEMENT] RUM: Disable Vitals collection when app's in background
* [IMPROVEMENT] RUM: Reduce the size of events sent

# 1.12.0 / 2022-04-11

* [BUGFIX] Core: Internal attributes coming from cross-platform are removed after being read
* [BUGFIX] RUM: Ensure Crash report works even when there're no active view [#849](https://github.com/DataDog/dd-sdk-android/issues/849) (Thanks [@emichaux](https://github.com/emichaux))
* [BUGFIX] RUM: Span created from network requests stop sending the query params in the `resource` attribute
* [BUGFIX] RUM: Ongoing action completes when a new view starts
* [FEATURE] RUM: Allow tracking browser RUM events from Webviews
* [FEATURE] RUM: Add support to Jetpack Compose
* [IMPROVEMENT] Logs: Support adding org.json.JSONObject attributes to Loggers [#588](https://github.com/DataDog/dd-sdk-android/issues/588) (Thanks [@fleficher](https://github.com/fleficher))
* [IMPROVEMENT] RUM: Automatically track Activity Intents
* [IMPROVEMENT] RUM: Collect RUM events during application launch
* [IMPROVEMENT] RUM: Remove RUM Action automatic filtering
* [IMPROVEMENT] Global: Prevent 3rd party/system dependency calls from crashing the host application
* [IMPROVEMENT] Global: Use the cache folder to store batch files

# 1.11.1 / 2022-01-06

* [BUGFIX] RUM: Prevent potential crash when targeting Android SDK 31 [#709](https://github.com/DataDog/dd-sdk-android/issues/709) (Thanks [@mattking-chip](https://github.com/mattking-chip))

# 1.11.0 / 2021-12-07

* [BUGFIX] RUM: Fix Memory Vital downscaled on Android
* [BUGFIX] RUM: Prevent potential crash in DatadogExceptionHandler [#749](https://github.com/DataDog/dd-sdk-android/issues/749) (Thanks [@ribafish](https://github.com/ribafish))
* [BUGFIX] RUM: Prevent potential crash in WindowCallbackWrapper
* [BUGFIX] RUM: Prevent potential crash NdkCrashReportsPlugin
* [BUGFIX] RUM: Ensure all crash information are saved
* [BUGFIX] Global: Prevent crash on init on KitKat devices [#678](https://github.com/DataDog/dd-sdk-android/issues/678) (Thanks [@eduardb](https://github.com/eduardb))
* [FEATURE] RUM: Add new Mobile Vitals attributes
* [FEATURE] RUM: Adds an optional `RumSessionListener` in the `RumMonitor.Builder` to know when a session starts, and what its UUID is
* [FEATURE] Global: Allow user to set a custom proxy for data intake [#592](https://github.com/DataDog/dd-sdk-android/issues/592) (Thanks [@ruXlab](https://github.com/ruXlab))
* [IMPROVEMENT] RUM: Associate Logs and Traces with RUM Action
* [IMPROVEMENT] RUM: Tag RUM Resources as `native` by default (instead of `xhr`)
* [IMPROVEMENT] RUM: Sanitize NDK crash stacktraces
* [IMPROVEMENT] RUM: Enrich RUM Errors with the Throwable's message
* [IMPROVEMENT] Global: Update the intake request for Datadog's API v2
* [IMPROVEMENT] Global: Add support to US5 endpoint
* [IMPROVEMENT] RUM: Prevent Get leaking memory with OkHttp ResponseBody objects
* [IMPROVEMENT] RUM: Add an action predicate to rename the action target

# 1.10.0 / 2021-09-02

* [BUGFIX] Global: Fix crash when using old OkHttp dependency [#658](https://github.com/DataDog/dd-sdk-android/issues/658) (Thanks [@JessicaYeh](https://github.com/VladBytsyuk))
* [BUGFIX] Global: Prevent retrying endlessly data upload when Client Token is invalid
* [BUGFIX] Global: Support using DD Android SDK with Java 11
* [BUGFIX] Global: Support proper serialization of nested maps for custom attributes
* [BUGFIX] RUM: Ensure all crashes are reported to RUM
* [FEATURE] APM: Add Data Scrubbing for Spans
* [FEATURE] RUM: Detect ANR
* [FEATURE] RUM: Track Memory and CPU usage, as well as views' refresh rate
* [FEATURE] RUM: Track Actions, Resources and Errors when the application is in background (see `Configuration.Builder().trackBackgroundRumEvents(true).build()`)
* [FEATURE] RUM: Add data scrubbing for Long Tasks
* [IMPROVEMENT] RUM: Replace all `other` or `unknown` resources with xhr (ensuring end-to-end trace is enabled)
* [IMPROVEMENT] RUM: Let children events have the proper view.name attribute
* [IMPROVEMENT] RUM: Keep all custom Action even when a previous action is still active
* [IMPROVEMENT] Global: Update available endpoints (and match documentation names: `US1`, `US3`, `US1_FED` and `EU1`)
* [IMPROVEMENT] Global: All user info should be in usr.*

# 1.9.0 / 2021-06-07

* [BUGFIX] APM: Fix network tracing inconsistencies
* [BUGFIX] APM: Fix span with custom `MESSAGE` field [#522](https://github.com/DataDog/dd-sdk-android/issues/522) (Thanks [@JessicaYeh](https://github.com/JessicaYeh))
* [BUGFIX] Logs: Fix tag name in Timber `DatadogTree` [#483](https://github.com/DataDog/dd-sdk-android/issues/483) (Thanks [@cfa-eric](https://github.com/cfa-eric))
* [BUGFIX] RUM: Ensure View linked events count is correct when events are discarded
* [BUGFIX] RUM: Fix Resource network timings
* [BUGFIX] APM: Fix span logs timestamp conversion
* [FEATURE] RUM: Detect Long Tasks (tasks blocking the main thread)
* [FEATURE] RUM: add a callback to enrich RUM Resources created from OkHttp Requests
* [IMPROVEMENT] RUM: Remove the "Application crash detected" prefix and ensure the message is kept
* [IMPROVEMENT] RUM: Add warning when a RUM Action is dropped

# 1.8.1 / 2021-03-04

* [BUGFIX] RUM/APM: handle correctly known hosts in global configuration and interceptors [#513](https://github.com/DataDog/dd-sdk-android/issues/513) (Thanks [@erawhctim](https://github.com/erawhctim))

# 1.8.0 / 2021-02-25

* [BUGFIX] Global: handle correctly incorrect domain names in Interceptors' known hosts
* [BUGFIX] RUM: RUM Context was bundled in spans even when RUM was not enabled
* [FEATURE] Global: Allow user to configure the Upload Frequency (see `Configuration.Builder().setUploadFrequency(…).build()`)
* [FEATURE] Global: Allow user to configure the Batch Size (see `Configuration.Builder().setBatchSize(…).build()`)
* [FEATURE] RUM: Customize Views' name
* [FEATURE] RUM: Send NDK Crash related RUM Error
* [FEATURE] RUM: Track custom timings in RUM Views (see `GlobalRum.get().addTiming("<timing_name>")`)
* [FEATURE] RUM: Provide a PII Data Scrubbing feature (see `Configuration.Builder().setRum***EventMapper(…).build()`)
* [FEATURE] RUM: Send NDK Crash related RUM Error
* [IMPROVEMENT] APM: Stop duplicating APM errors as RUM errors
* [IMPROVEMENT] Logs Align the 'error.kind' attribute value with RUM Error 'error.type'
* [IMPROVEMENT] RUM: Get a more accurate Application loading time
* [IMPROVEMENT] RUM: Add a variant tag on RUM events

# 1.7.0 / 2021-01-04

* [BUGFIX] RUM: fix RUM Error timestamps
* [BUGFIX] RUM: calling `GlobalRum.addAttribute()` with a `null` value would make the application crash
* [BUGFIX] RUM: Actions created with type Custom where sometimes dropped
* [FEATURE] Global: Add support for GDPR compliance feature (see `Datadog.setTrackingConsent()`)
* [FEATURE] Global: Allow setting custom user specific attributes (see `Datadog.setUserInfo()`)
* [IMPROVEMENT] Crash Report: Handle SIGABRT signal in the NDKCrashReporter
* [OTHER] Global: Remove deprecated APIs and warn about future deprecations
* [OTHER] Global: Remove all flavors from sample (allowing to get faster build times)

# 1.6.1 / 2020-11-13

* [BUGFIX] Global: Ensure the network status is properly retrieved on startup

# 1.6.0 / 2020-10-31

* [BUGFIX] RUM: Extend continuous RUM action scope if Resources are still active
* [BUGFIX] RUM: Resources are linked with the wrong Action
* [BUGFIX] Global: Validate the env value passed in the DatadogConfig.Builder
* [BUGFIX] RUM: prevent `trackInterations()` from messing with the Application's theme
* [BUGFIX] Global: Remove unnecessary transitive dependencies from library [#396](https://github.com/DataDog/dd-sdk-android/issues/396) (Thanks [@rashadsookram](https://github.com/rashadsookram))
* [BUGFIX] Global: Prevent a crash in CallbackNetworkProvider
* [FEATURE] Global: Provide an RxJava integration (`dd-sdk-android-rx`)
* [FEATURE] Global: Provide a Coil integration (`dd-sdk-android-coil`)
* [FEATURE] Global: Provide a Fresco integration (`dd-sdk-android-coil`)
* [FEATURE] Global: Provide a SQLDelight integration (`dd-sdk-android-sqldelight`)
* [FEATURE] Global: Provide a Kotlin Coroutines/Flow integration (`dd-sdk-android-ktx`)
* [FEATURE] Global: Provide an extension for SQLiteDatabase integration (`dd-sdk-android-ktx`)
* [FEATURE] RUM: Add a utility to track various resource loading (`RumResourceInputStream`)
* [FEATURE] RUM: Add an extensions to track Android resources and assets as RUM Resources (`dd-sdk-android-ktx`)
* [FEATURE] RUM: Add the APM trace information in the RUM Resource
* [FEATURE] RUM: Track spans with error as RUM Error
* [IMPROVEMENT] Global: Delay the upload of data in case of network exceptions
* [IMPROVEMENT] CrashReport: Add application information in crashes

# 1.5.2 / 2020-09-18

* [BUGFIX] Global: Prevent a crash when sending data. See [#377](https://github.com/DataDog/dd-sdk-android/issues/377) (Thanks [@ronak-earnin](https://github.com/ronak-earnin))

# 1.5.1 / 2020-09-03

* [BUGFIX] RUM: Make sure the RUM data is sent in applications obfuscated or shrunk with Proguard/R8

# 1.5.0 / 2020-08-12

* [FEATURE] RUM: Add a RUM tracking feature:
    - Track User sessions
    - Track Activities or Fragments as Views (or use manual tracing)
    - Track Resources (network requests)
    - Track User interactions (Tap, Scroll, Swipe)
    - Track Errors and crashes
* [FEATURE] RUM: Add helper Interceptor to track OkHttp requests
* [FEATURE] RUM: Add helper WebViewClient and WebChromeClient implementations to track WebView resources
* [FEATURE] RUM: Add helper library to track Glide requests and errors
* [FEATURE] CrashReport: Add a helper library to detect C/C++ crashes in Android NDK
* [FEATURE] Global: add a method to clear all local unsent data
* [BUGFIX] APM: Fix clock skew issue in traced requests
* [BUGFIX] Logs: Prevent Logcat noise from our SDK when running Robolectric tests
* [IMPROVEMENT] Global: Enhance the SDK performance and ensure it works properly in a multi-process application
* [OTHER] Global: The DatadogConfig needs a valid environment name (`envName`), applied to all features
* [OTHER] Global: The serviceName by default will use your application's package name
* [OTHER] Global: The logs and spans sent from the sdk can be found with the filter `source:android`

# 1.4.3 / 2020-06-25

* [IMPROVEMENT] Global: The `source` tag on logs and trace now uses `android` instead of ~~`mobile`~~

# 1.4.2 / 2020-06-12

* [BUGFIX] Global: Fix data upload (some payloads could rarely be malformed)

# 1.4.1 / 2020-05-06

* [BUGFIX] Trace: Fix spans intake (some spans could be missing)

# 1.4.0 / 2020-05-05

* [FEATURE] Global: Update the SDK initialization code
* [FEATURE] Global: Add a Kotlin extension module with Kotlin specific integrations
* [FEATURE] APM: Implement OpenTracing specifications
* [FEATURE] APM: Add helper methods to attach an error to a span
* [FEATURE] APM: Add helper Interceptor to trace OkHttp requests
* [FEATURE] Logs: Add sampling option in the Logger
* [IMPROVEMENT] Logs: Make the log operations thread safe
* [BUGFIX] Logs: Fix rare crash on upload requests
* [BUGFIX] Global: Prevent OutOfMemory crash on upload. See [#164](https://github.com/DataDog/dd-sdk-android/issues/164) (Thanks [@alparp27](https://github.com/alparp27))

# 1.3.1 / 2020-04-30

### Changes

* [BUGFIX] Fix ConcurrentModificationException crash in the FileReader class. See [#234](https://github.com/DataDog/dd-sdk-android/issues/234) (Thanks [@alparp27](https://github.com/alparp27))

# 1.3.0 / 2020-03-02

### Changes

* [FEATURE] Logs: Add the caller class name as a tag in the LogcatLogHandler (only when app is in Debug)
* [FEATURE] Logs: Allow adding a `JsonElement` as Attribute
* [FEATURE] CrashReport: Let Crash logs use the EMERGENCY log level
* [FEATURE] Global: Warn developers on SDK errors in the Logcat (cf `Datadog.setVerbosity()`)
* [FEATURE] Global: Expose the `Datadog.isInitialized()` method to the public API
* [OTHER] Deprecate the `Datadog.switchEndpoint()` method
* [OTHER] Fail silently when the SDK is not initialized

# 1.2.2 / 2020-02-26

### Changes

* [BUGFIX] Fix invalid dependency group in `dd-sdk-android-timber`. See [#147](https://github.com/DataDog/dd-sdk-android/issues/147) (Thanks [@mduong](https://github.com/mduong), [@alparp27](https://github.com/alparp27), [@rafaela-stockx](https://github.com/rafaela-stockx))

# 1.2.1 / 2020-02-19

### Changes

* [BUGFIX] Fix invalid dependency version in `dd-sdk-android-timber`. See [#138](https://github.com/DataDog/dd-sdk-android/issues/138) (Thanks [@mduong](https://github.com/mduong))

# 1.2.0 / 2020-01-20

### Changes

* [BUGFIX] Fail silently when trying to initialize the SDK twice. See #86 (Thanks [@Vavassor](https://github.com/Vavassor))
* [BUGFIX] Publish the Timber artifact automatically. See #90 (Thanks [@Macarse](https://github.com/Macarse))
* [FEATURE] Create a Crash Handler : App crashes will be automatically logged.
* [FEATURE] Downgrade OkHttp4 to OkHttp3
* [FEATURE] Make Library compatible with API 19+
* [FEATURE] Trigger background upload when the app is used offline
* [FEATURE] Use DownloadSpeed and signal strength to add info on connectivity
* [FEATURE] Use Gzip for log upload requests
* [OTHER] Analyse Benchmark reports in the CI
* [OTHER] Fix the flaky test in DataDogTimeProviderTest
* [OTHER] Generate a report on the SDK API changes ([dd-sdk-android/apiSurface](https://github.com/DataDog/dd-sdk-android/blob/f68d577ece9599dc4b1bf382688edf14cf20e9ef/dd-sdk-android/apiSurface))

# 1.1.1 / 2020-01-07

### Changes

* [BUGFIX] Fix crash on Android Lollipop and Nougat

# 1.1.0 / 2020-01-06

### Changes

* [BUGFIX] Make the packageVersion field optional in the SDK initialisation
* [BUGFIX] Fix timestamp formatting in logs
* [FEATURE] Add a developer targeted logger
* [FEATURE] Add user info in logs
* [FEATURE] Create automatic Tags / Attribute (app / sdk version)
* [FEATURE] Integrate SDK with Timber
* [IMPROVEMENT] Remove the obfuscation in the logs (faster local processing)
* [IMPROVEMENT] Implement a modern NetworkInfoProvider

# 1.0.0 / 2019-12-17

### Changes

* [BUGFIX] Make sure no logs are lost
* [FEATURE] Allow adding a throwable to logged messages
* [FEATURE] Automatically add the Logger name and thread to the logged messages
* [FEATURE] Allow Changing the endpoint between US and EU servers
* [FEATURE] Allow logger to add attributes for a single log
* [IMPROVEMENT] Remove the usage of the Android WorkManager
* [IMPROVEMENT] Improved overall performances
* [IMPROVEMENT] Disable background job when network or battery are low
* [OTHER] Secure the project with lints, tests and benchmarks
