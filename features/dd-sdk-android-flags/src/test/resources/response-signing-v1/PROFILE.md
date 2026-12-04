# Response signing v1: an RFC 9421 profile (draft)

Status: draft for a prototype.

## Names

- This profile is response signing **v1**. It is the only response-signing protocol.
- It replaces an earlier, unreleased custom-transcript design, whose corpus is
  removed. The chain, certificate and time rules of that design continue here.
  See "Chain and certificate rules".
- The `tag` is `datadog.feature-flags.precomputed-assignments.v1`. The label is `ffe`.

v1 carries the security properties of the custom-transcript design in the
standard format of [RFC 9421 HTTP Message Signatures](https://www.rfc-editor.org/rfc/rfc9421).
The edge signs each assignment response. The signature also covers the request
that the SDK sent. The X.509 chain rules, the time rules and the client state
(high-water mark and leaf floor) do not change from the custom-transcript design.

## What changes from the custom-transcript design

| Custom-transcript design | v1 |
| --- | --- |
| Custom binary transcript with `lp()` fields | RFC 9421 signature base (text lines) |
| Domain `datadog.feature-flags.precomputed-assignments.v1\0` (binary transcript) | `tag="datadog.feature-flags.precomputed-assignments.v1"` |
| Request headers `x-datadog-feature-flags-signature-version`, `x-datadog-feature-flags-request-nonce`, capability `response-signing-v1` | Request header `Accept-Signature` (RFC 9421 section 5.1) with the nonce |
| Proof headers `signature`, `issued-at`, `expires-at`, `certificate-id` | `Signature-Input` and `Signature`, with `created`, `expires`, `keyid` and `nonce` |
| Signed header lists (`x-datadog-feature-flags-signed-headers`, `x-datadog-feature-flags-signed-response-headers`) | The covered component list in `Signature-Input`, checked by the verifier rules below |
| DER ECDSA signature, high-s accepted | `ecdsa-p256-sha256`: raw `r \|\| s`, 64 bytes (RFC 9421 section 3.3.4), low-s only |
| `SHA256(request body)`, `SHA256(response body)` in the transcript | Digest headers, covered as components (see "Body digests") |

These headers do not change: `x-datadog-feature-flags-signing-certificate` (leaf
DER, standard base64), `x-datadog-feature-flags-signing-chain` (1 to 3
intermediates) and `x-datadog-feature-flags-minimum-leaf-not-before`.

## Request

An SDK that wants a signed response sends:

```
Accept-Signature: ffe=("@status" "content-type" "x-datadog-feature-flags-content-digest" "x-datadog-feature-flags-signing-certificate" "x-datadog-feature-flags-signing-chain" "@method";req "@authority";req "@path";req "@query";req "content-digest";req "dd-client-token";req);nonce="<nonce>";tag="datadog.feature-flags.precomputed-assignments.v1";alg="ecdsa-p256-sha256"
Content-Digest: sha-256=:<base64 SHA-256 of the request body>:
```

- The label is `ffe`. A response signature with another label is not a v1 proof.
- `<nonce>` is 32 lowercase hex digits from a CSPRNG (16 bytes). It is a new value for each request.
- The list in `Accept-Signature` is exactly the required set (rule 1), each component once, with no extra components. The edge adds the other components that rule 3 needs.
- `Accept-Signature` has exactly one member, label `ffe`. Its parameters are exactly `nonce`, `tag` and `alg`, each once, and all three are required. `tag` and `alg` have the profile values. Any other parameter, including `created`, `expires` and `keyid`, means the edge does not sign.
- The edge returns the response unsigned in two cases, and logs them differently:
  - `Accept-Signature` cannot be parsed as RFC 8941, or has no `ffe` member with the v1 `tag`. The request shows no v1 intent. The edge sends no skip header.
  - The `ffe` member has the v1 `tag`, but breaks another rule here: a bad nonce, `alg` or parameter, a duplicate component, a second `ffe` member, or a component outside the allowed set. This is a v1 `invalid_request`.
  In both cases a `required` SDK rejects the unsigned response.
- Some staging-only headers are deliberately unbound. See "Unbound staging headers".
- The edge never emits `x-datadog-feature-flags-minimum-leaf-not-before` in this prototype. It covers `dd-flag-selection-ignored` every time it emits it.
- The SDK sends `Content-Digest` over the exact request body bytes that it sends. The SDK does not compress the request body.

## Response

```
Signature-Input: ffe=("@status" "content-type" ... "dd-client-token";req);created=1796140000;expires=1796140300;nonce="<nonce>";keyid="<leaf SHA-256, 64 lowercase hex>";alg="ecdsa-p256-sha256";tag="datadog.feature-flags.precomputed-assignments.v1"
Signature: ffe=:<base64 of r || s, low-s>:
x-datadog-feature-flags-content-digest: sha-256=:<base64 SHA-256 of the decoded response body>:
x-datadog-feature-flags-signing-certificate: <leaf DER, base64>
x-datadog-feature-flags-signing-chain: <int[0]>,<int[1]>
```

`keyid` is the SHA-256 of the leaf DER, in lowercase hex. It replaces the
custom-transcript design `certificate-id` header.

## Byte Sequences

Every RFC 8941 Byte Sequence in this profile is canonical standard base64 with
padding. This applies to the `Signature` member and to the `sha-256` member of
both digest headers.

- The length of the base64 text is a multiple of 4. Missing `=` padding causes a reject.
- The pad bits are zero. A last base64 character with a non-zero pad bit causes a reject.
- So the text is exactly the base64 encoding of the decoded bytes.

RFC 8941 section 4.2.7 lets a parser accept missing padding and non-zero pad
bits. This profile does not. A lenient decoder gives one byte value for several
texts, so the profile closes that gap.

## Body digests

RFC 9530 `Content-Digest` is over the content as sent, after content coding
(gzip, br). iOS `URLSession`, Android OkHttp and browser `fetch` decode the
content before the SDK sees it. So the SDK cannot compute the RFC 9530 value of a
compressed response.

Both digest headers are an RFC 8941 Dictionary with exactly one member, `sha-256`.
Its value is a canonical Byte Sequence of exactly 32 bytes. The `sha-256` member
has no parameters. Any other member or form causes a reject.

- **Response:** the edge sends `x-datadog-feature-flags-content-digest`. It has the
  RFC 9530 syntax (`sha-256=:...:`), but it is over the application bytes after
  content decoding. This is the same body rule as the custom-transcript design. The verifier computes the
  digest of the bytes it got, and compares it with the header before it builds
  the signature base.
- **Request:** the SDK sends a standard `Content-Digest`, because it does not
  compress the request body. The edge must check that `Content-Digest` matches
  the request body that it received. If it does not match, the edge must not
  sign. The edge also refuses to sign when the `sha-256` member has a parameter,
  or when its Byte Sequence is not canonical. Without this check, a MITM could change the request body and keep the
  header, and the edge would sign a response for a different request.

## Verifier rules

The verifier builds the signature base from its own copy of the request and from
the response it received. It never uses a base that the server sends.

1. **Required set.** The required set is the component list in the "Request"
   section above. It is fixed by this profile. An SDK must send that full list in
   `Accept-Signature`, and the verifier rejects a configuration that sends less
   (`accept-signature`). `Signature-Input` label `ffe` must cover every component
   of the required set, in any order. The verifier checks against the profile
   list, not only against the list that it sent.
2. **Allowed set.** Every covered component must be in this list. Any other
   component causes a reject.
   - Request (`;req`): `@method`, `@authority`, `@path`, `@query`, `content-digest`,
     `dd-client-token`, `authorization`, `content-type`, `dd-application-id`,
     `dd-assignment-token`, `dd-service`, `x-rkyv`, `x-dd-feature-flags-capabilities`.
   - Response: `@status`, `content-type`, `x-datadog-feature-flags-content-digest`,
     `x-datadog-feature-flags-signing-certificate`, `x-datadog-feature-flags-signing-chain`,
     `x-datadog-feature-flags-minimum-leaf-not-before`, `dd-flag-selection-ignored`.
3. **Bind what you sent.** For each request header in the allowed set that the SDK
   sent, the signature must cover it with `;req`. A response that does not cover
   one causes a reject. This blocks a MITM that strips or adds a request header
   in flight. It also binds `dd-assignment-token` and `dd-service` (red-team gap D2).
4. **Bind what you act on.** The SDK acts on `dd-flag-selection-ignored` and
   `x-datadog-feature-flags-minimum-leaf-not-before` only when the signature covers
   them.
5. **Single values only.** A covered header that has more than one field line, or
   a value with a character outside printable ASCII (0x20 to 0x7E), causes a reject.
   The SDK rejects a comma in a covered request header that it set, except in
   `x-dd-feature-flags-capabilities`. The SDK also rejects a comma in a covered
   response header value, except in `x-datadog-feature-flags-signing-chain`. So a
   stack that joins two field lines into one value fails as `invalid-proof`, not
   as `invalid-signature`, on every platform.
   Some HTTP stacks (browser `fetch` `Headers`, iOS `HTTPURLResponse`) join
   repeated field lines with `, ` (or `,` for an iOS `URLRequest`) before the SDK
   sees them. So for cases with repeated field lines, in a request or a response,
   and for cases with a comma in a proof header (`Signature-Input`, `Signature`, a
   digest or the certificate), or `, ` in the chain (the chain separates its
   entries with `,` and no space), the corpus `sdk_reason` is normative and
   the rule code is informative. A verifier must reject these cases, but it can
   report a different rule code. A repeated `x-dd-feature-flags-capabilities`
   request line cannot be detected on every platform, because that value can hold
   commas. This is not a gap: the SDK sets that header itself, and a line that a
   MITM adds changes the value that the edge signs, so the signature fails.
6. **Parameters.** `alg` must be `ecdsa-p256-sha256`. `tag` must be
   `datadog.feature-flags.precomputed-assignments.v1`. `nonce` must equal the nonce
   that the SDK sent. `keyid` must equal the SHA-256 of the leaf DER. `created`
   and `expires` must be present. No other signature parameter is allowed, and an
   unknown one causes a reject. Each parameter appears at most once. The
   `Signature` member has no parameters. A component parameter other than `req`
   causes a reject. `;req` and `;req=?1` have the same parsed value (Boolean true),
   so both are accepted.
7. **One signature.** The response must have exactly one `Signature-Input` label
   `ffe` and one `Signature` label `ffe`. Other labels are ignored. A second `ffe`
   member causes a reject, in the same field line or in another one. RFC 8941
   keeps the last value of a duplicate key, so the SDK must use a parser that
   reports duplicate dictionary keys and duplicate parameter keys.
8. **Chain.** The rules in "Chain and certificate rules" apply to the leaf and
   the intermediates, under the pinned root.
9. **Time.** `created <= now + 30`, `now < expires`, `created < expires`,
   `expires - created <= 300`, and the certificate windows in "Chain and
   certificate rules".
10. **Client state.** The SDK keeps a high-water mark of `created` and the leaf
    floor (`x-datadog-feature-flags-minimum-leaf-not-before`), as the
    custom-transcript design did with `issued-at`. The stale-age rule below also applies.
11. **Signature.** Verify `ecdsa-p256-sha256` over the signature base with the leaf
    key. A signature that is not 64 bytes causes a reject. The signature must be
    low-s: `s <= n / 2`, where `n` is the P-256 group order. A high-s signature
    causes a reject (`signature-high-s`), also when it is otherwise valid. This is
    a change from the custom-transcript design, which accepts high-s.
12. **Body.** The SDK parses the same bytes that it hashed, and only after all
    checks pass.

### Stale age (client state)

This rule applies to an SDK in `required` mode.

- After the proof of the last verified response expires (`now >= expires`), the
  SDK continues to serve the flags of that response for at most `maxStaleAge`.
- `maxStaleAge` is a customer setting. The default is 8 hours.
- When `now >= expires + maxStaleAge`, the SDK serves the default values. It
  continues to do this until a new verified response arrives.
- `expireVerifiedFlags: true` means a `maxStaleAge` of 0. The SDK serves the
  default values as soon as the proof expires.
- A response that fails verification never resets the stale age. Only a new
  verified response does.

## Chain and certificate rules

These rules came from the custom-transcript design and do not change. The rule codes
are in `README.md`.

- `x-datadog-feature-flags-signing-chain` holds 1 to 3 intermediate certificates.
  Each entry is canonical standard base64 DER of at most 4096 bytes. A `,` without
  spaces separates the entries. Index 0 issued the leaf. Index `i + 1` issued
  index `i`. The pinned root issued the last entry.
- `x-datadog-feature-flags-signing-certificate` is the leaf, canonical standard
  base64 DER of at most 4096 bytes.
- Each issuer signature in the chain verifies with the key of the next
  certificate. Each issuer name equals the subject of the next certificate.
- When both are present, the authority key identifier of a certificate equals the
  subject key identifier of its issuer. A present SKI or AKI is not empty.
- Each certificate lies inside the validity of its issuer.
- DER is strict. A nonminimal encoding, for example of an INTEGER, causes a reject.
- A certificate has each extension at most once. Name constraints, policy
  mappings, policy constraints and inhibitAnyPolicy cause a reject, also when
  they are noncritical. An unknown critical extension causes a reject.
- **Leaf:** critical basicConstraints with cA FALSE and no path length. Critical
  keyUsage with digitalSignature only. The extended key usage (EKU) contains the
  FFE assignment-signing EKU and does not contain anyExtendedKeyUsage
  (`2.5.29.37.0`). Other EKU OIDs are allowed. `not_after - not_before <= 432300`
  (120 hours and 5 minutes).
- **Intermediate `i`:** critical basicConstraints with cA TRUE and a path length of
  at least `i`. Critical keyUsage with keyCertSign and cRLSign. The EKU is absent,
  or contains the FFE EKU or anyExtendedKeyUsage.
- **Pinned root:** if it has an EKU, the EKU contains the FFE EKU or
  anyExtendedKeyUsage. If it has a path length, the path length is at least the
  number of intermediates.
- **Time:** for the leaf, each intermediate and the pinned root:
  `not_before <= now < not_after`, `not_before <= created` and
  `expires <= not_after`.
- The signer credential has `intermediates_der_base64`, an array of 1 to 3
  strings. Index 0 issued the leaf. A credential with the removed
  `intermediate_der_base64` field fails to parse, and the signer does not sign.

The FFE EKU in the fixtures is the placeholder `1.3.6.1.4.1.99999.1.1`. This arc
does not belong to Datadog. Datadog must assign the production OID before release.
Then change `FFE_EKU` in `response-signing/v1_certificates.py` and
`ci/response_signing_certificates.py`, and regenerate the `chain/` credentials and
the corpus.

## Signer rules

The edge refuses to sign, and returns the response unsigned, when any of these is
true:

- `Content-Digest` is missing, malformed, or does not match the request body.
- `Accept-Signature` breaks a rule in the "Request" section.
- A request header that rule 3 needs has more than one field line, or a value that
  rule 5 rejects.

When the edge signs, it emits a low-s signature (`s <= n / 2`) and canonical Byte
Sequences.

### Skip reason

When a request shows v1 intent but the edge returns no proof, the edge adds this
response header:

```
x-datadog-feature-flags-signing-skipped: <reason>
```

| Reason | When |
| --- | --- |
| `request_digest_missing` | The request has no `Content-Digest`. |
| `request_digest_mismatch` | Any other `Content-Digest` failure: a malformed value, a parameter, a non-canonical Byte Sequence, more than one field line, or a digest that does not match the body. |
| `invalid_request` | `Accept-Signature` has the v1 `tag` but breaks a "Request" rule, or a request header that rule 3 needs breaks rule 5 or is absent. |
| `signing_unavailable` | The edge cannot sign: its credential or key fails a check. |

- A request that shows no v1 intent gets no skip header.
- The header is informative only. It is for logs and support.
- The SDK never trusts it. The SDK does not cover it, does not act on it, and
  does not change its decision because of it. A `required` SDK rejects an
  unsigned response with `missing-proof`, with or without this header.

When a request breaks more than one rule, any refusal code is valid. Each corpus
signer case breaks exactly one rule.

## Signature base

The base follows RFC 9421 section 2.5. Example for a POST with no query:

```
"@status": 200
"content-type": application/json
"x-datadog-feature-flags-content-digest": sha-256=:X48E9qOokqqrvdts8nOJRJN3OWDUoyWxBf7kbu9DBPE=:
"x-datadog-feature-flags-signing-certificate": MIIB...
"x-datadog-feature-flags-signing-chain": MIIB...,MIIB...
"@method";req: POST
"@authority";req: preview.ff-cdn.datad0g.com
"@path";req: /precompute-assignments
"@query";req: ?
"content-digest";req: sha-256=:...:
"dd-client-token";req: pub...
"@signature-params": ("@status" "content-type" ...);created=...;expires=...;nonce="...";keyid="...";alg="ecdsa-p256-sha256";tag="datadog.feature-flags.precomputed-assignments.v1"
```

- `@authority` is lowercase. An IPv6 host is in brackets. A port is present only
  when it is not the default for the scheme. This is the custom-transcript design rule.
- `@path` keeps the request escaping. `@query` is `?` plus the raw query, and `?`
  alone when the query is empty or absent (RFC 9421 section 2.2.7). This differs
  from the custom-transcript design, which signs `lp("")` when the URL has no `?`.
- Header values are trimmed of leading and trailing whitespace (RFC 9421 section 2.1).
- The `@signature-params` line is the parsed `ffe` member serialized again
  (RFC 8941 section 4.1). It is not a copy of the raw `Signature-Input` bytes. So
  extra whitespace that RFC 8941 allows does not change the base.
- The SDK must not log the signature base, because it contains the client token
  and `authorization` in clear text.

## CORS

A browser on another origin can send and read these headers only when the edge
lists them. The edge sends these lists in its CORS responses.

`Access-Control-Allow-Headers`:

- `Accept-Signature`
- `Content-Digest`
- The request headers of the rule 2 allowed set that are not CORS-safelisted:
  `dd-client-token`, `authorization`, `content-type`, `dd-application-id`,
  `dd-assignment-token`, `dd-service`, `x-rkyv`, `x-dd-feature-flags-capabilities`.

`Access-Control-Expose-Headers`:

- `Signature`
- `Signature-Input`
- `x-datadog-feature-flags-content-digest`
- `x-datadog-feature-flags-signing-certificate`
- `x-datadog-feature-flags-signing-chain`
- `x-datadog-feature-flags-minimum-leaf-not-before`
- `x-datadog-feature-flags-signing-skipped`
- `DD-Flag-Selection-Ignored`

The edge drops the header names of the custom-transcript design from both lists:
`x-datadog-feature-flags-signature-version`, `x-datadog-feature-flags-request-nonce`,
`x-datadog-feature-flags-signature`, `x-datadog-feature-flags-issued-at`,
`x-datadog-feature-flags-expires-at`, `x-datadog-feature-flags-certificate-id`,
`x-datadog-feature-flags-signed-headers`, `x-datadog-feature-flags-signed-response-headers`
and `x-datadog-feature-flags-signing-intermediate`.

## Unbound staging headers

These request headers are staging-only. The signature does not cover them, and
they are not in the rule 2 allowed set. They do not change the response content.

- `test-drive-*` (every header with this prefix)
- `X-Use-Cache` (a cache bypass)
- `X-rkyv-origin`
- `X-stream`

This list is provisional. A decision on these headers is open. `x-rkyv` is a
different header: it is in the allowed set, and rule 3 binds it.

## Threat coverage

The rows refer to the black-box red-team report of 2026-11-21.

| Attack | Blocked by |
| --- | --- |
| Body tampering (1a to 1c) | `x-datadog-feature-flags-content-digest` and rule 12 |
| Replay to another nonce (2a) | rule 6 (`nonce`) |
| Replay to another subject, env or token (2b to 2d) | `content-digest;req`, `dd-client-token;req`, the edge request-digest check |
| Replay to another app or host (2e) | `@authority;req`, `dd-application-id;req` with rule 3 |
| Old response (2f) | rule 9 |
| Strip proof or downgrade (3a, 3b) | `required` mode rejects a response without label `ffe` |
| Attacker chain or leaf (4a to 4e) | rule 8, and the chain headers are covered |
| Proof header tricks (5a) | rules 5 and 7 |
| Unbound request headers (5e, D2) | rule 3 |
| Unsigned response header (5f) | rule 4 |
| Signature from another product or version | rule 6 (`tag`, `alg`) |

Not changed by v1: local device control (9), the leaf lifetime and revocation
(D1), and the edge signing data that it got from a stale cache (D4).

## Open questions

- Is a Datadog header for the response digest acceptable, or must signed responses use `Content-Encoding: identity` so the standard `Content-Digest` works?
- Must the edge bind the staging headers in "Unbound staging headers", or reject them in production?
- Do we keep a request capability in `x-dd-feature-flags-capabilities` for edge routing, or is `Accept-Signature` enough?
