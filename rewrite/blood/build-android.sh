#!/usr/bin/env bash
set -euo pipefail

# Builds the Infinity Code Blood core as an Android ARM64 (arm64-v8a) C-ABI shared library
# (`libinfinity_core.so`) plus matching C header (`infinity_core.h`).
#
# Prerequisites:
#   - blood 0.0.28 on PATH (or set BLOOD_BIN)
#   - Android NDK r28+ (API 28+) via ANDROID_NDK_HOME or $ANDROID_HOME/ndk/<version>

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLOOD="${BLOOD_BIN:-blood}"

if [[ -z "${ANDROID_NDK_HOME:-}" ]]; then
  if [[ -n "${ANDROID_HOME:-}" && -d "${ANDROID_HOME}/ndk" ]]; then
    LATEST_NDK="$(ls -1 "${ANDROID_HOME}/ndk" | sort -V | tail -n 1)"
    if [[ -n "${LATEST_NDK}" ]]; then
      export ANDROID_NDK_HOME="${ANDROID_HOME}/ndk/${LATEST_NDK}"
    fi
  fi
fi

if [[ -z "${ANDROID_NDK_HOME:-}" || ! -d "${ANDROID_NDK_HOME}" ]]; then
  echo "error: ANDROID_NDK_HOME is not set and no NDK was found under \$ANDROID_HOME/ndk" >&2
  exit 1
fi

OUT_DIR="${SCRIPT_DIR}/build/android"
mkdir -p "${OUT_DIR}/arm64-v8a"

cd "${SCRIPT_DIR}"
"${BLOOD}" check
"${BLOOD}" test
"${BLOOD}" lint
"${BLOOD}" build --release \
  --target aarch64-linux-android \
  --emit cdylib \
  --emit-header "${OUT_DIR}/infinity_core.h" \
  -o "${OUT_DIR}/arm64-v8a/libinfinity_core.so"

echo "Built:"
ls -lh "${OUT_DIR}/infinity_core.h" "${OUT_DIR}/arm64-v8a/libinfinity_core.so"
