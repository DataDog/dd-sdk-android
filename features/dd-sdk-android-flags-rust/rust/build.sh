#!/usr/bin/env bash
#
# Unless explicitly stated otherwise all files in this repository are licensed under the Apache License Version 2.0.
# This product includes software developed at Datadog (https://www.datadoghq.com/).
# Copyright 2016-Present Datadog, Inc.
#
# Builds the vendored JNI libraries of the libdd-rc option A verify core from the pinned commit.
#
#   build.sh            Build arm64-v8a and x86_64, then compare them with SHA256SUMS. Changes nothing on a mismatch.
#   build.sh --update   Build, copy the libraries into src/main/jniLibs and write SHA256SUMS.
#   build.sh --host     Build the macOS host library for the JVM unit tests, into build/rust-host. Prints the folder
#                       for -Pdd.flags.rustHostLibraryDir.
#
# Needs: git, rustup with the pinned toolchain and the two Android targets, and the pinned NDK. The script downloads
# nothing except the libdd-rc commit and the crates that rust/Cargo.lock pins. The libdd-rc workspace has no lock file,
# so this module keeps one and copies it into the checkout.

set -euo pipefail

LIBDD_RC_REPOSITORY="git@github.com:DataDog/libdd-rc.git"
LIBDD_RC_COMMIT="fb5bacc51d587dc7fb0438d4c9383103679e3684"
WORKSPACE_DIR="lib/rc-x509-thin/webpki-ffi"
PACKAGE="ddrc-webpki-jni"
PROFILE="release-small"
LIBRARY="ddrc_webpki_jni"
RUST_TOOLCHAIN="1.97.1"
NDK_VERSION="28.0.13004108"
ANDROID_API="23"
ABIS=("arm64-v8a:aarch64-linux-android" "x86_64:x86_64-linux-android")

MODULE_DIR="$(cd "$(dirname "$0")/.." && pwd)"
WORK_DIR="${MODULE_DIR}/build/rust"
SOURCE_DIR="${WORK_DIR}/libdd-rc"
OUT_DIR="${WORK_DIR}/out"
SUMS="${MODULE_DIR}/rust/SHA256SUMS"

mode="${1:-check}"
case "$mode" in
    check | --update | --host) ;;
    *) echo "Usage: $0 [--update | --host]" >&2; exit 2 ;;
esac

if [ "$LIBDD_RC_COMMIT" = "PENDING" ]; then
    echo "LIBDD_RC_COMMIT is not pinned yet." >&2
    exit 1
fi

# The exact commit, detached. A fetch by SHA does not depend on a branch that can move.
if [ ! -d "${SOURCE_DIR}/.git" ]; then
    git init -q "$SOURCE_DIR"
    git -C "$SOURCE_DIR" remote add origin "$LIBDD_RC_REPOSITORY"
fi
git -C "$SOURCE_DIR" fetch -q --depth 1 origin "$LIBDD_RC_COMMIT"
git -C "$SOURCE_DIR" checkout -q --detach "$LIBDD_RC_COMMIT"
test "$(git -C "$SOURCE_DIR" rev-parse HEAD)" = "$LIBDD_RC_COMMIT"
cp "${MODULE_DIR}/rust/Cargo.lock" "${SOURCE_DIR}/${WORKSPACE_DIR}/Cargo.lock"

# The same paths in every build, so the output does not depend on the checkout location.
export RUSTFLAGS="--remap-path-prefix=${SOURCE_DIR}=/libdd-rc --remap-path-prefix=${HOME}/.cargo=/cargo"
export CARGO_TARGET_DIR="${WORK_DIR}/target"
CARGO=(cargo "+${RUST_TOOLCHAIN}" build --locked --profile "$PROFILE" -p "$PACKAGE"
    --manifest-path "${SOURCE_DIR}/${WORKSPACE_DIR}/Cargo.toml")

if [ "$mode" = "--host" ]; then
    "${CARGO[@]}"
    mkdir -p "${MODULE_DIR}/build/rust-host"
    cp "${CARGO_TARGET_DIR}/${PROFILE}/lib${LIBRARY}.dylib" "${MODULE_DIR}/build/rust-host/"
    echo "${MODULE_DIR}/build/rust-host"
    exit 0
fi

ndk="${ANDROID_HOME:-${HOME}/Library/Android/sdk}/ndk/${NDK_VERSION}"
bin="$(echo "${ndk}"/toolchains/llvm/prebuilt/*/bin)"
test -x "${bin}/clang" || { echo "NDK ${NDK_VERSION} is not installed at ${ndk}" >&2; exit 1; }

rm -rf "$OUT_DIR"
for entry in "${ABIS[@]}"; do
    abi="${entry%%:*}"
    target="${entry##*:}"
    linker_variable="CARGO_TARGET_$(echo "$target" | tr '[:lower:]-' '[:upper:]_')_LINKER"
    env "${linker_variable}=${bin}/${target}${ANDROID_API}-clang" "${CARGO[@]}" --target "$target"
    mkdir -p "${OUT_DIR}/${abi}"
    cp "${CARGO_TARGET_DIR}/${target}/${PROFILE}/lib${LIBRARY}.so" "${OUT_DIR}/${abi}/"
done

(cd "$OUT_DIR" && shasum -a 256 */*.so) > "${WORK_DIR}/SHA256SUMS"
if [ "$mode" = "--update" ]; then
    for entry in "${ABIS[@]}"; do
        abi="${entry%%:*}"
        mkdir -p "${MODULE_DIR}/src/main/jniLibs/${abi}"
        cp "${OUT_DIR}/${abi}/lib${LIBRARY}.so" "${MODULE_DIR}/src/main/jniLibs/${abi}/"
    done
    cp "${WORK_DIR}/SHA256SUMS" "$SUMS"
fi
diff "$SUMS" "${WORK_DIR}/SHA256SUMS"
(cd "${MODULE_DIR}/src/main/jniLibs" && shasum -a 256 -c "$SUMS")
echo "The libraries match libdd-rc ${LIBDD_RC_COMMIT}."
