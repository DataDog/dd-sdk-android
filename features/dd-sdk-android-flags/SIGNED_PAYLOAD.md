# SPIKE: native signed payload verifier for flags

**Status: spike, not for merge.** This branch shows how a native Kotlin verifier for signed FFE payloads fits in the flags module. Nothing is turned on: `FlagsClient` passes `signedPayloadGate = null`, so the download does not change.

The standalone verifier, its full tests and the PKIX research are in the `libdd-rc-mobile-spike` repository, folder `android-native/`, commit `b13fad6` (branch `leo.romanovsky/android-native-verifier-90bf91`). Its `PARITY.md` explains how the Kotlin-only verifier reached 0 verdict differences from libdd-rc. That repository also has the libdd-rc option (option A) for comparison.

**TEST ONLY.** The vectors come from [ffe-system-test-data](https://github.com/DataDog/ffe-system-test-data), folder `response-signing/rc-detached/`, pinned at commit `44876adc6b41a57a267443b8c91925ff6c828513` (branch `leo.romanovsky/rc-detached-signing-vectors`). All prototypes (Android and iOS, native and libdd-rc) use these same vectors. `ci/sync-feature-flags-precomputed-fixtures.py` fetches them before unit tests into the git-ignored `src/test/resources/ffe-signed-payload/`, the same way as the reliability fixtures. The source entry sets `"exclude": ["keys/"]`, so the private test keys are never fetched into this repository. Never trust these roots in production.

Move the pin with:

```bash
python3 ci/sync-feature-flags-precomputed-fixtures.py --update --ref <full-upstream-sha>
```


## What the verifier does

`internal/signing/payload/SignedPayloadVerifier` follows the libdd-rc contract (`rc_x509_trust::TrustStore::verify`, libdd-rc commit `15f78ce`, rustls-webpki 0.103.17):

1. Parse `rc.x509.signature.v1.DetachedSignature { bytes cert_id = 1; bytes signature = 2; }` by hand. No protobuf dependency.
2. Find the leaf whose SKI equals `cert_id`.
3. Build the chain by AKI to SKI, to a pinned root. At most 6 intermediates.
4. Check the chain with the webpki rules, in the webpki order: validity, `CA:TRUE` on issuers, `CA:FALSE` on the leaf, `pathLenConstraint`, EKU codeSigning "required only if present" (on the leaf and on intermediates), name chaining, certificate signatures, name constraints.
5. The DC pin: a DNS SAN of the leaf equals the endpoint hostname.
6. Verify the payload signature: ECDSA P-256 with SHA-256, strict ASN.1 DER.

Algorithms: the mobile verifiers accept only ECDSA P-256 with SHA-256, from the leaf to the root (the `mobile-p256` profile, the same as the Swift-only verifier). A certificate signature with another algorithm gives `ChainVerify:Unsupported`. libdd-rc also allows P-384, P-521, Ed25519 and RSA.

Own code parses the DER, in the two layers of libdd-rc: a lenient load when a certificate is added (x509-parser rules), then the strict webpki checks during chain verification. The envelope uses the prost rules (the last value wins, unknown fields are skipped). The platform does only the crypto (`java.security`). An optional second check with `CertPathValidator` (PKIX) is off by default, because PKIX rejects some chains that libdd-rc accepts.

**Parity with libdd-rc:** 0 verdict differences on the hardened corpus (1,361 cases, ffe-system-test-data PR #92) and on 60,000 fuzz inputs (seed 1), on the Android API 36 emulator (Conscrypt). The same code is in the spike, where the harness runs it. The verifier does not depend on PKIX for any rule, because PKIX alone accepts a wrong EKU, a leaf with `CA:TRUE` and a wrong hostname on every provider tested (Android API 36 `CertPathProvider`, Bouncy Castle 1.52 as the API 23 proxy, desktop JVM).

## Where it connects

```
FlagsClient.build()
  -> PrecomputedAssignmentsDownloader(..., signedPayloadGate = null)   // the hook
       -> handleResponse() -> readBody()
            gate == null: response.body.string()                    (today)
            gate != null: SignedPayloadGate.check(bytes, headers)   (spike)
                            -> SignedPayloadVerifier.addCertificates(DD-Payload-Certificate values)
                            -> SignedPayloadVerifier.verify(body bytes, DD-Payload-Signature value)
            rejected: log at ERROR (maintainer) and return null, as for a failed download
```

The headers are a proposal. The server API is not final:
- `DD-Payload-Signature`: base64 of the serialized `DetachedSignature`, over the exact body bytes.
- `DD-Payload-Certificate`: base64 DER of one certificate. It can repeat (leaf, intermediates). In libdd-rc, Remote Configuration delivers the certificates. Here the response carries them, because the flags SDK does not use RC.

To turn it on, `FlagsClient` must build a gate from the pinned production roots and the RC endpoint of the site (for example `config.datadoghq.com` for US1). The pinned roots and the site to hostname map do not exist yet.

## Prior work that I looked at

| Branch | What it has | What I reused |
| --- | --- | --- |
| `leo.romanovsky/fflsdk-267/response-signing-contract` (PR 4049) | `ResponseSigningVerifier`: HTTP response signing. The proof is in headers. The signature covers a request and response transcript. | The hook location (`PrecomputedAssignmentsDownloader`) and the design rule "JCA only, the pinned root never goes into a system trust store". Not the verifier. |
| `leo.romanovsky/signing-chain-local-harness` | The same contract with a certificate chain, a loopback HTTP harness and a sample demo. Local only. | Nothing. |

The PR 4049 verifier cannot pass the libdd-rc vectors, because its contract differs:

| Rule | PR 4049 `ResponseSigningVerifier` | libdd-rc contract (this branch) |
| --- | --- | --- |
| What is signed | A transcript of request and response headers and the body | The payload bytes only (`DetachedSignature`) |
| Leaf lookup | Leaf in a header. Certificate ID = SHA-256 of the leaf. | Leaf in a cache. `cert_id` = leaf SKI. |
| Chain building | Chain in header order | AKI to SKI walk over the cached certificates |
| Leaf EKU | Required. Must contain a private FFE OID (a placeholder). `anyExtendedKeyUsage` is rejected. | codeSigning, required only if the extension is present |
| Intermediate EKU | Absent, the FFE OID, or `anyExtendedKeyUsage` | Absent or codeSigning |
| Name constraints | The extension is rejected | Processed (webpki rules). The test intermediates have them. |
| Hostname (DC pin) | None | Leaf DNS SAN equals the endpoint hostname |
| Key usage and lifetime | Exact leaf and intermediate keyUsage bytes. Maximum leaf lifetime. | Not checked by libdd-rc, and not by this verifier. |
| Freshness | issued-at / expires-at in headers (at most 300 s), build-date clock floor, minimum-notBefore revocation floor | None. Certificate validity only. Revocation is out of band. |

## Tests on this branch

Run with:

```bash
./gradlew :features:dd-sdk-android-flags:testReleaseUnitTest
```

| Test class | Tests | What it checks |
| --- | --- | --- |
| `signing.payload.VectorTest` | 81 | All 20 shared vectors, with and without PKIX (40), the proto bytes of each envelope (40), and the case count (1). |
| `signing.payload.MalformedInputTest` | 23 | Truncated envelopes, bad varints, bad `cert_id` sizes, the prost rules (last value wins, groups), truncated DER, empty inputs, non-strict DER signatures, bad constructor inputs. |
| `signing.payload.MutationFuzzTest` | 12 | About 31,000 mutations of the valid case. None is accepted. |
| `signing.payload.DnsNamesTest` | 6 | The webpki name constraint tables, ported, and the pin matching. |
| `signing.payload.PkixProbeTest` | 1 | What platform PKIX checks alone. |
| `net.PrecomputedAssignmentsDownloaderSignedPayloadTest` | 6 | The hook: a valid response passes, a tampered body, a missing header, missing certificates and all 15 reject vectors give null, and no gate means no check. |

The 34 synthetic chains of the spike are not here, because they need the private test keys, and the keys are excluded.

`python3 ci/test-sync-feature-flags-precomputed-fixtures.py` tests the fetch script, including the new `exclude` option.

## Size

`:features:dd-sdk-android-flags:assembleRelease`, this branch against `origin/develop` at `0fbf409a6a`. The dex numbers come from D8 and R8 (AGP 8.9.1, `--min-api 23`) on the AAR `classes.jar`. The R8 run keeps the public API of `com.datadog.android.flags.**`, with the dependencies not on the classpath.

| Artifact | develop | this branch | Delta |
| --- | --- | --- | --- |
| `dd-sdk-android-flags-release.aar` | 510,643 | 573,034 | +62,391 bytes |
| `classes.jar` in the AAR | 555,741 | 623,563 | +67,822 bytes |
| dex, D8 (no R8) | 449,224 | 505,292 | +56,068 bytes |
| dex, R8, public API kept | 242,152 | 278,412 | +36,260 bytes |

The R8 number is an upper bound: R8 keeps the verifier here because `PrecomputedAssignmentsDownloader` can receive a gate. The standalone spike measured about 28 KB dex for the library alone with R8. The size is not in single-digit KB.

## Checks on this branch

- Unit tests: `testReleaseUnitTest` for the flags module, 1,341 tests, 0 failures. 129 of them are new.
- ktlint: passes.
- API surface (`checkApiSurfaceChanges`, `apiCheck`): passes. All new types are `internal`.
- detekt (`detektMain`): 484 findings, all in `internal/signing/payload/` (mostly `MagicNumber` in the DER and algorithm tables, `UnsafeThirdPartyFunctionCall`, `ThrowingInternalException`). Not fixed, because this is a spike.

## Open questions

- The server API: header names, or a signed envelope in the body.
- Certificate delivery without Remote Configuration.
- The production roots and the site to hostname map.
- The real RC PKI profile: wildcard SANs, RSA, keyCertSign. libdd-rc accepts a wildcard SAN and an intermediate without keyCertSign, and this verifier now does the same.
