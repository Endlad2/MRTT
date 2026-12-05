#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Builds go_client for one Android ABI and installs it as a jniLibs library.
#
# Usage: scripts/build-go-lib.sh [arm64-v8a|armeabi-v7a|x86_64]
# Env:
#   OUTPUT_NAME  library file name (default libclient.so, the name the Android
#                app loads; parent apps such as LaLune ship libmrtt.so)
#   OUT_DIR      destination directory (default app/src/main/jniLibs/<abi>)
#   ANDROID_NATIVE_API_LEVEL, ANDROID_NDK_HOME/ANDROID_NDK_ROOT, TARGET_ABIS
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/ndk.sh
source "$ROOT_DIR/scripts/ndk.sh"

GO_DIR="$ROOT_DIR/go_client"
ABI="${1:-arm64-v8a}"
API_LEVEL="${ANDROID_NATIVE_API_LEVEL:-21}"
OUTPUT_NAME="${OUTPUT_NAME:-libclient.so}"

HOST_TAG="$(mrtt_host_tag)" || { echo "Unsupported Android build host" >&2; exit 1; }
GOARCH="$(mrtt_abi_goarch "$ABI")" || { echo "Unsupported ABI: $ABI" >&2; exit 1; }
CLANG_PREFIX="$(mrtt_abi_clang_prefix "$ABI")" || { echo "Unsupported ABI: $ABI" >&2; exit 1; }
GOARM="$(mrtt_abi_goarm "$ABI")"

NDK_DIR="$(mrtt_ndk_dir "$ROOT_DIR")"
if [[ -z "$NDK_DIR" ]]; then
  echo "NDK not found. Set ANDROID_NDK_HOME or install NDK via Android Studio." >&2
  exit 1
fi

TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
CLANG="$(mrtt_ndk_clang "$NDK_DIR" "$HOST_TAG")"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/app/src/main/jniLibs/$ABI}"
mkdir -p "$OUT_DIR"

if [[ "$HOST_TAG" == windows-x86_64 ]]; then
  OUT_DIR="$(cygpath -m "$OUT_DIR")"
fi

if [[ ! -x "$CLANG" ]]; then
  echo "Compiler not found: $CLANG" >&2
  exit 1
fi

echo "Building $ABI -> $OUT_DIR/$OUTPUT_NAME"
(
  cd "$GO_DIR"
  MSYS2_ARG_CONV_EXCL='*' GOOS=android GOARCH="$GOARCH" GOARM="$GOARM" CGO_ENABLED=1 \
    CC="'$CLANG' --target=${CLANG_PREFIX}${API_LEVEL}" \
    go build -mod=readonly -trimpath -ldflags=-checklinkname=0 -o "$OUT_DIR/$OUTPUT_NAME" .
)

echo "Done: $OUT_DIR/$OUTPUT_NAME"
