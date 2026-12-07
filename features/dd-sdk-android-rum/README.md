# Datadog RUM SDK for Android

See the dedicated [Datadog Android RUM Collection documentation][1] to learn how to send RUM data from your Android or Android TV application to Datadog.

[1]: https://docs.datadoghq.com/real_user_monitoring/android/?tab=kotlin

## Experimental model templates

Regenerate the private, annotated templates for all ten RUM event schemas with:

```shell
./gradlew :features:dd-sdk-android-rum:generateRumModelTemplatesFromJson
```

The task writes Kotlin files to `src/main/modelTemplates/com/datadog/android/rum/model`,
which is a main Kotlin source directory. For example, `NewViewEventSpec.kt` declares
a private template annotated with `@GenerateBuilder(name = "NewViewEvent")` and
`@GenerateJson`. KSP generates `NewViewEvent` and its nested models alongside the
existing `ViewEvent` hierarchy.

Before compiling RUM, publish the prototype annotations and processor from their
local checkout:

```shell
cd ~/projects/test-ksp
./gradlew :annotations:publishToMavenLocal :processor:publishToMavenLocal
```

Then, from the Android SDK repository root, compile RUM with:

```shell
./gradlew :features:dd-sdk-android-rum:compileDebugKotlin
```

RUM uses prototype version `0.3.1`; Maven Local resolution is restricted to the
`com.example.ksp` group. Commit template changes after explicit regeneration.
Normal builds compile the committed templates without running the regeneration
task. See the [template generator guide](../../build-logic/src/main/kotlin/com/datadog/gradle/plugin/jsonschemanew/README.md)
for the processor setup and generation behavior.
