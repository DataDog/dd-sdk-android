Add an internal verifier for signed flag responses to features/dd-sdk-android-flags. The Datadog flags edge signs each precomputed-assignments response with an RFC 9421 HTTP Message Signature. The verifier gets the response status, the headers, the body and the expected public key. It must:
- parse the Signature-Input and Signature headers (RFC 8941 structured fields);
- check that the covered components include @status and content-digest;
- check that keyid equals the lowercase hex SHA-256 of the expected public key;
- check created and expires, with 60 s of clock skew;
- check Content-Digest (RFC 9530, sha-256) against the body;
- build the signature base and verify the signature.
Return a result that says if the response is valid and, if not, why. There is no caller yet: a later PR connects it to the flags fetch. Add unit tests.

Decisions already made (do not ask about these):
- Algorithm: ecdsa-p256-sha256 (RFC 9421 section 3.3.4). Verify with java.security.Signature("SHA256withECDSA"), which every supported API level has. The signature in the header is raw r||s (64 bytes); convert it to DER before verifying.
- The caller passes the expected key as a java.security.PublicKey. keyid is the lowercase hex SHA-256 of key.encoded (the SPKI DER bytes).
- Accept only the label sig1. created and expires are both required. The 60 s skew applies in both directions. No other maximum age.
- Tests generate their own key pairs with KeyPairGenerator and sign test responses in the test code.
