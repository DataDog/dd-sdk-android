//! Platform-neutral core: a thin layer over `rc_x509_trust::TrustStore`.
//!
//! The JNI layer in `lib.rs` only converts Java types to and from this API.

use rc_crypto::{Signature, certificate::Certificate};
use rc_x509_roots::RootCertificate;
use rc_x509_trust::{
    EndpointHostname,
    cert::UntrustedCert,
    trust_store::{MemoryCertCache, TrustStore, VerificationError},
};

use crate::envelope;

/// Approximate cache budget for untrusted certificates (1 MiB).
const CACHE_BYTES: u64 = 1 << 20;

/// Result of one [`Verifier::verify`] call.
#[derive(Debug, PartialEq, Eq)]
pub enum Outcome {
    Accepted,
    /// `kind` uses the libdd-rc error names from `fixtures/vectors.json`
    /// (`libdd_rc_error`), plus `MalformedEnvelope` for envelope bytes that
    /// do not decode.
    Rejected { kind: String, message: String },
}

impl Outcome {
    fn rejected(kind: impl Into<String>, message: impl Into<String>) -> Self {
        Self::Rejected { kind: kind.into(), message: message.into() }
    }
}

/// One trusted root, a cache of untrusted certificates, and one DC pin.
#[derive(Debug)]
pub struct Verifier {
    store: TrustStore<1, MemoryCertCache>,
    endpoint: EndpointHostname,
}

// The Kotlin wrapper calls `verify` from any thread.
const _: () = {
    const fn assert_send_sync<T: Send + Sync>() {}
    assert_send_sync::<Verifier>();
};

impl Verifier {
    /// `roots` must hold exactly one DER certificate. See the README for why.
    pub fn new(roots: Vec<Vec<u8>>, endpoint_hostname: &str) -> Result<Self, String> {
        let [root]: [Vec<u8>; 1] = roots
            .try_into()
            .map_err(|r: Vec<_>| format!("expected exactly 1 trusted root, got {}", r.len()))?;
        let root = Certificate::from_der(root).map_err(|e| format!("invalid root: {e}"))?;
        let endpoint = EndpointHostname::try_from(endpoint_hostname.to_string())
            .map_err(|e| e.to_string())?;
        Ok(Self {
            store: TrustStore::new(
                [RootCertificate::from_trusted_cert(root)],
                MemoryCertCache::new(CACHE_BYTES),
            ),
            endpoint,
        })
    }

    /// Add untrusted certificates. Returns how many did not parse.
    pub fn add_certificates(&self, ders: Vec<Vec<u8>>) -> usize {
        let total = ders.len();
        let parsed: Vec<_> = ders.into_iter().filter_map(|d| UntrustedCert::from_der(d).ok()).collect();
        let skipped = total - parsed.len();
        self.store.add(parsed.into_iter());
        skipped
    }

    /// Verify `payload` against a `DetachedSignature` envelope.
    pub fn verify(&self, payload: &[u8], envelope_bytes: &[u8]) -> Outcome {
        let env = match envelope::decode(envelope_bytes) {
            Ok(env) => env,
            Err(e) => return Outcome::rejected("MalformedEnvelope", e.0),
        };
        let cert_id = match env.cert_id.try_into() {
            Ok(id) => id,
            Err(e) => return Outcome::rejected("MalformedEnvelope", format!("cert_id: {e}")),
        };
        // `vector-check` maps a signature that is not DER to `Signature`.
        let signature = match Signature::try_from(env.signature) {
            Ok(s) => s,
            Err(e) => return Outcome::rejected("Signature", e.to_string()),
        };
        match self.store.verify(&cert_id, &signature, payload, &self.endpoint) {
            Ok(()) => Outcome::Accepted,
            Err(e) => Outcome::rejected(error_kind(&e), e.to_string()),
        }
    }
}

/// Same mapping as `tools/pki-gen/src/check.rs`.
fn error_kind(e: &VerificationError) -> String {
    match e {
        VerificationError::MissingLeafCert(_) => "MissingLeafCert".into(),
        VerificationError::ChainBuild(_) => "ChainBuild".into(),
        VerificationError::Signature(_) => "Signature".into(),
        VerificationError::ChainVerify { error, .. } => {
            let dbg = format!("{error:?}");
            let variant = dbg.split(|c: char| !c.is_alphanumeric()).next().unwrap_or("");
            format!("ChainVerify:{variant}")
        }
    }
}
