#!/usr/bin/env bash
# Build libddrcverify.so for the four Android ABIs.
#
# Usage: ./build-android.sh <variant> [abi...]
#
# Variants:
#   fips            default features (aws-lc-rs FIPS), release profile
#   fips-small      FIPS, release-small profile
#   nonfips         non-fips feature, release profile
#   nonfips-small   non-fips feature, release-small profile
#   ring-small      patched libdd-rc on ring (see patches/), release-small
#   ring-min        ring-small on nightly: build-std, panic=immediate-abort,
#                   no unwind tables (the smallest build found)
#
# Output: ../build/jniLibs/<variant>/<abi>/*.so (stripped), which the
# Gradle module packages with -PrustVariant=<variant>.
set -euo pipefail

cd "$(dirname "$0")"
VARIANT=${1:?variant}
shift || true
ABIS=("$@")
[ ${#ABIS[@]} -eq 0 ] && ABIS=(arm64-v8a armeabi-v7a x86_64 x86)

SDK=${ANDROID_HOME:-$HOME/Library/Android/sdk}
export ANDROID_NDK_HOME=${ANDROID_NDK_HOME:-$SDK/ndk/28.2.13676358}
export ANDROID_NDK_ROOT=$ANDROID_NDK_HOME
# aws-lc-fips-sys needs cmake. Use the one from the Android SDK.
if ! command -v cmake >/dev/null; then
	export PATH="$(ls -d "$SDK"/cmake/* | tail -1)/bin:$PATH"
fi
STRIP="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-strip"
API=23

MANIFEST=Cargo.toml
case $VARIANT in
fips) FEATURES=(); PROFILE=release ;;
fips-small) FEATURES=(); PROFILE=release-small ;;
nonfips) FEATURES=(--no-default-features --features non-fips); PROFILE=release ;;
nonfips-small) FEATURES=(--no-default-features --features non-fips); PROFILE=release-small ;;
ring-small) FEATURES=(--no-default-features --features ring); PROFILE=release-small; MANIFEST=ring/Cargo.toml; [ -d libdd-rc-ring ] || ring/setup.sh ;;
ring-min)
	FEATURES=(-Zbuild-std=std,panic_abort); PROFILE=release-small; MANIFEST=ring/Cargo.toml
	[ -d libdd-rc-ring ] || ring/setup.sh
	export RUSTUP_TOOLCHAIN=nightly-2026-07-26
	export RUSTFLAGS="-Zunstable-options -Cpanic=immediate-abort -Cforce-unwind-tables=no"
	;;
*) echo "unknown variant $VARIANT" >&2; exit 2 ;;
esac

TARGET_DIR=target-$VARIANT
OUT=../build/jniLibs/$VARIANT
rm -rf "$OUT"

triple() {
	case $1 in
	arm64-v8a) echo aarch64-linux-android ;;
	armeabi-v7a) echo armv7-linux-androideabi ;;
	x86_64) echo x86_64-linux-android ;;
	x86) echo i686-linux-android ;;
	esac
}

for abi in "${ABIS[@]}"; do
	cargo ndk -t "$abi" -P $API build --manifest-path "$MANIFEST" --profile "$PROFILE" \
		--target-dir "$TARGET_DIR" "${FEATURES[@]}" --lib
	dir=$TARGET_DIR/$(triple "$abi")/$PROFILE
	mkdir -p "$OUT/$abi"
	cp "$dir/libddrcverify.so" "$OUT/$abi/"
	# The FIPS module is a separate shared library (BUILD_SHARED_LIBS=1).
	find "$dir/build" -path '*aws-lc-fips-sys*/artifacts/*.so' -exec cp {} "$OUT/$abi/" \; 2>/dev/null || true
	"$STRIP" --strip-unneeded "$OUT/$abi"/*.so
done
ls -l "$OUT"/*/
