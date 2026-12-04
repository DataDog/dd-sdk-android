# Response signing v1 conformance vectors (draft)

These files test signers and verifiers of the FFE profile of RFC 9421 in
[PROFILE.md](PROFILE.md): response signing v1. "Custom-transcript design" means
the earlier, unreleased protocol that v1 replaces. Its corpus is removed. The
applicable cases are ported here. They are test data for a prototype.

| File | Content |
| --- | --- |
| `corpus.json` | Response cases for verifiers, and signer cases for the edge |
| `manifest.json` | SHA-256 and case counts of `corpus.json` |

`response-signing/generate-v1.py` writes both files. Most cases use the
credentials and roots in `../chain/`. The `certificates` group uses certificates
that `response-signing/v1_certificates.py` builds from fixed key labels. These
are the same certificates as in the custom-transcript design corpus.

## Running a verifier

1. Use `now` of the case as the current Unix time in seconds. All cases use the
   fixed time of `../chain/manifest.json` (2026-11-19T12:00:00Z), unless the case
   has its own `now`.
2. Use the file `anchor_der_base64` as the only trusted root. When a case has its
   own `anchor_der_base64`, use that root for that case instead.
3. `request` is the request that the SDK sent: the SDK's own copy. Build the
   signature base from this copy and from `response`. Keep header order,
   duplicate field lines and URL escaping.
4. `response.body_base64` holds the application bytes after content decoding.
   When `wire_body_base64` is present, transport tests serve those gzip bytes
   with the `content-encoding` header. Direct verifier tests use `body_base64`.
5. Assert `expected_accept`. For a rejected case, assert `sdk_reason` in each
   SDK. `rejection_reason` is a rule code. It is not a required native error
   string.
6. For an accepted case, compare the signature base that you built with
   `signature_base` (exact text, lines joined by `\n`, no final newline). Also
   compare the values that you act on with `verified_response_headers`.

