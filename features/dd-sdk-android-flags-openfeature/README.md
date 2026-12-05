# Datadog OpenFeature Provider for Android

The Datadog OpenFeature Provider for Android allows you to use the [OpenFeature](https://openfeature.dev/) standard API with Datadog's Feature Flagging and Experimentation platform.

## What is OpenFeature?

OpenFeature is a vendor-neutral, community-driven specification and SDK for feature flagging. It provides a unified API for feature flag evaluation that works across different providers, making it easy to switch vendors or integrate multiple feature flag systems.

## Getting started

### Prerequisites

Before using the OpenFeature provider, you must:
1. Set up the core Datadog SDK (see [Datadog Android SDK setup documentation][1])
2. Enable the Datadog Feature Flags feature (see [dd-sdk-android-flags README](../dd-sdk-android-flags/README.md))

### Add dependencies

Add both the Datadog Feature Flags SDK and OpenFeature Provider to your application's `build.gradle.kts` file:

```kotlin
dependencies {
    implementation("com.datadoghq:dd-sdk-android-flags:<latest-version>")
    implementation("com.datadoghq:dd-sdk-android-flags-openfeature:<latest-version>")

    // Recommended: RUM integration to correlate flags and RUM session data
    implementation("com.datadoghq:dd-sdk-android-rum:<latest-version>")
}
```

### Initial setup

1. Initialize the Datadog SDK and enable the Feature Flags feature:

```kotlin
// Initialize the core Datadog SDK
val coreConfiguration = Configuration.Builder(
    clientToken = "<YOUR_CLIENT_TOKEN>",
    env = "<YOUR_ENVIRONMENT>",
    variant = "<YOUR_APP_VARIANT>"
).build()

Datadog.initialize(this, coreConfiguration, trackingConsent)

// Enable the Feature Flags feature
val flagsConfig = FlagsConfiguration.Builder().build()
Flags.enable(flagsConfig)
```

2. (Recommended) Enable RUM for enriched feature flag analytics:

```kotlin
val rumConfig = RumConfiguration.Builder(applicationId = "<YOUR_RUM_APPLICATION_ID>")
    .build()

Rum.enable(rumConfig)
```

> **Note:** RUM integration is automatically enabled in the Feature Flags module. See [Disable RUM integration](#disable-rum-integration).


## Setup

### Create and configure the OpenFeature provider

Create a `FlagsClient` and convert it to an OpenFeature provider using the `asOpenFeatureProvider()` extension function:

```kotlin
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import dev.openfeature.kotlin.sdk.OpenFeatureAPI

// Create a FlagsClient and convert to OpenFeature provider
val provider = FlagsClient.Builder().build().asOpenFeatureProvider()

// Set it as the OpenFeature provider
OpenFeatureAPI.setProviderAndWait(provider)
```

### Configuration options

You can configure the underlying `FlagsClient` before converting it to an OpenFeature provider:

#### Authorize assignment downloads for a subject

Subject authorization prevents the SDK from returning cached flag assignments for one subject (targeting key) while
the app requests assignments for another subject. If your environment requires subject authorization, get a JWT for
the subject from your backend. Then pass the complete OpenFeature context, including the token in the
`dd_assignment_token` attribute, in a single `OpenFeatureAPI.setEvaluationContext` call:

```kotlin
OpenFeatureAPI.setEvaluationContext(
    ImmutableContext(
        targetingKey = "user-123",
        attributes = mapOf(
            "country" to Value.String("US"),
            "dd_assignment_token" to Value.String(jwtFromYourBackend)
        )
    )
)
```

The provider sends the token only in the reserved `DD-Assignment-Token` request header. It removes the token from the
Datadog targeting context, persistence, exposure data, evaluation telemetry, and logs.

**Note**: OpenFeature and application hooks can still read the token from the original OpenFeature context. OpenFeature
Kotlin SDK 0.6.2 uses a global provider and evaluation context, and named clients do not isolate that context. If hooks
or other consumers must not receive the token, use the native `FlagsClient` API instead of the shared OpenFeature
context.

Pass the token as a `Value.String`. If the value is `Value.Null`, missing, or an empty string, the provider sends no
header. For other value types, or strings that contain whitespace or characters other than printable ASCII, the
provider omits the token, logs a fixed warning that does not include the value, and sends the request without a token.
For details about same-subject fallback, cross-subject isolation, recovery, and server rejections, see
[Authorize assignment downloads for a subject](../dd-sdk-android-flags/README.md#authorize-assignment-downloads-for-a-subject).

#### Control evaluation telemetry

Enable the control on the underlying client. Supply your decision as a typed boolean in the OpenFeature context:

```kotlin
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.openfeature.asOpenFeatureProvider
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.OpenFeatureAPI
import dev.openfeature.kotlin.sdk.Value

val provider = FlagsClient.Builder("app")
    .enableEvaluationTelemetryOptOutParameter(true)
    .build()
    .asOpenFeatureProvider()

val initialContext = ImmutableContext(
        targetingKey = "user-123",
        attributes = mapOf(
            "dd_evaluation_telemetry_opt_out" to Value.Boolean(customerOptedOut)
        )
)
OpenFeatureAPI.setProviderAndWait(provider, initialContext = initialContext)

val enabled = OpenFeatureAPI.getClient().getBooleanValue("new-feature", false)
```

Only boolean `true` removes subject identifiers and evaluation context from new Flags evaluation EVP events. Evaluation counts and automatic RUM flag annotations continue. This setting does not remove ordinary RUM user or session identity, which may still be present on RUM views. Missing, false, null, strings, numbers, and other types preserve the configured evaluation detail level. Activation defaults to disabled.

Update the decision through `OpenFeatureAPI.setEvaluationContext`. The attribute remains available for targeting and exposure reporting. The provider converts it to a string for targeting, like other attributes. Attribute changes use the normal assignment refresh path.

Opting out anonymizes new evaluation reporting immediately. Opting the same subject back in also applies immediately. Switching to another subject does not restore identified reporting for an opted-out subject whose assignments remain active during a pending or failed refresh. The control does not change flag values or exposure logging. Targeting rules can still change assignments, and normal exposure deduplication applies.

Customer hooks, manual annotations, and unrelated telemetry remain unchanged. This control does not remove previously recorded events or existing RUM annotations. Exposure events can still contain subject data.

Each named client retains its original configuration. Use a different client name if you need a different activation setting.

#### Custom endpoints

```kotlin
val provider = FlagsClient.Builder()
    .useCustomFlagEndpoint("https://your-proxy.example.com/flags")
    .useCustomExposureEndpoint("https://your-proxy.example.com/exposure")
    .build()
    .asOpenFeatureProvider()
```

#### Disable RUM integration

```kotlin
val flagsConfig = FlagsConfiguration.Builder()
    .rumIntegrationEnabled(false)
    .build()
Flags.enable(flagsConfig)

val provider = FlagsClient.Builder().build().asOpenFeatureProvider()
```

### Exclude a subject from experimentation

Select `IMMEDIATE` to stop experimentation now, or `FUTURE_EXPERIMENTS_ONLY` to continue experiments activated before the subject's stored opt-out timestamp.
Configure the native client before wrapping it as a provider. The default is `DISABLED`.

```kotlin
val provider = FlagsClient.Builder()
    .experimentationOptOutMode(ExperimentationOptOutMode.IMMEDIATE)
    .build()
    .asOpenFeatureProvider()

OpenFeatureAPI.setEvaluationContext(
    ImmutableContext(
        targetingKey = "user-123",
        attributes = mapOf("dd_experimentation_opt_out_at" to Value.String("2026-10-21T10:00:00Z"))
    )
)
OpenFeatureAPI.setProviderAndWait(provider)
val enabled = OpenFeatureAPI.getClient().getBooleanValue("new-feature", false)
```

In either enabled mode, the attribute must be a timestamp string in the format described in the Flags README.
Omit it for subjects who can participate. Boolean, numeric, `Value.Instant`, structure, list, null, and malformed
values are invalid. For a `kotlin.time.Instant` within the supported year range, use `Value.String(instant.toString())`.
The provider returns defaults with `INVALID_CONTEXT` for invalid input. It does not convert non-string values into timestamps.
See the [native client behavior](../dd-sdk-android-flags/README.md#exclude-a-subject-from-experimentation) for delivery and cache behavior.

## Using the OpenFeature API

Once the provider is configured, you can use the standard OpenFeature Kotlin SDK API to evaluate feature flags:

```kotlin
import dev.openfeature.kotlin.sdk.ImmutableContext
import dev.openfeature.kotlin.sdk.Value

// Set evaluation context
OpenFeatureAPI.setEvaluationContext(
    ImmutableContext(
        targetingKey = "user-123",
        attributes = mapOf(
            "email" to Value.String("user@example.com"),
            "plan" to Value.String("premium")
        )
    )
)

// Get a client and evaluate flags
val client = OpenFeatureAPI.getClient()
val isEnabled = client.getBooleanValue("my-feature", false)
```

**Important notes:**
- The targeting key must be consistent for the same user or entity to ensure consistent flag evaluation across requests.
- For anonymous users, use a **persistent UUID** as the targeting key (persist it in a store such as `SharedPreferences`).

For complete details on using the OpenFeature API, including flag evaluation methods, hooks, state management, and events, see the [OpenFeature Kotlin SDK documentation](https://openfeature.dev/docs/reference/technologies/client/kotlin/)

## Evaluation telemetry privacy

The provider delegates telemetry protection and emission to the Android Flags SDK. It preserves
native evaluation-time consent metadata (`__dd_observe_full_evaluation_data`) for primitive and
structured results, including error/default results. It does not emit a second evaluation event
or hash targeting keys itself. Use the provider and Flags artifacts from the same SDK release;
see the [native privacy behavior](../dd-sdk-android-flags/README.md#evaluation-telemetry-privacy).

## Exposures in your own data store

To record exposures in your own data store, register an `ExposureHook`. Its callback receives each completed evaluation of the `DatadogFlagsProvider` that reaches the hook, with the Datadog exposure decision:

```kotlin
import com.datadog.android.flags.openfeature.ExposureHook

OpenFeatureAPI.addHooks(
    listOf(
        ExposureHook { evaluation ->
            if (evaluation.shouldSend()) {
                exposureQueue.add(
                    MyExposure(
                        flagKey = evaluation.flagKey,
                        variant = evaluation.variant,
                        allocationKey = evaluation.allocationKey,
                        subject = evaluation.targetingKey,
                        holdoutKey = evaluation.features["holdout.key"] as? String
                    )
                )
            }
        }
    )
)
```

`ExposureEvaluation` gives:

| Member | Meaning |
|---|---|
| `isExposure` | The evaluation succeeded and selected an allocation that logs exposures. Repeats are included. |
| `isCacheHit` | The subject was already exposed to the same allocation, variant and split. |
| `shouldSend()` | `isExposure` for a new or changed exposure. The SDK sends this exposure to Datadog when `trackExposures` is on. |
| `features` | The features of the selected split for application hooks, for example `holdout.key`, `holdout.assignment_group` and `holdout.should_include_in_holdout_analysis`. A value is a `String`, `Double` or `Boolean`. |
| `flagKey`, `variant`, `allocationKey`, `targetingKey` | The evaluated flag and the selected assignment. |
| `evaluationContext` | A copy of the evaluation context. |

The same features are in the flag metadata as `__dd_feature.<feature key>`, so other hooks can read them too. `__dd_feature.<feature key>` is the public metadata contract, and `ExposureHook` is the supported interface for exposure decisions. The other `__dd_` metadata entries are internal and can change.

To stop sending exposures to Datadog and keep only your own, use `FlagsConfiguration.Builder().trackExposures(false)`. The hook still reports the same decisions.

Turning off exposures for a single client works differently. A client built with `FlagsClient.Builder(name).trackExposures(false)` has evaluations that are not exposures. The hook reports `isExposure = false`, and the SDK records nothing for deduplication. A later evaluation through a client that tracks exposures still sends its exposure.

Keep in mind:

- The provider records the exposure in the final hook stage, after the provider and every `before` and `after` hook succeed. A failure in those stages prevents the exposure. Provider hooks run first in the final stage. If a later `finallyAfter` hook throws, the exposure stays recorded, OpenFeature rethrows the exception to the caller, and it skips the `finallyAfter` hooks after the failing one. An `ExposureHook` registered with `OpenFeatureAPI.addHooks` runs last in that stage, so OpenFeature skips its callback for that evaluation.
- Unless the client was built with `trackExposures(false)`, `FlagsClient` evaluations record exposures directly, in the same exposure cache as the provider, and reach Datadog without `ExposureHook`. A later OpenFeature evaluation of the same flag for the same subject is then a repeat while the same allocation, variant and split stay cached.
- With experimentation opt-out enabled, the provider checks the evaluation context again when it records the exposure. An evaluation whose context a newer context replaced is a non-exposure for both Datadog and `ExposureHook`.
- The provider records exposures in its own hook. Evaluate flags through an OpenFeature client: a direct call to a provider `get...Evaluation` method records no exposure.
- The callback runs on the evaluating thread. Do not do I/O in it: hand the data to a background queue.
- An exception from the callback does not affect the evaluation. The SDK logs the first one as a warning, and later ones at debug level. An `Error` from the callback reaches the caller of the evaluation, with the exposure already recorded.
- Exposures need the `DatadogFlagsProvider` as the OpenFeature provider, or a provider that wraps it and returns its `hooks` and its `metadata`. The provider records Datadog telemetry in its hooks, and `ExposureHook` finds each BYOL decision through its metadata. A wrapper that returns the metadata but drops the hooks can still invoke the BYOL callback, but the SDK records no Datadog telemetry. A composed provider such as `MultiProvider` skips provider hooks, so the SDK records no telemetry under it.
- Repeats are detected for recent subjects and flags in the current process only. The cache resets after a restart or when Flags observes tracking consent change from `NOT_GRANTED` to `PENDING` or `GRANTED`. The next eligible evaluation for each subject and flag reports `isCacheHit = false` and `shouldSend() = true`, even for assignments delivered before denial. This also applies when `FlagsConfiguration.Builder().trackExposures(false)` turns off Datadog delivery.
- An evaluation immediately after a grant request can race the cache reset. It can produce one duplicate exposure, or miss one if the assignment was cached during denial and is never evaluated again.

## Integration with RUM

When RUM is enabled in your application and RUM integration is enabled in the Flags configuration (default), flag evaluations are automatically:
- Attached to the current RUM view
- Visible in the Datadog RUM dashboard
- Associated with user sessions for analysis

This allows you to correlate feature flag usage with application performance, errors, and user behavior.

### Prerequisites for RUM integration

1. Add the `dd-sdk-android-rum` dependency to your project
2. Enable RUM before initializing the Flags feature (see [Initial setup](#initial-setup) section)
3. Ensure `rumIntegrationEnabled` is set to `true` in your `FlagsConfiguration` (this is the default)
4. Ensure `trackEvaluations` is set to `true` in your `FlagsConfiguration` (this is the default)

If RUM is not enabled, the OpenFeature provider will continue to work normally, but flag evaluations will not appear in RUM views.

## Best practices

- **Consistent targeting keys**: Use consistent targeting keys (user ID) to ensure users see consistent feature flag values across sessions.
- **Provide meaningful defaults**: Always provide sensible default values that maintain core functionality if flag evaluation fails.
- **Set context early**: Set the evaluation context as early as possible in your application lifecycle, typically after user authentication.
- **Attribute types**: The provider converts targeting attributes to strings. Supply `dd_evaluation_telemetry_opt_out` as `Value.Boolean` to control telemetry. The provider reads its type before conversion and retains the attribute for targeting and exposures.

## Differences from direct FlagsClient usage

The OpenFeature provider provides a standardized API but has some differences from using `FlagsClient` directly:

| Feature               | **FlagsClient**                       | **OpenFeature Provider**                  |
|-----------------------|---------------------------------------|-------------------------------------------|
| **API Standard**      | Datadog-specific                      | OpenFeature standard                      |
| **Evaluation Context**| Per client instance                   | Global/static context                     |
| **Structured Flags**  | Returns `JSONObject`                  | Returns `Value.Structure`                 |
| **Vendor Neutrality** | Datadog-specific                      | Vendor-neutral (easy to swap providers)   |
| **Type Safety**       | Kotlin-native types                   | OpenFeature `Value` types                 |
| **State Management**  | Manual listener registration          | Flow-based observation                    |


Choose the OpenFeature provider if:
- You want a vendor-neutral API
- You're already using OpenFeature in other parts of your application
- You want standardized hook support
- You prefer the static-context paradigm

Use `FlagsClient` directly if:
- You want the most direct integration with Datadog
- You prefer instance-based evaluation contexts
- You want to work with native Kotlin types directly
- You need fine-grained control over multiple independent contexts

## Further reading

- [OpenFeature Kotlin SDK documentation](https://openfeature.dev/docs/reference/technologies/client/kotlin/) - Complete API reference and usage guide
- [OpenFeature Specification](https://openfeature.dev/specification/) - OpenFeature standard specification
- [Datadog Feature Flags documentation][2] - Datadog Feature Flags platform documentation
- [Datadog Android SDK setup documentation][1] - Initial setup guide

[1]: https://docs.datadoghq.com/real_user_monitoring/application_monitoring/android/setup
[2]: https://docs.datadoghq.com/getting_started/feature_flags/
