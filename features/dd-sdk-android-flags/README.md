# Datadog Feature Flags SDK for Android

The Datadog Feature Flags SDK for Android allows you to evaluate feature flags and experiments in your Android application and automatically send flag evaluation data to Datadog for monitoring and analysis.

## Getting started

Add the Datadog Feature Flags SDK to your application's `build.gradle.kts` file:

```kotlin
dependencies {
    implementation("com.datadoghq:dd-sdk-android-flags:<latest-version>")
    
    // Recommended: RUM integration drives analysis and enriches RUM session data
    implementation("com.datadoghq:dd-sdk-android-rum:<latest-version>")
}
```

### Initial setup

Before enabling the Feature Flags feature, you must first initialize the Datadog SDK. See the [Datadog Android SDK setup documentation][1] for details.

```kotlin
// Initialize the core Datadog SDK first
val coreConfiguration = Configuration.Builder(
    clientToken = "<YOUR_CLIENT_TOKEN>",
    env = "<YOUR_ENVIRONMENT>",
    variant = "<YOUR_APP_VARIANT>"
)
    .build()

Datadog.initialize(this, coreConfiguration, trackingConsent)
```

### (Recommended) Enable RUM in your application

RUM session data is enriched with Feature Flag evaluations and is used to drive the analysis for your Feature Flags. Skip this step if RUM is already configured
or you are opting out of the RUM integration.

```kotlin
val rumConfig = RumConfiguration.Builder(applicationId = "<YOUR_RUM_APPLICATION_ID>")
    .build()
    
Rum.enable(rumConfig)
```

If RUM is not enabled, the Flags SDK works normally but flag evaluations will not appear in RUM views.

## Setup

### Enable the Feature Flags Feature

After initializing the Datadog SDK, enable the Feature Flags feature:

```kotlin
val flagsConfig = FlagsConfiguration.Builder().build()
Flags.enable(flagsConfig)
```

### Configuration options

The `FlagsConfiguration.Builder` supports the following options:

#### Disable RUM integration

By default, flag evaluations are automatically sent to RUM (Real User Monitoring) and attached to the current view if RUM is enabled. You can disable this integration:

```kotlin
val flagsConfig = FlagsConfiguration.Builder()
    .rumIntegrationEnabled(false)
    .build()
```

