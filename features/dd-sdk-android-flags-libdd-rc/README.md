# dd-sdk-android-flags-libdd-rc (spike)

**SPIKE. Not published. Not for production.** The certificates in `fixtures/` are a test PKI. Their private keys are not in this repository.

## Test vectors

The vectors come from [DataDog/ffe-system-test-data](https://github.com/DataDog/ffe-system-test-data), folder `response-signing/rc-detached/`, at commit `44876adc6b41a57a267443b8c91925ff6c828513` (branch `leo.romanovsky/rc-detached-signing-vectors`). All mobile prototypes use the same files.

- `ci/feature-flags-precomputed-fixtures.json` pins them as the source `rc-detached-signing`, with `exclude: ["keys/"]`.
- `ci/sync-feature-flags-precomputed-fixtures.py` fetches them into the git-ignored `fixtures/`. The Gradle task `pullFeatureFlagsFixtures` runs it before the unit tests and before the test assets merge.
- `exclude` is a new option of the `tree` format, added on this branch, so that the private keys never enter the SDK tree.


This module verifies signed precomputed assignments with [libdd-rc](https://github.com/DataDog/libdd-rc) (`rc-x509-trust` `TrustStore::verify`), compiled for Android with the NDK and called through JNI.

The standalone prototype, with the full size study, is in the `libdd-rc-mobile-spike` repository, folder `android-libdd-rc/`.

## Where it connects to the flags feature

1. `PrecomputedAssignmentsDownloader` (in `:features:dd-sdk-android-flags`) takes an optional `responseVerifier: ResponseSigningVerifier?`. The default is `null`, and nothing sets it in production. With `null`, the behavior does not change.
2. When a verifier is set, the downloader reads the body as bytes and calls `verify(body, headers)` before it parses the JSON. A non-null result is a failure code. The downloader logs it and returns `null`, as for a failed download. The cached assignments stay in use.
3. `LibddRcResponseVerifier` (this module) has the same shape. It reads two response headers and calls `SignedPayloadVerifier`:
   - `x-datadog-feature-flags-signature`: base64 `rc.x509.signature.v1.DetachedSignature` protobuf bytes.
   - `x-datadog-feature-flags-signing-chain`: comma-separated base64 DER certificates, leaf first, no root.
4. Kotlin `internal` is module-scoped. A product version needs a public or `_FlagsInternalProxy` registration point, so that this module can register itself with `FlagsFeature`. The spike does not add public API.

Reused from earlier work (FFLSDK-267 branches `leo.romanovsky/fflsdk-267/response-signing-contract` and `leo.romanovsky/signing-chain-local-harness`):
- The name `ResponseSigningVerifier` and its package `com.datadog.android.flags.internal.signing`.
- The seam: an optional verifier parameter on `PrecomputedAssignmentsDownloader`.
- The header prefix `x-datadog-feature-flags-` and the header names `signature` and `signing-chain`.
- Kebab-case failure codes (`missing-proof`, `invalid-proof`).

Not reused: the FFLSDK-267 transcript contract (signed request and response headers, `issued-at` and `expires-at`). This spike signs only the raw body, with the RC X.509 detached signature.

## API

```kotlin
class SignedPayloadVerifier(trustedRootsDer: List<ByteArray>, endpointHostname: String) : Closeable {
    fun addCertificates(certificatesDer: List<ByteArray>): Int
    fun verify(payload: ByteArray, detachedSignature: ByteArray): VerifyResult
}
sealed class VerifyResult { Accepted; Rejected(kind, libddRcError, message) }
class LibddRcResponseVerifier(verifier: SignedPayloadVerifier) { fun verify(body: ByteArray, headers: Headers): String? }
```

## Build and test

Prerequisites: Python 3 and network access for the vector fetch, Rust 1.97.1 (`rust/rust-toolchain.toml`), `cargo install cargo-ndk`, NDK `28.2.13676358`.

```bash
features/dd-sdk-android-flags-libdd-rc/rust/build-android.sh nonfips-small
./gradlew :features:dd-sdk-android-flags-libdd-rc:testDebugUnitTest
./gradlew :features:dd-sdk-android-flags-libdd-rc:connectedDebugAndroidTest
./gradlew :features:dd-sdk-android-flags:testDebugUnitTest --tests '*PrecomputedAssignmentsDownloaderTest*'
```

- `build-android.sh` writes `build/jniLibs/<variant>/`. Select a variant with `-PlibddRcVariant=<variant>`. The variants are `fips`, `fips-small`, `nonfips`, `nonfips-small`, `ring-small` and `ring-min`.
- The JVM test builds the Rust crate for the host (`cargoHostBuild`) and loads it.
- Each vector runs twice: through `SignedPayloadVerifier`, and through `LibddRcResponseVerifier` with the headers.

Results on this branch:

| Test | Result |
| --- | --- |
| `VectorsJvmTest` (JVM) | 4 tests pass. 20/20 vectors. |
| `VectorsInstrumentedTest` (API 36 `arm64-v8a` emulator, `nonfips-small`) | 1 test passes. 20/20 vectors. |
| `PrecomputedAssignmentsDownloaderTest` | 30 tests pass (2 new for the seam). |
| Rust host tests (`cargo test --no-default-features --features non-fips`, after the fetch) | 4 tests pass. 20/20 vectors. |
| `ci/test-sync-feature-flags-precomputed-fixtures.py` | 16 tests pass (1 new for `exclude`). |

## Size

Deflated size of the `.so` in the APK, for each ABI, in KiB (close to the download size of one ABI split). Measured in the standalone prototype.

| Variant | arm64-v8a | armeabi-v7a | x86_64 | x86 |
|---|---|---|---|---|
| `fips` | 1,909 | 1,376 | 2,099 | 1,610 |
| `fips-small` | 1,593 | 1,105 | 1,756 | 1,292 |
| `nonfips` | 1,298 | 876 | 1,357 | 1,036 |
| `nonfips-small` | 769 | 557 | 877 | 695 |
| `ring-small` | 573 | 355 | 588 | 474 |
| `ring-min` | 373 | 202 | 377 | 239 |

No variant is near a "single-digit KB" budget. The smallest is about 38 times over 10 KB for `arm64-v8a`.
