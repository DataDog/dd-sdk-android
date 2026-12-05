# Datadog Feature Flags: Rust response signing verifier

Experimental proof of concept. Do not use it in production.

This optional module adds the libdd-rc option A verify core (`ddrc-webpki`, a `no_std` core on webpki 0.103) as a
second verifier for signed assignment responses. The default verifier is the Kotlin verifier of
`dd-sdk-android-flags`. The default `dd-sdk-android-flags` AAR has no native code.

## Use

1. Add this module next to `dd-sdk-android-flags`.
2. Select the verifier:

```kotlin
FlagsConfiguration.Builder()
    .experimentalResponseSigning(ResponseSigningMode.REQUIRED)
    .verifierImplementation(VerifierImplementation.RUST)
    .build()
```

The module has libraries for arm64-v8a and x86_64 only. If one of these conditions is true, every signed response
fails closed with `unavailable-crypto` and the rule `crypto-provider`:
- RUST is selected and the module is not in the app.
- The device ABI is another ABI.
- The library does not load.

The client never falls back to the Kotlin verifier.

## What the core checks

The Kotlin verifier runs first and must accept: the RFC 9421 rules, every chain rule with its JCA signature checks,
the endpoint table, the gate and the clock floors. The core is a second verifier. It does not replace a Kotlin check.
Then one JNI call to the core does these checks:
- the path from the leaf to the chosen anchor
- the chain signatures
- the validity at the anchor clock
- basic constraints and name constraints
- the name match with the leaf host
- the response signature

The crypto is a callback to `java.security.Signature` (`SHA256withECDSA`). It uses the same pinned provider as the
Kotlin verifier.

## Build

The libraries in `src/main/jniLibs` are vendored. `rust/build.sh` builds them from the libdd-rc commit that it pins,
and it compares them with `rust/SHA256SUMS`:

```bash
features/dd-sdk-android-flags-rust/rust/build.sh            # build and check
features/dd-sdk-android-flags-rust/rust/build.sh --update   # build, copy and write SHA256SUMS
```

## Tests

`ResponseSigningV1EndToEndTest` and `ResponseSigningRustConformanceTest` in `dd-sdk-android-flags` run the shared
corpora with both implementations when Gradle gets the folder of a host build of the core:

```bash
dir="$(features/dd-sdk-android-flags-rust/rust/build.sh --host | tail -1)"
./gradlew :features:dd-sdk-android-flags:testDebugUnitTest -Pdd.flags.rustHostLibraryDir="$dir"
```

`features/dd-sdk-android-flags/src/test/resources/response-signing-rust-gaps.json` lists the known Rust gaps, by case
name. These are the cases where the core does not match the corpus. A listed case must still diverge, so the list
stays current. The instrumented test `ResponseSigningInstrumentedTest` reads the same file on a device.