A field `spec_reading` can mark a case that depends on a reading of PROFILE.md
that is not final. See [Spec readings](#spec-readings).

## Case fields

| Field | Content |
| --- | --- |
| `id` | Unique case name. A ported case keeps the custom-transcript design name where possible. |
| `group` | `ported`, `components`, `parameters`, `labels`, `signature-bytes`, `digests`, `structured-fields`, `values` or `certificates` |
| `v1_case` | The custom-transcript design case that this case ports, or `null` |
| `description` | What the case tests |
| `credential` | The `../chain/` file whose key signed the response, or `null` for a `certificates` case (information only) |
| `anchor` | The `../chain/` root file of the trust anchor, or `null` for a `certificates` case (information only). A `certificates` case always has `anchor_der_base64`. |
| `now` | Unix time in seconds |
| `request` | `method`, `url`, `headers` (list of `[name, value]`), `body_base64` |
| `response` | `status`, `headers`, `body_base64`, optional `wire_body_base64` |
| `expected_accept` | `true` or `false` |
| `rejection_reason`, `sdk_reason` | Rule code and SDK reason code of a rejected case (see below) |
| `signature_base` | Accepted cases: the exact signature base |
| `verified_response_headers` | Accepted cases: the value of each covered act-on header (rule 4) |
| `spec_reading` | Optional: the reading that the case depends on |
| `rule_code_informative` | `true` on a rejected case whose bytes a joining stack can change (see [Repeated field lines](#repeated-field-lines)). `sdk_reason` is normative, and `rejection_reason` is informative (PROFILE.md rule 6). |
| `platform_dependent` | `true` when even `sdk_reason` depends on the stack. Every stack must reject. |

`verified_response_headers` has one key for each of `dd-flag-selection-ignored`
and `x-datadog-feature-flags-minimum-leaf-not-before` that the signature covers.
A header that is present but not covered is not a key. The SDK does not act on it.

## Signer cases

Each entry of `signing_cases` gives a credential, a request and the origin
response. The signer adds the proof headers. The edge test then gives the signed
response to the reference verifier.

| Field | Content |
| --- | --- |
| `id`, `description` | Case name and text |
| `credential` | Credential object, the same shape as the `../chain/` JSON files |
| `credential_source` | The `../chain/` file or files that the credential came from, or `response-signing/v1_certificates.py` |
| `anchor_der_base64` | Optional root override, as for response cases |
| `now`, `request` | As for response cases. `request` is what the edge received. |
| `origin_response` | `status`, `headers` (the headers before signing) and `body_base64` |
| `expected_signing` | `true` when the signer must sign, `false` when it must refuse |
| `refusal_reason` | Rule code when `expected_signing` is `false` |
| `example_response` | When `expected_signing` is `true`: one signed response that the reference verifier accepts |
| `no_v1_intent` | On an `accept-signature` refusal: `true` when `Accept-Signature` cannot be parsed as RFC 8941 or has no `ffe` member with the v1 `tag`. The request then shows no v1 intent. The edge returns the response unsigned, with no skip header. `false` for a v1 `invalid_request`. |
| `skip_reason` | The value of `x-datadog-feature-flags-signing-skipped` that the edge sends on a refusal (PROFILE.md "Skip reason"). `null` when the signer signs, or when `no_v1_intent` is `true` (no skip header). |

A signer does not need to reproduce `example_response`. ECDSA signatures differ,
and the signer can choose `created`, `expires` and extra covered components
inside the rules. To check signer output, write a JSON object that maps each
signer case `id` to the signed response (`status`, `headers`, `body_base64`).
For a refusal, write the unsigned response or `null`. When you write the unsigned
response, the verifier also checks its `x-datadog-feature-flags-signing-skipped`
header against `skip_reason`. Then run:

```sh
python3 ci/verify-response-signing-v1-vectors.py --signer-output output.json
```

### Signer rules

The reference signer covers these components, in this order:

1. Each component of the request `Accept-Signature` member `ffe`, in its order.
2. Each request header of the rule 2 allowed set that the edge received and that
   step 1 does not list, with `;req`, in the order of the rule 2 list.
3. `x-datadog-feature-flags-minimum-leaf-not-before` and
   `dd-flag-selection-ignored`, when the edge sends them. In this prototype the
   edge never sends the leaf floor, so no signer case has it.

The parameters are `created`, `expires`, `nonce`, `keyid`, `alg` and `tag`, in
this order. `nonce` is the value from `Accept-Signature`. The signature is low-s
(`s <= n / 2`). Every Byte Sequence is canonical base64 with padding.

The signer refuses, and the response has no `ffe` signature, when:

| `refusal_reason` | Rule |
| --- | --- |
| `request-digest` | The request `Content-Digest` is absent, malformed, or does not match the request body. Malformed includes a parameter on the `sha-256` member, missing base64 padding and non-zero pad bits. |
| `accept-signature` | `Accept-Signature` breaks a rule of the PROFILE.md "Request" section: it is absent or malformed, it does not have exactly one member (label `ffe`), its list is not exactly the required set, its parameters are not exactly `nonce`, `tag` and `alg`, or a value is wrong. |
| `duplicate-request-header` | A request header of the allowed set has more than one field line. |
| `request-header-value` | A request header of the allowed set has a value that rule 5 rejects (a character outside 0x20 to 0x7E, or a comma outside `x-dd-feature-flags-capabilities`). |
| `component-absent` | `Accept-Signature` lists a request header that the request does not have. |
| `credential` | The credential has the wrong shape, or the chain fails the PROFILE.md "Chain and certificate rules" at `now`. |
| `key-mismatch` | The private key does not match the leaf. |

When a request breaks more than one rule, any refusal code is valid. Each signer
case breaks exactly one rule.

`skip_reason` comes from `refusal_reason`:

| `refusal_reason` | `skip_reason` |
| --- | --- |
| `request-digest`, no `Content-Digest` field line | `request_digest_missing` |
| `request-digest`, any other digest failure | `request_digest_mismatch` |
| `accept-signature` with `no_v1_intent: true` | `null` (no skip header) |
| `accept-signature` with `no_v1_intent: false`, `duplicate-request-header`, `request-header-value`, `component-absent` | `invalid_request` |
| `credential`, `key-mismatch` | `signing_unavailable` |

## Rule codes

The verifier applies the checks in this order. Each rejected case breaks one rule.

| Step | `rejection_reason` | `sdk_reason` | Check |
| --- | --- | --- | --- |
| 1 | `accept-signature` | `unsupported-request` | The SDK's own `Accept-Signature` is absent, has more than one field line, is malformed, does not list exactly the rule 1 required set (each component once), has parameters other than exactly `nonce`, `tag` and `alg`, or has a second member `ffe`. The nonce is 32 lowercase hex digits. `tag` and `alg` have the profile values. |
| 1 | `request-digest` | `unsupported-request` | The SDK's own `Content-Digest` is absent, has more than one field line, is not `sha-256=:<base64>:` in canonical base64 with padding and without parameters, or does not match the request body. |
| 1 | `duplicate-request-header` | `unsupported-request` | A request header of the allowed set has more than one field line. |
| 1 | `request-header-not-ascii` | `unsupported-request` | A request header of the allowed set has a character outside 0x20 to 0x7E. |
| 1 | `combined-semantic-header` | `unsupported-request` | A request header of the allowed set, other than `x-dd-feature-flags-capabilities`, contains a comma. |
| 2 | `response-status` | `invalid-proof` | The status is not 200. |
| 3 | `signature-input-syntax` | `invalid-proof` | A `Signature-Input` field line is not a valid RFC 8941 dictionary, the `ffe` member is not an inner list of strings, or a parameter key occurs twice. |
| 3 | `signature-syntax` | `invalid-proof` | A `Signature` field line is not a valid RFC 8941 dictionary, or the `ffe` member is not a byte sequence without parameters. The byte sequence is not canonical base64 with padding. |
| 3 | `missing-proof` | `missing-proof` | No `Signature-Input` member `ffe`, no `Signature` member `ffe`, or a proof header is absent (certificate, chain, content digest). |
| 3 | `duplicate-proof` | `invalid-proof` | More than one member `ffe` in `Signature-Input` or `Signature` (on one line or on several lines), or more than one field line of a proof header. |
| 4 | `component-not-allowed` | `invalid-proof` | A covered component is not in the rule 2 allowed set. Only `;req` (or `;req=?1`, the same parsed value) is allowed, and only on request components. |
| 4 | `component-duplicate` | `invalid-proof` | The same component occurs twice. |
| 4 | `required-component-missing` | `invalid-proof` | Rule 1: a component of the SDK's `Accept-Signature` is not covered. |
| 4 | `request-header-not-covered` | `invalid-proof` | Rule 3: the SDK sent a request header of the allowed set, and it is not covered with `;req`. |
| 5 | `parameter-alg`, `parameter-tag`, `parameter-nonce`, `parameter-keyid`, `parameter-created`, `parameter-expires` | `invalid-proof` | Rule 6: the parameter is absent, has the wrong type, or has the wrong value. `keyid` is 64 lowercase hex digits. `created` and `expires` are integers of 0 or more. |
| 5 | `parameter-unknown` | `invalid-proof` | Rule 6: a signature parameter other than these six. |
| 6 | `certificate-base64`, `certificate-size` | `invalid-proof` | The leaf header is not canonical standard base64, or is too large. |
| 6 | `chain-count`, `chain-encoding` | `invalid-proof` | The chain header has 1 to 3 entries, each canonical base64 without spaces. |
| 6 | `parameter-keyid` | `invalid-proof` | `keyid` is not the SHA-256 of the leaf DER. |
| 7 | `covered-component-absent` | `invalid-proof` | A covered component is absent from the SDK's request or from the response. |
| 7 | `multiple-field-lines` | `invalid-proof` | Rule 5: a covered response header has more than one field line. |
| 7 | `header-value-not-ascii` | `invalid-proof` | Rule 5: a covered response header value has a character outside 0x20 to 0x7E. |
| 7 | `combined-response-header` | `invalid-proof` | Rule 5: a covered response header value, other than `x-datadog-feature-flags-signing-chain`, contains a comma. Two field lines that a stack joins with `, ` fail here. |
| 8 | `response-time` | `expired-proof` | Rule 9 proof time rules. |
| 9 | `chain-root`, `chain-link`, `chain-name`, `key-identifier`, `validity-containment`, `certificate-encoding`, `critical-extension`, `unsupported-constraint`, `leaf-basic-constraints`, `leaf-key-usage`, `leaf-eku`, `leaf-lifetime`, `intermediate-basic-constraints`, `intermediate-path-length`, `intermediate-key-usage`, `intermediate-eku`, `root-eku`, `root-path-length` | `invalid-certificate` | Rule 8: PROFILE.md "Chain and certificate rules". |
| 9 | `certificate-time` | `expired-proof` | Rule 9: a certificate window does not contain `now`, `created` or `expires`. |
| 10 | `response-digest-syntax` | `invalid-proof` | `x-datadog-feature-flags-content-digest` is not one `sha-256` member without parameters, with a 32-byte byte sequence in canonical base64 with padding. |
| 10 | `response-digest` | `invalid-signature` | The digest does not match the SHA-256 of `body_base64`. |
| 11 | `signature-length` | `invalid-proof` | Rule 11: the signature is not 64 bytes. |
| 11 | `signature-encoding` | `invalid-proof` | `r` or `s` is 0, or is `n` or more. |
| 11 | `signature-high-s` | `invalid-proof` | `s > n / 2`. The signature is otherwise valid. |
| 11 | `signature-mismatch` | `invalid-signature` | ECDSA P-256 SHA-256 verification of the signature base fails. |

A high-s signature (`s > n / 2`) causes a reject (`signature-high-s`). This is a
change from the custom-transcript design, which accepts it.

## Spec readings

PROFILE.md commits `537cd48` and `3d518bc` decide the earlier open readings. No
case has `spec_reading` at this revision. The verifier and the corpus follow these
decisions:

- `@signature-params` is the parsed `ffe` member serialized again (RFC 8941
  section 4.1). Extra whitespace that RFC 8941 allows does not change the base.
- A second `ffe` member, on one line or on two lines, and a duplicate parameter
  key cause a reject. RFC 8941 keeps the last value of a duplicate key, so these
  cases are signed so that such a parser would accept them.
- Unknown signature parameters and `Signature` member parameters cause a reject.
- Both digest headers have exactly one member, `sha-256`: a 32-byte byte
  sequence with no parameters.
- Every Byte Sequence (`Signature` and both digests) is canonical base64 with
  padding. RFC 8941 section 4.2.7 lets a parser accept missing padding and
  non-zero pad bits. This profile does not. The cases are signed so that a lenient
  decoder gets valid bytes.
- A field line with only other labels is ignored (rule 7).

## Repeated field lines

Some stacks join repeated field lines before the SDK sees them. Browser `fetch`
and iOS `HTTPURLResponse` join response lines with `, `. iOS `URLRequest` joins
request lines with `,`. The stacks also trim SP and HTAB at each end of a value.
So `rule_code_informative: true` is on each rejected case that has one of these:

- A repeated field line in the request or the response.
- A `,` in a request header of the allowed set, other than
  `x-dd-feature-flags-capabilities`.
- A `,` in `Signature-Input`, `Signature`, a digest header or the certificate.
- `, ` in the chain. The chain separates its entries with `,` and no space, so
  only `, ` counts there.

Assert `sdk_reason` on these cases. The rule code can differ on a joining stack.
For example, a joined `content-type` fails as `combined-response-header`, not as
`multiple-field-lines`.

`repeated-capabilities-request-lines` also has `platform_dependent: true`. The
capabilities value can hold commas, so a joining stack cannot see the second
line. It builds another value, and the signature fails (`invalid-signature`). A
stack that sees two lines rejects with `duplicate-request-header`. Both reject.

The reference verifier checks each informative case twice: as sent, and with
joined lines. It requires the same `sdk_reason`, except for a platform-dependent
case, which must only reject. It also checks that each accepted case with
repeated lines still accepts when the lines are joined.

## Counts

`response-signing/v1/manifest.json` has the counts by group. At this revision:
245 response cases (56 accepted, 189 rejected, 16 with
`rule_code_informative`, 1 with `platform_dependent`) and 65 signer cases (18 sign, 47 refuse).

| Group | Accepted | Rejected |
| --- | --- | --- |
| `ported` | 26 | 55 |
| `components` | 5 | 25 |
| `parameters` | 1 | 17 |
| `labels` | 3 | 9 |
| `signature-bytes` | 0 | 16 |
| `digests` | 0 | 13 |
| `structured-fields` | 2 | 14 |
| `values` | 2 | 12 |
| `certificates` | 17 | 28 |

Rule 10 (client state) and the stale-age rule have no cases.

## Ported custom-transcript design cases

`v1_case` names the custom-transcript design case that a case ports. The
`certificates` group ports the rule 8 chain and certificate cases and the five
supplements (isolated certificate rules, subject DER, extension profile, nested
DER and near expiry). Its response cases keep the v1 names. Its signer cases add
the prefix `signer-`.

These custom-transcript design cases are not ported:

| v1 cases | Reason |
| --- | --- |
| `legacy-v1-transcript-tail`, `previous-v1-header-layout` | They test the binary transcript layout. v1 has no transcript. |
| `chain-v2-prototype-domain`, `unsupported-prototype-version-3` | They test the transcript domain and the version header. `tag-v2` and `tag-v3` test the v1 tag. |
| `noncanonical-issued-at` | v1 `created` is an RFC 8941 Integer. The `parameter-created-*` cases test it. |
| `signature-trailing-der` | v1 signatures are raw `r \|\| s`, not DER. The `signature-bytes` group tests the length and the scalars. |
| `changed-semantic-header` | It tests a transcript slot. In v1, `request-header-not-covered` and the `changed-*` cases test a changed bound header. |
| Every `signed-headers-*`, `response-headers-*` and `*-signed-*-headers` case, `signed-header-absent`, `unlisted-bound-header`, `duplicate-listed-response-header`, `valid-signed-headers-at-limits`, `valid-response-list-content-type-only`, `valid-response-list-extra-names`, `valid-unlisted-response-header-not-verified`, and the signer cases `signer-listed-header-absent`, `signer-unlisted-bound-header`, `signer-signed-headers-unsorted` | They test the signed header list headers. v1 replaces these lists with the covered component list. The `components` group and rules 1 to 4 test it. |
| `valid-top-level-flag-selection-not-selection` | It tests how the edge reads a flag selection from the body. A v1 SDK acts on `dd-flag-selection-ignored` only when it is covered (rule 4). It does not read the request body. |
| The near-expiry signer case `proof-outlives-leaf-by-one-second` | It signs at the same time as `signer-leaf-expires-in-299-seconds`, so it adds no test. |

## Validation

```sh
python3 response-signing/generate-v1.py --check
python3 ci/verify-response-signing-v1-vectors.py
python3 ci/validate-response-signing-v1.py
```

`ci/verify-response-signing-v1-vectors.py` is an independent verifier. It was
written from PROFILE.md and RFC 9421 only. It does not import the generator. It
uses `ci/response_signing_certificates.py` for the chain and certificate rules
(rule 8). That module came from the custom-transcript design verifier. It also checks
each expected result in `../chain/manifest.json`. The validator also checks the
`../chain/` hashes and credential shapes.

The rules of PROFILE.md commits `bd4ea68`, `537cd48`, `3d518bc` and `1238228`,
the red-team rules (low-s, canonical base64, skip reason), and the joined-line
check came after the first independent version. The generator author added them to the
verifier. Each one is a small, separate check that follows the profile text.
