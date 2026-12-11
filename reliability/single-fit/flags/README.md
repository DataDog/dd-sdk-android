# Android Flags integration tests

This JVM suite exercises the built native Flags SDK and Kotlin OpenFeature provider with the
existing `StubSDKCore`. Assignment responses and storage are controlled by the harness. Privacy
assertions inspect serialized events and the actual evaluations request factory's NDJSON body,
including a retry built from the same stored batch. No emulator or live backend is required.

## Run with project dependencies

```sh
./gradlew :features:dd-sdk-android-flags:testDebugUnitTest \
  :features:dd-sdk-android-flags-openfeature:testDebugUnitTest \
  :reliability:single-fit:flags:testReleaseUnitTest
```

`FlagsPrivacyTest` covers direct SDK and OpenFeature evaluation, the five consent states, mixed
consent before shutdown flush, stable error/default counts, context omission, original assignment
inputs, offline cache restoration, failed refresh, retry payloads, missing/empty/malformed targeting
keys in both consent modes, valid Unicode including surrogate pairs, object-result metadata, tracking
disable, retained native snapshots, and pending/invalid requested-subject errors in both
experimentation opt-out modes using the latest accepted response's consent, with protection enabled
before any accepted response. `FlagsBridgePrivacyTest` exercises both evaluation-only
bridge overloads with retained consent, successful and default/error evaluations, unknown error
codes, distinct omitted and empty telemetry keys, and no exposure or RUM side effects. The bridge
fixtures use `doLog=true` to prove that evaluation-only hooks do not trigger exposure logging.
`FlagsPrivacyTest` uses `doLog=false` to verify that it cannot suppress evaluation telemetry. Existing
processor unit tests cover concurrent recording, draining, periodic flush and shutdown.

Only precomputed evaluation is supported by this implementation. These tests do not claim a
rules-based evaluator, live backend acceptance, or transport retry scheduling coverage.

## Run on an Android device or emulator

`FlagsPrivacyInstrumentedTest` runs the SDK and provider on ART with the real SDK core,
file persistence, scheduled aggregation, upload scheduling and a loopback HTTP server. It covers
five-state consent parsing, protected/full buckets across refresh, stable errors, context omission,
malformed/empty keys and valid Unicode in both consent modes, tracking opt-out, periodic upload
with a 503 retry, and consent and malformed keys restored from disk after restarting the SDK and
failing a refresh. There are 16 parameterized cases per device. Both native and OpenFeature paths are covered;
the offline-restart cases call the provider directly to isolate cache behavior from OpenFeature's
failed-initialization policy. The shutdown cases invoke the feature's stop callback and the core's
existing test drain hook; the retry cases use normal scheduled uploads.

With a booted emulator or connected device:

```sh
ANDROID_SERIAL=emulator-5554 ./gradlew :reliability:single-fit:flags:connectedDebugAndroidTest
```

CI builds the privacy test APK on Linux in `test:build-instrumented-apks` and retains it as an
artifact. The macOS `test-pyramid:core-it-and-ndk` job uses
`ci/scripts/run_core_it_and_ndk_apks.py` to run the prebuilt APK on Android API 23, 28 and 37.
The three emulators run concurrently; each runs core integration and Flags privacy tests, and
API 37 also runs NDK tests. No Gradle build runs on the emulator host.
The runner uploads `instrumentation-results-api-{23,28,37}-flags-privacy.xml` and retains the
corresponding `instrumentation-output-api-{23,28,37}-flags-privacy.txt` logs.

To run just the prebuilt privacy APK on an already booted device:

```sh
./gradlew :reliability:single-fit:flags:assembleDebugAndroidTest
adb -s emulator-5554 install -r -t \
  reliability/single-fit/flags/build/outputs/apk/androidTest/debug/flags-debug-androidTest.apk
adb -s emulator-5554 shell am instrument -w -r \
  com.datadog.android.flags.integration.test/androidx.test.runner.AndroidJUnitRunner
```

Core and Flags privacy test servers bind to numeric IPv4 loopback and use numeric endpoint URLs
to avoid intermittent `localhost` resolution failures on the API 37 emulator.

The tests use synthetic credentials and a local server; no live Datadog org is needed. They verify
actual Android HTTP uploads, but do not claim live backend acceptance or process-kill recovery.

## Shared precomputed response tests

