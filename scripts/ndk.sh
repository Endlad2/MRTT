#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Shared Android NDK detection and ABI mapping for the Go build scripts.
# Sourced by build-go-lib.sh, build-android.sh and package-android.sh; it only
# defines functions, so it is safe under `set -euo pipefail`.
#
# The NDK is looked up in the same order everywhere:
#   1. ANDROID_NDK_HOME, then ANDROID_NDK_ROOT
#   2. the newest NDK under the SDK from local.properties (sdk.dir=...)
#   3. the newest NDK under $ANDROID_SDK_ROOT
# The CI workflows set ANDROID_NDK_HOME, local builds usually rely on
# local.properties from Android Studio.

mrtt_host_tag() {
  case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) echo windows-x86_64 ;;
    Linux) echo linux-x86_64 ;;
    Darwin) echo darwin-x86_64 ;;
    *) return 1 ;;
  esac
}

# mrtt_ndk_dir <project-root>: print the NDK directory or nothing.
mrtt_ndk_dir() {
  local root="$1"
  local ndk="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"
  if [[ -z "$ndk" && -f "$root/local.properties" ]]; then
    local sdk
    sdk="$(grep -E '^sdk\.dir=' "$root/local.properties" | head -n1 | cut -d= -f2- || true)"
    if [[ -n "$sdk" ]]; then
      ndk="$(find "$sdk/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n1 || true)"
    fi
  fi
  if [[ -z "$ndk" && -n "${ANDROID_SDK_ROOT:-}" ]]; then
    ndk="$(find "$ANDROID_SDK_ROOT/ndk" -maxdepth 1 -mindepth 1 -type d 2>/dev/null | sort -V | tail -n1 || true)"
  fi
  [[ -n "$ndk" ]] && printf '%s\n' "$ndk"
  return 0
}

# mrtt_abi_goarch <abi>: Android ABI (jniLibs directory name) -> GOARCH.
mrtt_abi_goarch() {
  case "$1" in
    arm64-v8a) echo arm64 ;;
    armeabi-v7a) echo arm ;;
    x86_64) echo amd64 ;;
    *) return 1 ;;
  esac
}

# mrtt_abi_clang_prefix <abi>: Android ABI -> clang target triple prefix.
mrtt_abi_clang_prefix() {
  case "$1" in
    arm64-v8a) echo aarch64-linux-android ;;
    armeabi-v7a) echo armv7a-linux-androideabi ;;
    x86_64) echo x86_64-linux-android ;;
    *) return 1 ;;
  esac
}

# mrtt_abi_goarm <abi>: GOARM value (empty for non-ARM ABIs).
mrtt_abi_goarm() {
  case "$1" in
    armeabi-v7a) echo 7 ;;
    *) echo "" ;;
  esac
}

# mrtt_triple_to_abi <clang-triple>: aarch64-linux-android -> arm64-v8a.
mrtt_triple_to_abi() {
  case "$1" in
    aarch64-linux-android) echo arm64-v8a ;;
    armv7-linux-androideabi|armv7a-linux-androideabi|arm-linux-androideabi) echo armeabi-v7a ;;
    x86_64-linux-android) echo x86_64 ;;
    *) return 1 ;;
  esac
}

# mrtt_ndk_clang <ndk-dir> <host-tag>: print the clang driver path (host form).
mrtt_ndk_clang() {
  local ndk="$1" host="$2"
  local toolchain="$ndk/toolchains/llvm/prebuilt/$host/bin"
  local clang="$toolchain/clang"
  if [[ "$host" == windows-x86_64 ]]; then
    clang="$(cygpath -m "$toolchain/clang.exe")"
  fi
  printf '%s\n' "$clang"
}
