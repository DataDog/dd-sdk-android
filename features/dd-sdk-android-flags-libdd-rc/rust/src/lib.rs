//! Verify-only JNI bindings for libdd-rc (`rc-x509-trust`).
//!
//! The Java side is `com.datadog.android.flags.libddrc.NativeBridge`. This file uses raw
//! `jni-sys` calls instead of the `jni` crate to keep the binary small.
//!
//! Handle model: `nativeCreate` returns a `Box<Verifier>` pointer as a
//! `jlong`. The Kotlin class owns the handle and calls `nativeDestroy`
//! exactly once.

#![allow(unsafe_code, clippy::missing_safety_doc)]

pub mod envelope;
pub mod verifier;

use std::{
    ffi::{CStr, c_char},
    panic::{AssertUnwindSafe, catch_unwind},
    ptr,
};

use jni_sys::{
    JNIEnv, jbyteArray, jclass, jint, jlong, jobjectArray, jsize, jstring,
};

use verifier::{Outcome, Verifier};

macro_rules! jni {
    ($env:expr, $f:ident $(, $a:expr)*) => {
        ((**$env).$f.unwrap())($env $(, $a)*)
    };
}

unsafe fn throw_iae(env: *mut JNIEnv, msg: &str) {
    let class = unsafe { jni!(env, FindClass, c"java/lang/IllegalArgumentException".as_ptr()) };
    if class.is_null() {
        return;
    }
    let c = cstring_lossy(msg);
    unsafe { jni!(env, ThrowNew, class, c.as_ptr() as *const c_char) };
}

/// NUL-terminated bytes for `NewStringUTF` / `ThrowNew`. Modified UTF-8 has
/// no NUL and no 4-byte sequences, so replace those characters.
fn cstring_lossy(s: &str) -> Vec<u8> {
    let mut out: Vec<u8> = s
        .chars()
        .map(|c| if c == '\0' || c > '\u{FFFF}' { '?' } else { c })
        .collect::<String>()
        .into_bytes();
    out.push(0);
    out
}

unsafe fn byte_array(env: *mut JNIEnv, arr: jbyteArray) -> Option<Vec<u8>> {
    if arr.is_null() {
        return None;
    }
    let len = unsafe { jni!(env, GetArrayLength, arr) };
    let mut buf = vec![0u8; len as usize];
    unsafe { jni!(env, GetByteArrayRegion, arr, 0, len, buf.as_mut_ptr().cast()) };
    Some(buf)
}

unsafe fn byte_arrays(env: *mut JNIEnv, arr: jobjectArray) -> Option<Vec<Vec<u8>>> {
    if arr.is_null() {
        return None;
    }
    let len: jsize = unsafe { jni!(env, GetArrayLength, arr) };
    let mut out = Vec::with_capacity(len as usize);
    for i in 0..len {
        let elem = unsafe { jni!(env, GetObjectArrayElement, arr, i) };
        let bytes = unsafe { byte_array(env, elem) };
        unsafe { jni!(env, DeleteLocalRef, elem) };
        out.push(bytes?);
    }
    Some(out)
}

unsafe fn string(env: *mut JNIEnv, s: jstring) -> Option<String> {
    if s.is_null() {
        return None;
    }
    let chars = unsafe { jni!(env, GetStringUTFChars, s, ptr::null_mut()) };
    if chars.is_null() {
        return None;
    }
    let out = unsafe { CStr::from_ptr(chars) }.to_string_lossy().into_owned();
    unsafe { jni!(env, ReleaseStringUTFChars, s, chars) };
    Some(out)
}

/// `static native long nativeCreate(byte[][] roots, String endpointHostname)`
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_datadog_android_flags_libddrc_NativeBridge_nativeCreate(
    env: *mut JNIEnv,
    _class: jclass,
    roots: jobjectArray,
    hostname: jstring,
) -> jlong {
    let res = catch_unwind(AssertUnwindSafe(|| -> Result<Verifier, String> {
        let roots = unsafe { byte_arrays(env, roots) }.ok_or("roots is null")?;
        let host = unsafe { string(env, hostname) }.ok_or("endpointHostname is null")?;
        Verifier::new(roots, &host)
    }));
    match res {
        Ok(Ok(v)) => Box::into_raw(Box::new(v)) as jlong,
        Ok(Err(msg)) => {
            unsafe { throw_iae(env, &msg) };
            0
        }
        Err(_) => {
            unsafe { throw_iae(env, "panic in nativeCreate") };
            0
        }
    }
}

/// `static native int nativeAddCertificates(long handle, byte[][] certs)`
///
/// Returns the number of certificates that did not parse.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_datadog_android_flags_libddrc_NativeBridge_nativeAddCertificates(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    certs: jobjectArray,
) -> jint {
    let v = unsafe { &*(handle as *const Verifier) };
    let Some(certs) = (unsafe { byte_arrays(env, certs) }) else {
        unsafe { throw_iae(env, "certs is null") };
        return 0;
    };
    catch_unwind(AssertUnwindSafe(|| v.add_certificates(certs) as jint)).unwrap_or(-1)
}

/// `static native String nativeVerify(long handle, byte[] payload, byte[] sig)`
///
/// Returns `null` when the payload is accepted, or `"<kind>\n<message>"`.
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_datadog_android_flags_libddrc_NativeBridge_nativeVerify(
    env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
    payload: jbyteArray,
    signature: jbyteArray,
) -> jstring {
    let v = unsafe { &*(handle as *const Verifier) };
    let (Some(payload), Some(signature)) =
        (unsafe { byte_array(env, payload) }, unsafe { byte_array(env, signature) })
    else {
        unsafe { throw_iae(env, "payload and detachedSignature must not be null") };
        return ptr::null_mut();
    };
    let outcome = catch_unwind(AssertUnwindSafe(|| v.verify(&payload, &signature)))
        .unwrap_or_else(|_| Outcome::Rejected { kind: "Internal".into(), message: "panic".into() });
    match outcome {
        Outcome::Accepted => ptr::null_mut(),
        Outcome::Rejected { kind, message } => {
            let c = cstring_lossy(&format!("{kind}\n{message}"));
            unsafe { jni!(env, NewStringUTF, c.as_ptr() as *const c_char) }
        }
    }
}

/// `static native void nativeDestroy(long handle)`
#[unsafe(no_mangle)]
pub unsafe extern "system" fn Java_com_datadog_android_flags_libddrc_NativeBridge_nativeDestroy(
    _env: *mut JNIEnv,
    _class: jclass,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Verifier) });
    }
}