The Flags module uses the JSON contract from [ffe-system-test-data](https://github.com/DataDog/ffe-system-test-data/tree/main/precomputed-assignments).
This keeps response behavior consistent across mobile SDKs. The snapshot is test data only.
It adds no runtime dependency and requires no Git submodule.

`ci/feature-flags-precomputed-fixtures.json` lists the upstream sources. Each source has its own path, destination, format and pinned commit, so later fixture sets reuse the same pipeline. The `precomputed-assignments` source is read from the git-ignored `reliability/single-fit/flags/src/test/resources/precomputed` folder. `SOURCE.json` in each destination records the source commit, the source path and file map, and the file digests. If the path or file map changes, the next run imports the source again.
The runner discovers all nested JSON cases through the generated index.
Adding a case requires an upstream fixture change and a pin update. It requires no runner or filename-list change.
Missing or empty fixtures fail the suite. Shared `_include` and `_skip` fields describe API applicability.
Do not add local exclusions to hide failures.

Numeric behavior follows the [shared numeric contract](https://github.com/DataDog/ffe-system-test-data/blob/main/precomputed-assignments/README.md#mobile-conformance-and-numeric-types).
The SDK keeps each numeric token as written in the response, also in the cache. An Int read of a fractional token, such as `4503599627370497.5` or `1.00000000000000001`, returns the default with `TYPE_MISMATCH`.
Assignment snapshots for cross-platform bridges omit a numeric assignment that no Int or Double read accepts, such as `1e400`, `1e-400`, or `100000000000000000001`.
Plaintext flag keys match exactly, without Unicode normalization. Exposure and evaluation events use the key that the caller passed.
The native context API requires a string targeting key. Fixtures with `targetingKey: null` must declare this platform in `_skip` upstream; the runner reports an actionable fixture error if an applicable case violates that requirement.

Upstream CI requires a generated obfuscated companion for each applicable plain fixture. It rejects missing, stale, or orphaned companions. Edit the plain case upstream and regenerate; do not maintain two sets of expectations. Dedicated malformed-encoding cases and fixed digest vectors remain separate.

Cases cover values, defaults, errors, reasons, variants, emission gates, duplicate evaluations, and numeric boundaries.
Obfuscation cases cover fixed digests, salts, Unicode, whitespace, malformed metadata, and plaintext event identity.
The suite uses the feature integration harness. It feeds the fixture response, with its numeric tokens and `observeFullEvaluationData` value, through the real download, parse, and persistence path. Each valid fixture also runs after cache restoration without networking. It checks public getters, response rejection, and real exposure and evaluation records.
Matchers compare JSON types strictly: `true` does not match `1`. A `_count` that is not a positive integer fails the test.
The suite prints a report with the fixture revision, the executed evaluations, and the exclusions.

Run from the repository root:

```sh
./gradlew :reliability:single-fit:flags:testReleaseUnitTest --tests '*CanonicalPrecomputedTest*'
python3 ci/test-sync-feature-flags-precomputed-fixtures.py
```

The `pullFeatureFlagsFixtures` task runs only before unit-test resources are processed. It fetches the pinned commit and verifies its digests. When the local snapshot already matches the pin, it only verifies, without networking.
Each fetch attempt has a timeout, and a failed attempt is retried. The task has a 10-minute timeout.
The snapshot check ignores `.DS_Store` files. Any other file that is not in the snapshot fails the check.

Move the pin to a reviewed upstream commit:

```sh
python3 ci/sync-feature-flags-precomputed-fixtures.py --update --ref <full-upstream-sha>
```

The importer copies committed bytes, regenerates the index, and removes deleted cases.
It preserves Unity asset GUIDs where applicable. Do not edit fetched JSON or its checksums.
Use `--update --source <local-checkout> --ref <commit>` to test an upstream fixture branch before publication.
`--verify` checks that the local snapshot matches the pin without networking.

The weekly `Feature flags precomputed fixtures` workflow opens a draft update PR that moves the pin when fixture content changes.
It runs only in `DataDog/dd-sdk-android`, not in forks.
Scheduled and manual updates on `develop` share one concurrency group.
It requests a short-lived write token only when the pin changed. The token is restricted to the default branch and this workflow.
If PR creation fails, the workflow retains the signed update branch for inspection and recovery.
A PR that changes only the pin runs the `test:single-fit-flags` GitLab job, which runs this suite.
It waits when an update PR is already open. Normal SDK CI must pass before merge.
Merge the upstream fixture contract before merging its consumer PRs.
The update workflow never merges or publishes an SDK release.

## React Native handoff

Native Android owns evaluation telemetry protection. The internal assignment snapshot can
implement `UnparsedFlagWithConsent`; its `observeFullEvaluationData` value belongs to that snapshot.
React Native must serialize this boolean in `convertUnparsedFlagToMap`, preserve it in its JS cache,
and implement `UnparsedFlagWithConsent` when reconstructing the assignment in
`convertMapToUnparsedFlag`. Only literal `true` opts in. Replaying through
`_FlagsInternalProxy.trackFlagSnapshotEvaluation` must use that captured value, never current
configuration or a JS-side hash. Its nullable telemetry targeting key parameter is separate from
the context used for exposures and subject opt-out.

Native Android owns telemetry validation and hashing. The installed configuration precomputes
its telemetry identity, so repeated flag evaluations reuse it. Retained evaluations keep that
identity across context or consent refreshes. Bridge replay uses a single cached identity per
client, independent of the active configuration.

The separate `_FlagsInternalProxy.trackFlagEvaluationEvent` hook has an overload accepting
`observeFullEvaluationData` and a nullable `telemetryTargetingKey`. Pass the consent captured at
evaluation time, including errors without an assignment, rather than the current native
configuration. Pass null for an absent telemetry identity or an empty string for an explicitly
empty identity. The original four-argument overload derives consent from the supplied flag and
defaults to protected mode when none is available.
Neither overload emits exposures or RUM annotations. Use the separate hooks for those tracks.

Existing implementations of `UnparsedFlag` remain ABI-compatible and replay in protected mode.
Native success/error metadata also carries `__dd_observe_full_evaluation_data`. Android and the
provider must ship together as validated artifacts; React Native must consume and validate the
protected native release before shipping its integration.