**Note:** This setting only has an effect if you have enabled RUM (see [Initial setup](#initial-setup) section). If RUM is not enabled, flag evaluations are not sent to RUM regardless of this setting.

#### Disable exposure tracking

By default, flag evaluations are tracked and sent to Datadog's exposure intake endpoint. You can disable this:

```kotlin
val flagsConfig = FlagsConfiguration.Builder()
    .trackExposures(false)
    .build()
```

With `trackExposures(false)`, the SDK sends no exposure events to Datadog. The OpenFeature `ExposureHook` still reports correct exposure decisions. See [Exposures in your own data store](../dd-sdk-android-flags-openfeature/README.md#exposures-in-your-own-data-store).

To stop tracking for one client only, for example a client that previews flag values, set the options on its builder:

```kotlin
val previewClient = FlagsClient.Builder("preview")
    .trackExposures(false)
    .trackEvaluations(false)
    .build()
```

These client options can only turn off tracking that `FlagsConfiguration` turns on. A client name that is already registered keeps its original options, so use a separate client name for each set of options.

#### Configure custom endpoints

For testing or proxy purposes, you can configure custom endpoints:

```kotlin
val flagsConfig = FlagsConfiguration.Builder()
    .useCustomFlagEndpoint("https://your-proxy.example.com/flags")
    .useCustomExposureEndpoint("https://your-proxy.example.com/exposure")
    .build()
```

#### Load only selected flags

To load only the flags that your app uses, set a flag selection. The server returns only the flags that have any of the tags or whose key matches any of the key patterns:

```kotlin
val flagsConfig = FlagsConfiguration.Builder()
    .flagSelection(
        tags = listOf("mobile"),
        keyPatterns = listOf("checkout-*")
    )
    .build()
```

- Tags match exactly. A key pattern matches the whole flag key, and only `*` is a wildcard.
- Each list accepts at most 31 values of at most 200 UTF-8 bytes each. If the selection is over a limit, the SDK logs an error and loads all flags.
- Evaluating a flag outside the selection returns the default value with `ErrorCode.FLAG_NOT_FOUND`.
- The selection applies to every `FlagsClient`.

See the `flagSelection` KDoc for the complete rules.

## Use the Feature Flags SDK

### Create a Flags client

After enabling the Feature Flags feature, create a `FlagsClient` to evaluate flags:

```kotlin
// Create a default client
val client = FlagsClient.Builder().build()

// Or create a named client for specific use cases
val analyticsClient = FlagsClient.Builder("analytics").build()
```

### Authorize assignment downloads for a subject

Subject authorization prevents the SDK from returning cached flag assignments for one subject (targeting key) while
the app requests assignments for another subject. If your environment requires subject authorization, get a JWT for
the subject from your backend. Then pass the complete evaluation context, including the token in the
`dd_assignment_token` attribute, in a single `setEvaluationContext` call:

```kotlin
client.setEvaluationContext(
    EvaluationContext(
        targetingKey = "user-123",
        attributes = mapOf(
            "country" to "US",
            "dd_assignment_token" to jwtFromYourBackend
        )
    )
)
```

- Your backend signs the token. Keep the private signing key on the backend.
- Before the token expires, call `setEvaluationContext` again with the complete context and a new token.
- With a custom flag endpoint, the proxy must forward the `DD-Assignment-Token` header.
- While a token is set, cached assignments for a different targeting key are not used. Until the download succeeds,
  evaluation returns the default value with `ErrorCode.GENERAL`.

The SDK sends the token only in the request header and does not validate it. See the `EvaluationContext.attributes`
KDoc for the complete rules.

### Exclude a subject from experimentation

Configure the client to honor `dd_experimentation_opt_out_at`:

```kotlin
val client = FlagsClient.Builder()
    .experimentationOptOutMode(ExperimentationOptOutMode.IMMEDIATE)
    .build()

client.setEvaluationContext(
    EvaluationContext(
        targetingKey = "user-123",
        attributes = mapOf("dd_experimentation_opt_out_at" to "2026-10-21T10:00:00Z")
    ),
    object : EvaluationContextCallback {
        override fun onSuccess() {
            val enabled = client.resolveBooleanValue("new-feature", false)
            // Use the resolved value here.
        }

        override fun onFailure(error: Throwable) {
            // Keep the application's default behavior and handle the error here.
        }
    }
)
```

| Mode | Behavior when the subject timestamp is present |
| --- | --- |
| `DISABLED` (default) | Ignore the timestamp. |
| `IMMEDIATE` | Exclude all experiment allocations, including experiments already in progress. |
| `FUTURE_EXPERIMENTS_ONLY` | Continue experiments activated before the timestamp. Exclude newer experiments and those with unknown activation times. |

- Provide the stored opt-out timestamp of the subject in ISO 8601 format with a `Z` or `±HH:mm` offset. Do not
  replace it with the current time on each launch. Omit the attribute to permit experimentation.
- An invalid timestamp returns default values with `ErrorCode.INVALID_CONTEXT`.
- In an enabled mode, call `setEvaluationContext` at startup. Until assignments for that context are available,
  evaluation returns default values with `ErrorCode.PROVIDER_NOT_READY`.
- Callbacks run on a background thread. If a newer context replaces the request, the callback fails with
  `FlagsContextSupersededException`. Treat it as cancellation.
- With a custom flag endpoint, the proxy must keep `data.attributes.evaluation_options` in requests and responses.
- Immediate withdrawal can change the experience of an enrolled subject. Account for this change in experiment analysis.

See the `ExperimentationOptOutMode` and `EvaluationContextCallback` KDoc for the complete rules.

### Control evaluation telemetry

Enable the local telemetry control when creating a client:

```kotlin
import com.datadog.android.flags.FlagsClient
import com.datadog.android.flags.setEvaluationTelemetryOptOut

val client = FlagsClient.Builder("app")
    .enableEvaluationTelemetryOptOutParameter(true)
    .build()

// Your application owns this decision.
client.setEvaluationTelemetryOptOut(customerOptedOut)
```

When `customerOptedOut` is `true`, the client stops new evaluation events, counts, and automatic RUM flag annotations. Flag values and exposure logging do not change. Set it to `false` to resume evaluation telemetry.

Use the typed setter. A string `"true"` in the evaluation context does not turn on opt-out. The [OpenFeature provider](../dd-sdk-android-flags-openfeature/README.md#control-evaluation-telemetry) accepts a boolean context attribute instead. This control does not replace SDK tracking consent.

### Set evaluation context

Before evaluating flags, set the evaluation context with a targeting key and optional attributes:

```kotlin
val context = EvaluationContext(
    targetingKey = "user-123",
    attributes = mapOf(
        "email" to "user@example.com",
        "plan" to "premium",
        "age" to "25"
    )
)

client.setEvaluationContext(context)
```

**Notes**
- The targeting key must be consistent for the same user or entity to ensure consistent flag evaluation across requests. Common targeting keys include user ID, device ID, or session ID.
- For anonymous or unauthenticated users, use a **persistent UUID** as the targeting key:
  - **Proper traffic splitting**: A unique identifier ensures users are distributed correctly across flag variations.
  - **Consistent experience**: Persistence means the same user always sees the same flag values (consistent bucketing).
  - Generate the UUID once and persist it locally (for example, in `SharedPreferences`).
  - Transition to a user ID when the user authenticates.
- All attribute values must be strings. Convert numbers, booleans, and other types to strings before passing them.

### Evaluate feature flags

The `FlagsClient` provides two ways to resolve flag values:

- **Convenience methods** (`resolveBooleanValue`, `resolveStringValue`, etc.): Simple methods that return just the value
- **Detailed resolution method** (`resolve`): Returns comprehensive resolution details, including error information and metadata

#### Convenience methods

Use these methods when you only need the flag value:

**Boolean flags**
```kotlin
val isNewFeatureEnabled = client.resolveBooleanValue("new-feature-enabled", false)
```

**String flags**
```kotlin
val theme = client.resolveStringValue("app-theme", "light")
```

**Numeric flags**
```kotlin
// Integer values
val maxRetries = client.resolveIntValue("max-retry-count", 3)

// Double values
val discountPercentage = client.resolveDoubleValue("discount-rate", 0.0)
```

Any numeric flag can be read with either method. `resolveIntValue` returns the value only when it is a whole number within `Int` range, such as `5` or `5.0`. `resolveDoubleValue` returns the nearest `Double`, and returns a whole value only when the `Double` has exactly that value. Otherwise, both methods return the default value, and `resolve()` reports `TYPE_MISMATCH` or `PARSE_ERROR`.

**Structured flags**
```kotlin
val defaultConfig = JSONObject("""{"timeout": 30, "retries": 3}""")
val config = client.resolveStructureValue("api-config", defaultConfig)

val timeout = config.getInt("timeout")
val retries = config.getInt("retries")
```

#### Detailed resolution method

Use the `resolve()` method when you need additional information about flag resolution, such as:
- The variant identifier (for example, "control", "treatment")
- The reason for the resolved value (for example, `TARGETING_MATCH`, `DEFAULT`, `ERROR`)
- Error codes and messages for debugging
- Flag metadata for analytics

```kotlin
val result = client.resolve("feature-enabled", false)

// Access the resolved value
val featureEnabled = result.value

// Check for errors
if (result.errorCode != null) {
    println("Flag resolution failed: ${result.errorMessage}")
} else {
    println("Flag resolved successfully")
    
    // Access variant information
    result.variant?.let { variant ->
        println("Variant: $variant")
    }
    
    // Access resolution reason
    result.reason?.let { reason ->
        println("Reason: $reason")
    }
    
    // Access flag metadata
    result.flagMetadata?.forEach { (key, value) ->
        println("Metadata: $key = $value")
    }
}
```

##### Detailed resolution properties
- `value: T` - The resolved flag value (always present, either from evaluation or default)
- `variant: String?` - Optional identifier for the resolved variant
- `reason: String?` - Optional explanation of why this value was resolved
- `errorCode: ErrorCode?` - Optional error code (null indicates success)
- `errorMessage: String?` - Optional human-readable error message
- `flagMetadata: Map<String, Any>?` - Optional metadata associated with the flag

##### Split features

When the selected split has features for application hooks, `flagMetadata` contains one entry for each of them, with the key `__dd_feature.<feature key>`. For example, a holdout gives `__dd_feature.holdout.key`, `__dd_feature.holdout.assignment_group` and `__dd_feature.holdout.should_include_in_holdout_analysis`. A value is a `String`, `Double` or `Boolean`. Other `__dd_` entries are internal and can change without notice.

##### Error codes
- `FLAG_NOT_FOUND` - The flag could not be found
- `PARSE_ERROR` - Error parsing the flag value
- `TYPE_MISMATCH` - The flag value's type doesn't match the expected type, such as a fractional value read with `resolveIntValue`
- `TARGETING_KEY_MISSING` - No targeting key was provided
- `INVALID_CONTEXT` - The evaluation context is invalid
- `PROVIDER_NOT_READY` - The provider is not yet ready
- `PROVIDER_FATAL` - The provider encountered a fatal error
- `GENERAL` - A general error occurred

### Retrieve existing clients

You can retrieve a previously created client by name:

```kotlin
// Retrieve the default client
val client = FlagsClient.get()

// Retrieve a named client
val analyticsClient = FlagsClient.get("analytics")
```

**Note:** If you call `get()` before calling `build()` for that client name, a no-op client is returned that always returns default values and logs an error.

### Wait for the first flags

`client.onFirstFlags` notifies each registration once, when the client installs its first flags from the disk
cache or the network. The event contains all keys of that first configuration, which can be empty.
For an Activity that owns a `client`:

```kotlin
import com.datadog.android.flags.FlagsSubscription
import timber.log.Timber

private var firstFlagsSubscription: FlagsSubscription? = null

override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    firstFlagsSubscription = client.onFirstFlags { event ->
        Timber.i("First installed flag keys: %s", event.flagsChanged)
    }
}

override fun onDestroy() {
    firstFlagsSubscription?.unsubscribe()
    super.onDestroy()
}
```

- If the first flags are already available, the callback runs before `onFirstFlags` returns. Otherwise, it runs on a
  background thread. Dispatch UI work to the main thread.
- Unsubscribe when the owner is destroyed, to release the callback.
- This is not a readiness signal. Call `setEvaluationContext` and use `client.state` to track readiness.

The [Kotlin sample](../../sample/kotlin/src/main/kotlin/com/datadog/android/sample/SampleApplication.kt)
registers an application-lifetime callback, logs keys, and evaluates `"my-flag-key"` with default `false`.

## Evaluation telemetry privacy

By default, evaluation telemetry contains a SHA-256 hash of the targeting key, not the key itself. The SDK sends raw
targeting keys only when the assignment response allows full evaluation data. This setting does not change
evaluation inputs, assignment requests, exposure events, or the RUM integration. `trackEvaluations(false)` turns off
evaluation telemetry.

## Usage attribution

Flag requests send the SDK's `service` in the `dd-service` header, so Usage Attribution can split Feature Flags
usage by `service`. It is the same service RUM reports: the one set in the core `Configuration`, or else the
package name.

## Integration with RUM

When RUM is enabled in your application and RUM integration is enabled in the Flags configuration (default), flag evaluations are automatically:
- Attached to the current RUM view
- Visible in the Datadog RUM dashboard
- Associated with user sessions for analysis

This allows you to correlate feature flag usage with application performance, errors, and user behavior.

## Prerequisites for RUM integration
1. Add the `dd-sdk-android-rum` dependency to your project
2. Enable RUM before initializing the Flags feature (see [Initial setup](#initial-setup) section)
3. Ensure `rumIntegrationEnabled` is set to `true` in your `FlagsConfiguration` (this is the default)

If RUM is not enabled, the Flags SDK will continue to work normally, but flag evaluations will not appear in RUM views.

## Best practices

- **Consistent targeting keys**: Use consistent targeting keys (for example, user ID) to ensure users see consistent feature flag values across sessions.
- **Provide meaningful defaults**: Always provide sensible default values that maintain core functionality if flag evaluation fails.
- **Set context early**: Set the evaluation context as early as possible in your application lifecycle, typically after user authentication.
- **Use named clients**: Use named clients if necessary to organize flags by domain (for example, "analytics", "ui", "experiments")
- **Convert values to strings**: Remember to convert all attribute values to strings before passing them to `EvaluationContext`.

## Further reading

For more information on Feature Flags in Datadog, see the [official Feature Flags documentation][2].

[1]: https://docs.datadoghq.com/real_user_monitoring/application_monitoring/android/setup
[2]: https://docs.datadoghq.com/getting_started/feature_flags/
