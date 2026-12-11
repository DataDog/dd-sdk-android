//! Host-side check: every case in `fixtures/vectors.json` goes through the
//! same `Verifier` core that the JNI layer calls. It uses the protobuf
//! envelope (`detached_signature_proto_b64`), as the Android API does.

use std::{fs, path::PathBuf};

use base64::{Engine, engine::general_purpose::STANDARD as B64};
use ddrcverify::verifier::{Outcome, Verifier};
use serde_json::Value;

#[test]
fn all_vectors_match_libdd_rc() {
    // The first ancestor of the manifest dir that holds `fixtures/`.
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR"))
        .ancestors()
        .map(|a| a.join("fixtures"))
        .find(|f| f.join("vectors.json").is_file())
        .expect("fixtures/vectors.json not found");
    let v: Value = serde_json::from_slice(&fs::read(dir.join("vectors.json")).unwrap()).unwrap();
    let roots: Vec<Vec<u8>> = v["trusted_roots"]
        .as_array()
        .unwrap()
        .iter()
        .map(|f| fs::read(dir.join(f.as_str().unwrap())).unwrap())
        .collect();

    let mut failures = vec![];
    let cases = v["cases"].as_array().unwrap();
    for case in cases {
        let name = case["name"].as_str().unwrap();
        let verifier = Verifier::new(roots.clone(), case["endpoint_hostname"].as_str().unwrap()).unwrap();
        let certs = case["certs"]
            .as_array()
            .unwrap()
            .iter()
            .map(|f| fs::read(dir.join(f.as_str().unwrap())).unwrap())
            .collect();
        assert_eq!(verifier.add_certificates(certs), 0, "{name}: cert parse");

        let env = B64.decode(case["envelope"]["detached_signature_proto_b64"].as_str().unwrap()).unwrap();
        let payload = fs::read(dir.join(case["payload_file"].as_str().unwrap())).unwrap();

        let got = match verifier.verify(&payload, &env) {
            Outcome::Accepted => None,
            Outcome::Rejected { kind, .. } => Some(kind),
        };
        let want = case["libdd_rc_error"].as_str().map(str::to_string);
        println!("{} {name}: want={want:?} got={got:?}", if got == want { "PASS" } else { "FAIL" });
        if got != want {
            failures.push(name.to_string());
        }
    }
    println!("{} passed, {} failed", cases.len() - failures.len(), failures.len());
    assert!(failures.is_empty(), "mismatches: {failures:?}");
}
