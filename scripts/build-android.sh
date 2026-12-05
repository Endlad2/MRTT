#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Builds the MRTT Go client as libmrtt.so for one Android ABI into
# dist/android/<abi>/libmrtt.so, ready for a parent app's jniLibs.
#
# Usage: scripts/build-android.sh <aarch64-linux-android|armv7-linux-androideabi|x86_64-linux-android>
# Env: ANDROID_NDK_HOME / ANDROID_NDK_ROOT / local.properties (sdk.dir),
#      ANDROID_NATIVE_API_LEVEL (default 21), DIST_DIR (default dist).
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/ndk.sh
source "$ROOT_DIR/scripts/ndk.sh"

TRIPLE="${1:-aarch64-linux-android}"
ABI="$(mrtt_triple_to_abi "$TRIPLE")" || {
  echo "Unsupported Android target: $TRIPLE" >&2
  echo "Use aarch64-linux-android, armv7-linux-androideabi or x86_64-linux-android" >&2
  exit 1
}

DIST_DIR="${DIST_DIR:-$ROOT_DIR/dist}"
OUT_DIR="$DIST_DIR/android/$ABI"

OUTPUT_NAME=libmrtt.so OUT_DIR="$OUT_DIR" "$ROOT_DIR/scripts/build-go-lib.sh" "$ABI"

echo "Android $ABI ($TRIPLE): $OUT_DIR/libmrtt.so"
