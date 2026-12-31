# Start here

Read and follow all guidance in [CONTRIBUTING.md](CONTRIBUTING.md).
Use the [documentation map](docs/README.md) to select current SDK guidance.
Follow the module rules and validation tasks below.

Assess documentation impact from changed behavior and reader needs. Include necessary
documentation with each implementation change. Code-only or test-only fixes with no
reader impact can require no documentation change. Record the reason and keep correct
explanations unchanged. Revise a README or map only for a concrete reader need or
navigation gap. Review accuracy, reader purpose, navigation, and instruction scope
for affected documentation. Do not require diagrams, design documents, or a prose
review exercise for an internal code or test fix. Literate conventions apply only
after explicit adoption.

Record actual validation evidence in task output or reports. Include validation in
PR descriptions only when relevant to review, following the
[PR preparation skill](ai/skills/sdk-pr-prepare/SKILL.md).

# Module Map

- `dd-sdk-android-core` — SDK core: `Datadog`, `InternalLogger`, storage/upload, shared executors (`CoreFeature`).
- `dd-sdk-android-internal` — internals shared by several modules (only put code here if more than one module needs it).
- `features/*` — product features (RUM, Logs, Trace, Session Replay, Profiling, Flags, NDK, WebView, …).
- `integrations/*` — integrations with third-party libraries (OkHttp, Cronet, Compose, Coil, Glide, Apollo, …).
- `reliability/` — integration tests; `reliability/single-fit/*` holds per-feature E2E tests.
- `instrumented/integration` — legacy integration test suite.
- `ci/` — CI configuration and scripts: GitLab pipelines, helper scripts, and the shared feature flags fixture pin (`feature-flags-precomputed-fixtures.json`) with its importer and tests.
- `tools/*` — custom detekt and lint rules, `noopfactory` code generator, shared unit test utilities (`tools/unit`).
- `sample/*` — sample apps (`sample/kotlin` is the main one).

# Agent Skills

Load the matching project skill before these tasks. The links below point to the
tracked sources in `ai/skills/`. The `.agents/skills/` and `.claude/skills/`
directory aliases expose those same sources to agent hosts.

- Writing, editing, or reviewing tests: [`sdk-tests`](ai/skills/sdk-tests/SKILL.md).
- Reviewing a branch or PR: [`sdk-review`](ai/skills/sdk-review/SKILL.md).
- Writing commit messages or PR titles: [`sdk-commit`](ai/skills/sdk-commit/SKILL.md).
- External references and example prompts for feature work: [`sdk-feature-knowledge`](ai/skills/sdk-feature-knowledge/SKILL.md).
- Running pre-PR checks and regenerating generated files: [`sdk-pr-prepare`](ai/skills/sdk-pr-prepare/SKILL.md).
- Creating or updating stacked PRs with Graphite: [`sdk-pr-stack`](ai/skills/sdk-pr-stack/SKILL.md).
- Inspecting events emitted by the sample app: [`android-sdk-event-inspection`](.claude/skills/android-sdk-event-inspection/SKILL.md).

# Build Commands

The root `build.gradle.kts` registers aggregate tasks that run across all submodules:

```bash
./gradlew assembleLibrariesDebug     # build all library modules (debug)
./gradlew assembleLibraries          # build all library modules (debug + release)
./gradlew unitTestDebug              # unit tests, all modules, debug variant
./gradlew unitTestRelease            # unit tests, all modules, release variant
./gradlew lintCheckAll               # lint all modules
./gradlew checkAll                   # lint + unit tests + instrumented tests — requires connected device/emulator
./gradlew instrumentTestAll          # all instrumented (integration) tests — requires connected device/emulator
```

`checkAll` includes `instrumentTestAll`, so it fails or hangs without a device. Without a device, run `./gradlew lintCheckAll unitTestAll` instead (`unitTestAll` covers debug, release and tool tests).

Prefer per-module tasks, which are much faster than the aggregate ones:

```bash
./gradlew :features:dd-sdk-android-rum:testDebugUnitTest
./gradlew :features:dd-sdk-android-rum:testDebugUnitTest --tests "*RumViewScopeTest*"   # single test class
./gradlew :features:dd-sdk-android-rum:testDebugUnitTest --tests "*RumViewScopeTest.M send event*"   # single test method
```

