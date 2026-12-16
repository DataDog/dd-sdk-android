# Flags agent guide

This guide adds Flags rules to the root `AGENTS.md`. The root rules also apply.
The Feature Flags SDK team (`@DataDog/feature-flagging-and-experimentation-sdk`) owns this file.

The same file is linked as `AGENTS.md` and `CLAUDE.md` in each Flags folder:

- `features/dd-sdk-android-flags`
- `features/dd-sdk-android-flags-openfeature`
- `reliability/single-fit/flags`

Paths in this file start at the repository root.

# Modules

- `features/dd-sdk-android-flags` — the Flags feature: `FlagsClient`, the flags repository, exposure and evaluation events, and response signing.
- `features/dd-sdk-android-flags-openfeature` — the OpenFeature provider over `FlagsClient`.
- `reliability/single-fit/flags` — the Flags JVM suite and the Flags privacy suite. See `reliability/single-fit/flags/README.md`.
- `sample/kotlin/src/main/kotlin/com/datadog/android/sample/flags/` — the Flags screens of the sample app.

# Shared Fixtures

Shared fixtures from other repositories are git-ignored. The pin `ci/feature-flags-precomputed-fixtures.json` holds one commit for each fixture source.
Gradle runs `ci/sync-feature-flags-precomputed-fixtures.py` before unit tests to fetch the pinned commits.
The tests of the script are in `ci/test-sync-feature-flags-precomputed-fixtures.py`.
The fixtures workflow `.github/workflows/feature-flags-precomputed-fixtures.yml` opens the PRs that change the pin, with the body from `ci/feature-flags-precomputed-fixtures-pr.md`.

Do not commit fetched fixture files. To change a fixture, change it in its source repository, then update the pin.

# Validation

Run these for the Flags modules that you changed:

```bash
./gradlew :features:dd-sdk-android-flags:testDebugUnitTest
./gradlew :features:dd-sdk-android-flags-openfeature:testDebugUnitTest
./gradlew :reliability:single-fit:flags:testReleaseUnitTest
python3 ci/test-sync-feature-flags-precomputed-fixtures.py   # if you changed the fixture script or the pin
```

The Flags privacy suite runs on a connected device or emulator:

```bash
./gradlew :reliability:single-fit:flags:connectedDebugAndroidTest
```
