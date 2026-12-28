# Session Replay minified consumer

This fixture exercises the real AndroidX Core 1.16 protection view and the Session Replay
matcher in a release APK with R8 shrinking, optimization and obfuscation enabled. It consumes
the SDK project dependency and its exported consumer rules. The app adds no keep rules for the matcher or
ProtectionLayout. Fixture-only rules preserve AndroidJUnitRunner's shared tracing and
Kotlin public APIs across the application/test APK boundary.
Java fixture code can call the Kotlin-internal matcher without changing the SDK API.

The activity obtains a child created and tagged by AndroidX, clears its background to
supply the empty-view case, and checks that the matcher retains decorated protection and
ordinary app content. The instrumentation APK observes only framework state, so test
references cannot accidentally keep the SDK's reflected field in the application APK.
No SDK recording, credentials, network or backend is involved.

    CI=true ./gradlew :reliability:single-fit:session-replay:connectedReleaseAndroidTest

Run this fixture manually on a connected device or emulator when changing the matcher or
its consumer rules. The fixture is not scheduled by CI.