Sample app requires a flavor name:
```bash
./gradlew :sample:kotlin:assembleUs1Debug   # us1 is the default flavor
```

Kotlin style checks and formatting

```bash
./gradlew ktlintCheckAll          # check all modules and included builds
./gradlew ktlintFormatAll         # format all modules and included builds
./gradlew :<module>:ktlintFormat  # format one module
```

Detekt checks

```bash
./gradlew detekt --continue  # check all modules with Detekt configured
./gradlew :<module>:detekt   # check one module
```

# Before You Finish

Run these for every module you changed before considering the work done:

```bash
./gradlew :<module>:ktlintFormat
./gradlew :<module>:detekt              # modules applying `detekt-conventions` or `detekt-common`
./gradlew :<module>:testDebugUnitTest   # Android modules; JVM modules (tools/detekt, tools/lint, tools/noopfactory) use :<module>:test, build-logic uses :build-logic:test
./gradlew checkGeneratedFiles   # if public API, dependencies or Kotlin/AAR metadata may have changed
```

# Checked-in Generated Files

Every publishable module has generated files checked into git. **CI fails if they are stale** (`./gradlew checkGeneratedFiles` verifies all of them). Regenerate with the per-module task:

| File | Update task |
|---|---|
| `api/apiSurface` | `./gradlew :<module>:generateApiSurface` |
| `api/<module>.api` | `./gradlew :<module>:apiDump` |
| `api/compiler-meta.txt` | `./gradlew :<module>:generateCompilerMetadata` |
| `api/aar-metadata.txt` | `./gradlew :<module>:generateAarMetadataInfo` |
| `transitiveDependencies` | `./gradlew :<module>:generateTransitiveDependenciesList` |

`LICENSE-3rdparty.csv` at the repo root is verified by `checkDependencyLicensesAll`. Add an entry for each new third-party dependency, keeping the file in alphabetical order.

# Generated Models

Some modules generate Kotlin data classes from JSON schemas at build time (from `src/main/json/`). The generated Kotlin files land in `build/generated/<generationTaskName>/`. **Do not edit them directly.**

