# ffe-v1 chain-only cases

These cases test the one X.509 chain verifier that each FFE client ships in the
RFC 9421 v1 stack:
- Android `ResponseSigningVerifier` (dd-sdk-android#4267).
- iOS `FlagsSigningCertificate.swift` (dd-sdk-ios#3526).
- Browser `verification.ts` (openfeature-js-client#485).

**TEST ONLY.** The keys in `../keys/` are public test keys.

## The ffe-v1 profile

The profile is the "Chain and certificate rules" section of
`response-signing/v1/PROFILE.md`, with the RC certificate profile, and three
additions:
1. Every certificate signature is ECDSA P-256 with SHA-256 (`ecdsa-with-SHA256`
   in the TBS and in the outer AlgorithmIdentifier).
2. Every certificate SPKI, the leaf SPKI included, is `id-ecPublicKey` with
   `prime256v1` and an uncompressed point.
3. Every certificate serial (leaf, intermediates and pinned root) is a
   positive, non-zero DER INTEGER with 1 to 20 content octets (RFC 5280
   section 4.1.2.2). Else the rule code is `certificate-serial`. So a serial
   of 0, a negative serial, and a positive 20-byte value whose DER has 21
   octets (a leading 0x00) are rejects.

The path length is a lower bound (`pathLen >= i`) and at most 255, because
webpki reads it as one octet. A larger value is a reject, and a verifier must
not overflow on it (the cases go to 2^64 + 1).

The EKU, key identifier and path length rules match libdd-rc and webpki. A
client that runs the ffe-v1 rules and then the libdd-rc core gets the ffe-v1
verdict on every case.

The main rules (PROFILE.md has the full text):
- Strict DER. Each extension at most once. Policy mappings, policy constraints
  and inhibitAnyPolicy cause a reject. An unknown critical extension causes a
  reject.
- Every time, in the Validity or elsewhere, has the strict UTCTime or
  GeneralizedTime form and is not before 1970 (`certificate-encoding`), as in
  webpki.
- DNS names, in the leaf SAN and in a permitted subtree: 1 to 253 ASCII bytes,
  labels of 1 to 63 letters, digits and hyphens, no hyphen first or last
  (RFC 5280 section 4.2.1.6). So an empty label, a leading or trailing dot, a
  wildcard, `_`, a space and a non-ASCII byte cause a reject. webpki allows `_`,
  so the ffe-v1 rule is stricter there.
- nameConstraints: only on an intermediate, critical, permitted dNSName subtrees
  only (`name-constraints`). Each leaf SAN entry is inside one permitted subtree
  of each name-constrained intermediate (`name-constraints-permitted`).
- An intermediate has no subjectAltName, critical or not (`intermediate-san`).
  The SAN of the pinned root is not checked.
- Leaf: basicConstraints is optional. If present: cA FALSE and no path length,
  critical or not. Critical keyUsage with digitalSignature only. The EKU is
  present and contains codeSigning. Other OIDs, for example the FFE EKU, are
  allowed. A SAN with dNSName entries only
  (`leaf-san`). One entry equals `ff-cdn.` + the case `site`
  (`leaf-site-host`). `not_after - not_before <= 259500`.
- Intermediate `i` (index 0 issued the leaf): critical basicConstraints with cA
  TRUE and a path length from `i` to 255. Critical keyUsage with keyCertSign and
  cRLSign. The EKU is absent, or it contains codeSigning. The FFE EKU alone or
  anyExtendedKeyUsage alone is a reject.
- Pinned root: an EKU must have codeSigning, the FFE EKU or anyExtendedKeyUsage
  (webpki does not check the EKU of a trust anchor). A path length is from the
  number of intermediates to 255.
- Key identifiers (`key-identifier`): the leaf and each intermediate have an SKI
  and an AKI keyIdentifier. The pinned root has an SKI, and its AKI is optional.
  Each one has 16 to 64 bytes. Each AKI equals the SKI of the issuer. No other
  certificate in the chain has the leaf SKI.
- Chain: 1 to 3 ordered intermediates. Each certificate is at most 4096 bytes.
  Names chain, and each certificate lies inside the validity of its issuer.
- Time, for the leaf, each intermediate and the pinned root:
  `not_before <= now < not_after`, `not_before <= created`, `expires <= not_after`.

The FFE EKU is the placeholder `1.3.6.1.4.1.99999.1.1`, as in #91.

The ffe-v1 profile is normative for the FFE clients. libdd-rc is an informative
oracle only. Its own `libdd-rc` profile (`../groups/`) does not change.

## Case format

Each file has `group`, `profile` (`ffe-v1`), `description`, an optional
`source`, and `cases`. Each case has:
- `leaf_b64`: the leaf (base64 DER).
- `intermediates_b64`: the intermediates in order. Index 0 issued the leaf.
  Index `i + 1` issued index `i`.
- `root_b64`: the pinned root.
- `site`: the configured site (`datad0g.com`). The expected leaf SAN host is
  `ff-cdn.` + site.
- `now`, `created`, `expires`: Unix seconds. `created` and `expires` are the
  RFC 9421 signature parameters. Most cases use `created = expires = now`.
- Optional `leaf_signature`: `message_b64` and `signature_b64` (64 bytes, r || s).
  The verifier checks it with the leaf key after the chain, with the v1 rules:
  64 bytes, `1 <= r, s < n`, low-s only, then ECDSA P-256 SHA-256.
- `expected.ffe-v1`: `verdict` (`accept` or `reject`) and `rule_code` (the v1
  reason code, `null` for accept). The verdict is normative. A client maps its
  own error to the rule code. The SDK reason of each rule code is in the table of
  `../../v1/README.md`. `chain-count` and `certificate-size` map to
  `invalid-proof`, also for a chain-only case; the other chain and certificate
  codes map to `invalid-certificate`, and `certificate-time` to `expired-proof`.
- `expected.libdd-rc`: informative. The libdd-rc result for the same chain
  (`mode: chain` uses a placeholder payload signature, so `Signature` means the
  chain is accepted).
- Informative fields, for example `wycheproof_result`, `limbo_id`, `fuzz_mutation`.

## Groups

| Group | Cases | Accept | Reject | Content |
| --- | ---: | ---: | ---: | --- |
| `v1-rules` | 83 | 22 | 61 | The v1 rules on the v1 base chain: leaf, intermediate and root rules (EKU, path length up to 255), forbidden, unknown and duplicate extensions, the 4096-byte limit, validity containment, names, key identifiers (missing, mismatched, a leaf SKI that another certificate has, a root without AKI or SKI), 0 to 4 intermediates and their order, and the time rules. |
| `v1-der` | 97 | 3 | 94 | Port of `edge-der`: DER length forms in the leaf TBS, the outer leaf and the intermediate extensions. |
| `v1-integers` | 58 | 19 | 39 | Port of `edge-integers`: pathLenConstraint values 0 to 2^64+1, negative and non-minimal; leaf, intermediate and root serials; SKI and AKI lengths. |
| `v1-validity` | 32 | 11 | 21 | Port of `edge-validity`: windows at 2^31, 2^32, 2049/2050 and 9998, malformed times, clocks at 0, 2^53/1000 and the 64-bit millisecond limit. |
| `v1-cert-ecdsa` | 11 | 2 | 9 | Port of `edge-ecdsa` as certificate signatures: r and s edges in the intermediate signature on the leaf. |
| `v1-alg-mixed` | 81 | 1 | 80 | Port of `alg-mixed` on v1-profile certificates. Only P-256 SHA-256 for root and intermediate is accepted. |
| `v1-wycheproof-p1363` | 262 | 103 | 159 | Wycheproof ECDSA P-256 SHA-256 P1363 tests (commit `c0cfeee0`) as leaf signatures. |
| `v1-limbo` | 297 | 0 | 297 | Port of `limbo` and `limbo-chain` (commit `b1242378`) as ordered chains. |
| `v1-fuzz-regressions` | 83 | 0 | 83 | Port of the certificate mutations in `fuzz-regressions` as ordered chains. |
| `v1-rc-profile` | 131 | 28 | 103 | The RC certificate profile on an RC-shaped chain (root R1, S1, name-constrained A1, leaf): chain depth, nameConstraints, the leaf SAN and the site host, the DNS name syntax in the SAN and in the permitted subtrees, a SAN on a CA, the leaf basicConstraints and EKU, the issuer EKU, strict DER and time forms for each certificate, a time in an extension, and the 4096-byte limit for A1 and the root. |
| **Total** | **1135** | | | |

Notes:
- The edge ports use a v1 base chain: the core root as the pinned root, a v1
  intermediate (key `keys/edge/edge_ca_6`) and a v1 leaf (key `leaf_valid`)
  with the EKU {FFE, codeSigning}, the SAN DNS:ff-cdn.datad0g.com and a
  lifetime of 259200 s. Each case changes one thing on this base. The libdd-rc
  column uses `ff-cdn.datad0g.com` as the endpoint host.
- The `v1-rc-profile` chains come from `rc_variants()` in
  `response-signing/v1_certificates.py`. Their keys are synthetic keys derived
  from public labels. They are not the RC test chain keys.
- The limbo and fuzz-regression certificates do not follow the v1 profile (no
  SAN for the site host, serverAuth EKUs, long leaf lifetimes). So these ports
  are rejects, most of them `leaf-san`, `leaf-key-usage` or `leaf-eku`. They still test that a v1 verifier rejects them and
  parses them without a crash. 126 limbo cases have no intermediate or no
  ordered chain, and 12 fuzz regressions are not chain cases (envelope, host
  or certificate-set mutations). These stay libdd-rc-only.
- In Wycheproof, 70 tests that Wycheproof calls valid are rejects in ffe-v1
  (`signature-high-s`), because v1 accepts only low-s leaf signatures.

## libdd-rc-only groups

These `../groups/` cases need the RC detached envelope or the SKI certificate
pool, so they have no chain-only form: `edge-envelope`, `edge-payload`, the
pool cases of `core` (unknown `cert_id`, missing intermediate, unrelated
certificates) and the `edge-chain` loops. The `wycheproof-ecdsa-p256` DER
signatures are the libdd-rc payload signature form; v1 uses
`v1-wycheproof-p1363` instead.

## Reference verifier

`ci/ffe-v1-reference/run.py` gives every `expected.ffe-v1` value. It calls
`validate_chain` of `ci/response_signing_certificates.py`, the same chain rules
as the RFC 9421 corpus verifier (see `ci/ffe-v1-reference/SOURCE.md`). It adds
two rules from `ci/verify-response-signing-v1-vectors.py`: the chain count
(step 6, `chain-count`) and the leaf signature (step 11).

How the three ffe-v1 additions are checked:
- Additions 1 and 2: the reference already enforces them. Its
  `parse_certificate` requires `ecdsa-with-SHA256` and a P-256 SPKI for every
  certificate (`certificate-encoding`).
- Addition 3: `run.py` adds the serial rule as a wrapper rule (`check_serial`,
  `certificate-serial`) after `validate_chain` and before the leaf signature.

```bash
python3 ci/ffe-v1-reference/run.py check
```

The adapter mode reads one case for each line on stdin and writes
`{"id", "verdict", "rule_code"}` for each line:

```bash
python3 ci/ffe-v1-reference/run.py adapter < cases.jsonl
```

Regenerate the cases. It needs the keys of `alg-gen` in `../keys/alg/` and the
Wycheproof file `testvectors_v1/ecdsa_secp256r1_sha256_p1363_test.json` at
commit `c0cfeee0` under `<wycheproof-dir>`. The test vectors are also in
`v1-wycheproof-p1363.json`, so a run can rebuild that file from the group
instead of a Wycheproof checkout. ECDSA certificate signatures are randomized,
so each run changes the bytes but not the expected results.

```bash
cargo run --release --manifest-path ci/rc-detached-vectors/Cargo.toml --bin v1-gen -- \
  response-signing/rc-detached <wycheproof-dir>
```
