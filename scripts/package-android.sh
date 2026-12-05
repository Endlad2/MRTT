#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Builds the MRTT Go client (libmrtt.so) and the MDTT DNS tunnel client
# (libmdtt.so) for every Android ABI and packs them for a parent app:
#
#   dist/mrtt-android-multiabi.zip
#     jniLibs/arm64-v8a/libmrtt.so
#     jniLibs/arm64-v8a/libmdtt.so
#     jniLibs/armeabi-v7a/libmrtt.so
#     jniLibs/armeabi-v7a/libmdtt.so
#     jniLibs/x86_64/libmrtt.so
#     jniLibs/x86_64/libmdtt.so
#     LATEST                       (git rev-parse HEAD)
#
# The parent app unpacks jniLibs/ into its own module and passes the absolute
# path of libmdtt.so as MRTT_DNS_TUNNEL_BIN to the client (see
# go_client/dns_binding.go). MDTT is a static Linux binary, so it needs no NDK
# and is built the same way as in scripts/build-mdtt.sh.
#
# Usage: scripts/package-android.sh [aarch64-linux-android ...]
# Env: DIST_DIR (default dist), ANDROID_NATIVE_API_LEVEL, ANDROID_NDK_HOME.
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# shellcheck source=scripts/ndk.sh
source "$ROOT_DIR/scripts/ndk.sh"

DIST_DIR="${DIST_DIR:-$ROOT_DIR/dist}"
ZIP_PATH="$DIST_DIR/mrtt-android-multiabi.zip"
STAGE_DIR="$DIST_DIR/android-stage"
MDTT_DIR="$ROOT_DIR/mdtt"

TARGETS=("$@")
if [[ ${#TARGETS[@]} -eq 0 ]]; then
  TARGETS=(aarch64-linux-android armv7-linux-androideabi x86_64-linux-android)
fi

mkdir -p "$DIST_DIR"
rm -rf "$STAGE_DIR"
mkdir -p "$STAGE_DIR/jniLibs"

# ── 1. MRTT client, one libmrtt.so per ABI (needs the NDK) ──
for triple in "${TARGETS[@]}"; do
  DIST_DIR="$DIST_DIR" "$ROOT_DIR/scripts/build-android.sh" "$triple"
done

# ── 2. MDTT DNS tunnel client, one libmdtt.so per ABI (no NDK needed) ──
for triple in "${TARGETS[@]}"; do
  abi="$(mrtt_triple_to_abi "$triple")" || { echo "Unsupported Android target: $triple" >&2; exit 1; }
  goarch="$(mrtt_abi_goarch "$abi")"
  goarm="$(mrtt_abi_goarm "$abi")"
  out="$DIST_DIR/android/$abi/libmdtt.so"
  echo "Building MDTT client for $abi -> $out"
  (
    cd "$MDTT_DIR"
    GOOS=linux GOARCH="$goarch" GOARM="$goarm" CGO_ENABLED=0 \
      go build -mod=readonly -trimpath -ldflags="-s -w" -o "$out" ./cmd/client
  )
done

# ── 3. Stage the tree the parent app expects ──
for triple in "${TARGETS[@]}"; do
  abi="$(mrtt_triple_to_abi "$triple")"
  mkdir -p "$STAGE_DIR/jniLibs/$abi"
  cp "$DIST_DIR/android/$abi/libmrtt.so" "$STAGE_DIR/jniLibs/$abi/libmrtt.so"
  cp "$DIST_DIR/android/$abi/libmdtt.so" "$STAGE_DIR/jniLibs/$abi/libmdtt.so"
done

REVISION="$(git -C "$ROOT_DIR" rev-parse HEAD 2>/dev/null || echo unknown)"
printf '%s\n' "$REVISION" > "$STAGE_DIR/LATEST"

# ── 4. Zip it ──
rm -f "$ZIP_PATH"
if command -v zip >/dev/null 2>&1; then
  (cd "$STAGE_DIR" && zip -q -r -X "$ZIP_PATH" jniLibs LATEST)
else
  python3 - "$STAGE_DIR" "$ZIP_PATH" <<'PY'
import os, sys, zipfile
stage, out = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as zf:
    for root, _dirs, files in os.walk(stage):
        for name in sorted(files):
            path = os.path.join(root, name)
            zf.write(path, os.path.relpath(path, stage))
PY
fi

echo "Packed $ZIP_PATH (rev $REVISION)"
echo "Contents:"
if command -v unzip >/dev/null 2>&1; then
  unzip -l "$ZIP_PATH"
fi