Some schema folders are cloned from the upstream [`rum-events-format`](https://github.com/DataDog/rum-events-format) repo and are overwritten on sync:

- `features/dd-sdk-android-rum/src/main/json/rum` and `json/telemetry` (`cloneRumSchema`, `cloneTelemetrySchema`)
- `features/dd-sdk-android-profiling/src/main/json/profiling`
- `features/dd-sdk-android-session-replay/src/main/json/schemas`

Changes to these must be made upstream in `rum-events-format` first, then synced. The other schema folders (e.g. `dd-sdk-android-core/src/main/json/rc`, `features/dd-sdk-android-logs/src/main/json/log`, `features/dd-sdk-android-trace/src/main/json/trace`, `features/dd-sdk-android-flags/src/main/json/flags`) are local and can be edited directly. Rebuild after editing.

When adding local schemas, name the folder `src/main/json/<feature>` (no `internal` in the path), don't put `generated` in the target package name (the output already lands in `build/`), and keep the generated models `internal` unless a public API uses them.

# Code Conventions

These are rules that reviewers repeatedly enforce. Follow them when writing code to avoid review round-trips, and flag violations of them when reviewing a PR.

## Public API

Exception for shared SDK internals: `dd-sdk-android-internal` is an `implementation` dependency of core and features; its cross-module types may be `public` (including data classes) without being customer API. Changes are allowed without customer-facing deprecation. Before changing signatures or removing members, check usages in SDK modules and cross-platform repositories (`dd-sdk-reactnative`, `dd-sdk-flutter`, `dd-sdk-unity`, `dd-sdk-maui`).

- Keep everything `internal` unless it is meant for customers. Check the `api/apiSurface` diff for anything leaked by accident.
- Don't expose `Impl` classes, internal types in public signatures, or internal classes in public KDoc. Cross-module internal access goes through `_RumInternalProxy`-style proxies or a cast inside the function body.
- If a class is meant to be built via `Builder`, make its constructor `internal` or `private`. The same applies to types the SDK creates and hands to customers (events, results, states).
- Expose collections as Kotlin read-only types (`List`, `Map`), e.g. via `toList()`. Don't return `Collections.unmodifiableList(...)`: it surfaces as `java.util.List` with mutators that throw `UnsupportedOperationException` at runtime.
- Return empty collections instead of nullable collections. Prefer a NoOp implementation over a nullable type. Avoid unneeded default arguments.
- Changing a public signature, nullability or a data class shape is a breaking change. Flag it explicitly and prefer deprecate-and-alias. Also consider cross-platform consumers such as Flutter, React Native and KMP.
- New public APIs should be consistent with the iOS SDK. If you can't verify iOS parity, say so in the PR description as an open question.
- Drop words the scope already implies (e.g., no `Rum` prefix inside RUM APIs).
- In cross-platform setups, `DatadogContext.sdkVersion` is the version of the host SDK (React Native, Flutter, Unity, …), not of `dd-sdk-android`; use `DatadogContext.source` to identify the platform. Don't pair `sdkVersion` with a hard-coded `dd-sdk-android` name, and don't make native behavior depend on which cross-platform SDK wraps it unless the feature requires it.

### Data classes in public API

There must be no data classes in the public API of the SDK that can be used by the customers. With the following exceptions:
1. data classes annotated by `@InternalApi` annotation.
2. data classes inside the `dd-sdk-android-internal` module.

The rule above is checked by the `ForbiddenPublicDataClass` Detekt rule.

If you want to create a class in the public API of the SDK that acts as a data model, you can use the following pattern:
```kotlin
class PublicPoint private constructor(
    val x: Long,
    val y: Long?
) {
    
    override fun equals(other: Any?): Boolean {
        //...
    }

    override fun hashCode(): Int {
        //...
    }
    
    class Builder(
        @set:JvmSynthetic
        var x: Long,
    ) {
        @set:JvmSynthetic
        var y: Long? = null
    
        fun setX(x: Long): Builder {
            this.x = x
            return this
        }
        
        fun setY(y: Long?): Builder {
            this.y = y
            return this
        }
        
        fun build(): PublicPoint = PublicPoint(
            x = x,
            y = y
        )
    }
    
    companion object {
        @JvmSynthetic
        operator fun invoke(
            x: Long,
            initializer: Builder.() -> Unit,
        ): PublicPoint = Builder(
            x = x,
        ).apply(initializer).build()
    }
}
```

Add `equals`, `hashCode`, `operator fun invoke` only if considered necessary in a given situation, sometimes a class with a private constructor and a builder is enough. 

## Threading

- Don't create new threads or executors, if possible. Prefer to reuse existing ones such as `contextExecutorService` or `persistenceExecutorService` in `CoreFeature`. Use `submitSafe`/`executeSafe` from `ConcurrencyExt.kt`.
- Don't block the main thread or SDK initialization. `getFeatureContext` takes a lock. On hot paths, subscribe with `FeatureContextUpdateReceiver` instead.
- Don't stack concurrency primitives, e.g. an `AtomicBoolean` or `ConcurrentHashMap` inside `synchronized`. Prefer immutable data plus a single atomic swap (`getAndSet`) to multiple layers of locking.
- Declare `AtomicXXX` fields as `val`, not `var`: reassigning the reference bypasses the atomic.
- Don't post non-UI work to a main-thread `Handler` (e.g. the one RUM keeps for lifecycle tracking). Add `@MainThread` only where a real main-thread requirement exists.
- Read immutable configuration once (e.g. when the feature starts) instead of fetching it from the feature context on every call. Prefer a synchronous read of immutable state over setting it asynchronously and racing with its readers.
- Multiple SDK core instances can coexist. Don't keep mutable state in `object`s or companion objects; scope it to the `SdkCore` instance, so that it doesn't leak between instances or get delivered to only one of them. If a feature holds shared state, add a test with two cores.

## Performance

- If code you write on a hot path, the main thread or another performance-sensitive path might add a performance penalty, benchmark it on an emulator with a profiler instead of assuming. If the `android` CLI tool isn't installed, suggest installing it: it makes working with the emulator and the profiler easier. Use the `android-cli` skill to manage the emulator and install the app, and the `android-profiler` skill to record and analyze traces. These skills aren't tracked in this repository; if they're missing, suggest installing them along with the `android` CLI.

## Logging and Errors

- Log only via `InternalLogger`, obtained from the relevant SDK core. Never use `android.util.Log`, `println` or `System.err` in SDK code. The sample app uses Timber.
- Choose the target deliberately, following the rule of thumb in the `InternalLogger` KDoc. `USER` is for messages that are actionable or report the main data-processing steps (tracking, storage, upload). `TELEMETRY` is for events we need to monitor. `MAINTAINER` is for internal details and is visible only in SDK debug builds. Use `onlyOnce = true` for messages that could spam: log and telemetry spam costs customers money and hides real problems.
- Pass the exception as the `throwable` argument. Don't put `e.message` in the log text, since the logger already prints it.
- Never throw from SDK code paths that could reach the host app. Catch narrow exception types (e.g. `IOException`), not `Throwable` or `Exception`. Exception to this rule: calls into customer-provided or third-party code (event mappers, serializers, listeners) whose exceptions are unknown: there, a broad catch is intentional; suppress `TooGenericExceptionCaught` at that site and log the exception. Even there, never swallow fatal `Error`s (`VirtualMachineError` such as `OutOfMemoryError` or `StackOverflowError`, `ThreadDeath`) in order to continue: the VM may be in an unrecoverable state, and hiding them masks the real failure. Some `Error`s thrown by such code are recoverable (e.g. `AssertionError`, or a `LinkageError` such as `NoClassDefFoundError`/`NoSuchMethodError` from a dependency version mismatch); catching those explicitly, logging them and continuing is fine. Don't create a bare `Throwable` or `Exception`; use a specific subclass.

## Static Analysis and Compatibility

- `MIN_SDK` is 23. Guard newer APIs with `BuildSdkVersionProvider` (it is annotated with `@ChecksSdkIntAtLeast`). Don't use `@SuppressLint("NewApi")`: it hides crashes on older API levels, while `BuildSdkVersionProvider` can be mocked in tests to cover both branches.
- Android and third-party calls that can throw must be declared in `detekt_custom_unsafe_calls.yml` and handled. Only genuinely non-throwing calls go into the `detekt_custom_safe_calls_*.yml` files. Put each entry in the `# region` for its library or API group, ordered by fully qualified name: compare the dot-separated parts left to right, so a class comes before a longer class name that starts with it. Add a new entry at its sorted position, not next to a related call or at the end of the region. Some existing entries are out of order; don't reorder them in unrelated changes. The `UnsafeThirdPartyFunctionCall` rule skips the SDK's own `com.datadog.*` calls, so handle exceptions thrown by SDK code explicitly; listing them in these files has no effect.
- Place `@Suppress(...)` on the narrowest scope: the call site, not the whole method or class.
- Use `Locale.US` for case conversions and formatting. The default locale gives wrong results in some locales (e.g. Turkish dotless `i`).
- Dependencies go in `gradle/libs.versions.toml`. Prefer `implementation` over `api`. In a module's `dependencies { }` block, declare the main source set dependencies first (`api`, `implementation`, `compileOnly`, …), then test dependencies (`testImplementation`, …), then test fixtures dependencies (`testFixturesImplementation`, …). A new module must be registered in `settings.gradle.kts`. To make it publishable, apply the `maven-publish` and `signing` plugins and call `applyPublishingConfig(...)` in its `datadogBuild { }` block (see `integrations/dd-sdk-android-cronet/build.gradle.kts`). CI publishing (`publishToSonatype`) picks it up automatically. Internal-only modules skip Sonatype and are published to binaries.ddbuild.io instead: `tools/benchmark` passes `destination = PublishingDestination.INTERNAL` and is uploaded by the `publish:benchmark-internal` CI job, to `releases` or, for `-SNAPSHOT` versions, `snapshots`. A new internal module also needs its own CI publish job, since `publishToSonatype` doesn't upload it.
- Keep Gradle projects isolated from each other, so that the build can support Gradle Isolated Projects in the future. Build logic in one project must not read or change another project's model: no `subprojects { }`/`allprojects { }`, no access to `project(":other").tasks`, `.extensions` or `.configurations`, and no changes to `rootProject` from a subproject (e.g. `rootProject.dependencies.add(...)`). To aggregate across projects, depend on tasks by path (`dependsOn(":other:task")`) or share outputs through a consumable configuration that the other project declares as a dependency.
- Prefer JSON schemas and generated models over hand-written JSON parsing (see [Generated Models](#generated-models)).
- Don't put code into `dd-sdk-android-internal` if only one module uses it.

## Code Style

- Use imports instead of fully qualified names.
- Order class members as: properties, overridden/interface methods, then private methods. Put `companion object` and nested `Builder` at the bottom. Mark the companion `internal` or `private` when possible.
- Don't add comments or KDoc that restate the code. Use `@inheritDoc` instead of copy-pasting KDoc. Keep existing comments accurate when changing code.
- Names must be precise. For example, use `set` rather than `add` for a single value, and a singular noun for a holder of one item. Don't use names that clash with existing concepts, such as "elapsed" vs `elapsedRealtime`. Don't put `Thread` in the name of something that isn't a thread.
- Names and docs of time values state the clock base and the unit: epoch vs. boot or elapsed time, `Ns` vs. `Ms`.
- Refer to Android versions by API level (`API 34`), not by release name.
- Prefer the type system: sealed classes or enums over strings, `T : Any` over `T?`, Kotlin function types over `java.util.function.*`.
- List every enum and sealed-type `when` case explicitly outside type-resolved Detekt coverage.
- Prefer an explicit call over function references in chains: `x?.let { foo(it) }` or a block body, not `x?.let(::foo)`.
- Use named arguments when the meaning of a value isn't clear at the call site (e.g. several booleans or numbers in a row).
- Reuse an existing helper instead of writing another copy; extract a shared utility when a second copy appears.
- Read a computed property once per function and keep it in a local `val`. Check the getter before reading it again, including in a loop: some getters build a new object on every call, e.g. `HttpRequestInfo.headers` (OkHttp `toMultimap()`, Cronet `toMap()`), `DDSpan.tags`, `OtelSpan.spanContext` and `TextView.compoundDrawables`. Re-reading a plain field, or a value that may change between reads, is fine.

## Compose Tracking Parity with KMP

[`dd-sdk-kotlin-multiplatform`](https://github.com/DataDog/dd-sdk-kotlin-multiplatform) reimplements the Compose tracking logic of `integrations/dd-sdk-android-compose` in common code instead of delegating to it: Navigation (`Navigation.kt`) ↔ `integrations/compose-navigation`, Navigation 3 (`Navigation3.kt` and its resolvers) ↔ `integrations/compose-navigation3`, and action tracking (`InteractionTracking.kt`, `InteractionType.kt`) ↔ `integrations/compose-action`. When you change tracking behavior in these files (view naming, back stack handling, which interactions report actions, attributes), compare it with the KMP counterpart, and either port the change there or note the divergence in the PR description.

# Testing

Before creating, editing, or reviewing test code, load and follow the project `sdk-tests` skill from `.agents/skills/sdk-tests/SKILL.md`.

## Unit Tests

Unit test conventions (class boilerplate, naming, test rules, Elmyr Forge configurators) live in the `sdk-tests` skill.

## Integration Tests

`instrumented/integration`, `reliability/core-it` and `reliability/with-backend` contain instrumented tests that run on a connected device or emulator.

`reliability/single-fit/*` contains E2E tests that run on the JVM without a device, e.g. `./gradlew :reliability:single-fit:rum:testReleaseUnitTest` (this is what CI runs). Tests that wire several real components together belong there, not in a feature module's unit or instrumented tests. `single-fit` tests use stubs (e.g. `stub-core`) rather than mocks. The Flags module also has a privacy suite that runs on a connected device or emulator: `./gradlew :reliability:single-fit:flags:connectedDebugAndroidTest`. Its shared conformance fixtures are git-ignored: Gradle runs `ci/sync-feature-flags-precomputed-fixtures.py` to fetch the commit pinned in `ci/feature-flags-precomputed-fixtures.json` before unit tests. The Session Replay Compose recording tests also run on a connected device or emulator: `./gradlew :reliability:single-fit:session-replay-compose:connectedDebugAndroidTest`.

```bash
./gradlew instrumentTestAll                                        # all integration tests
./gradlew :instrumented:integration:connectedDebugAndroidTest     # legacy integration suite
./gradlew :reliability:core-it:connectedDebugAndroidTest          # core integration tests
```

# Sample App Config

The sample app reads credentials from gitignored JSON files in `config/`. Missing files don't break the build (empty strings are used), but the app won't send data to Datadog. Schema (from `build-logic/.../SampleAppConfig.kt`):

```json
{
  "token": "",
  "rumApplicationId": "",
  "apiKey": "",
  "applicationKey": "",
  "logsEndpoint": "",
  "tracesEndpoint": "",
  "rumEndpoint": "",
  "sessionReplayEndpoint": "",
  "remoteConfigurationId": ""
}
```

Filename matches the flavor: `config/us1.json`, `config/staging.json`, etc. Get credentials from your Datadog org.

To inspect the events the SDK emits from the sample app, use the `android-sdk-event-inspection` skill (`.claude/skills/android-sdk-event-inspection`).

# Branches and Commits

- Default branch for PRs: **`develop`**
- Branch name format: `<username>/<ticket>/<short-description>`, e.g. `nogorodnikov/rum-18858/replace-argthat-with-captor`.
- Commit messages and PR titles: follow the [`sdk-commit`](ai/skills/sdk-commit/SKILL.md) skill.

# Pull Requests

- Use the project PR template (`.github/PULL_REQUEST_TEMPLATE.md`).
- Keep PRs focused. Don't include unrelated refactors, formatting churn, debug leftovers, stray files or "may be needed later" code (unused properties, schemas, files).
- Don't edit `CHANGELOG.md` in feature PRs. It is updated only in release preparation PRs.
- When preparing a release changelog: tags reflect customer impact, not change size. Internal-only changes are `[MAINTENANCE]`, not `[IMPROVEMENT]`. Follow the existing entry format: `* [TAG] Description. See [#N](link)`.
- When reviewing a release preparation PR (version bump and `CHANGELOG.md` update for a new release), review only the changes the PR itself makes. The release includes changes from PRs that were already reviewed and merged, so don't flag breaking changes or binary incompatibilities that come from them (e.g. a public API diff against the previous release): those were approved in their own PRs.

## Handoff to human review

Follow the [contributor handoff guidance](CONTRIBUTING.md#handoff-to-human-review)
and the additional agent requirements below when checking whether to prompt the
user to add `ready-for-human-review`. Check at these checkpoints:

- After opening a PR, pushing changes to it, or marking it ready for review.
- After replying to or resolving the remaining agentic feedback.
- When an agentic review finishes and you inspect its result.
- When the user asks about PR status or readiness for human review.

After opening a PR, pushing changes, or marking a draft ready, agents must allow
at least five minutes for asynchronous reviews to start before assessing
eligibility. Measure from the latest of these actions and restart the grace period
if the head changes. The grace period alone does not establish eligibility.

Prompt for the label only when all of these conditions are met:

- At least one agentic or bot review has completed against the current PR head. No feedback is not evidence that a review occurred; a review of an older revision does not qualify.
- No observed agentic reviews remain queued or running. If an expected review has not appeared, eligibility remains unconfirmed.
- All agentic feedback has been addressed or explicitly dispositioned with evidence, each feedback item has a posted reply, and all associated review threads are resolved, including outdated threads.

Refresh the current PR head, review activity, feedback, and thread status. Check
all pages of results; if retrieval fails or is incomplete, eligibility remains
unconfirmed. Local fixes, draft replies, or a clean bot summary alone are not
sufficient. Do not resolve unaddressed feedback solely to qualify for the label.

If eligible and the label is absent, ask: "All agentic feedback has been addressed.
Shall I add `ready-for-human-review`?" Apply the label only after user confirmation,
then recheck the current head and eligibility immediately before labelling. If the
label is already present, do not prompt or add it again.

If eligibility is unconfirmed, report what remains pending. If the task ends
before the grace period or reviews complete, report the deferred check; do not
claim readiness or imply that monitoring will continue without a separately
arranged follow-up.

This instruction does not independently authorise posting replies, resolving
threads, pushing, or merging; follow the applicable approval requirements for
those actions. Carry this rule into delegated PR work and PR automations.

# Dogfooding Branch

`dogfooding` is managed only through the scripts in `ci/scripts/dogfooding/`; read `ci/scripts/dogfooding/README.md` before helping with it. Never push to `dogfooding`, open a PR from a feature branch into it, or merge into it with squash or rebase: use `feature.sh`, `sync.sh` and `reset.sh`, which open the PRs. The only change made by hand is reverting a feature's dogfood merges, as described in the README's "Remove a single feature". Show the command and ask before running the scripts, since they push branches and open PRs.
