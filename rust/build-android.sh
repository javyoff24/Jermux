#!/usr/bin/env bash
set -euo pipefail

# Builds libjermux_core.so (ARM64 + x86_64) into app/src/main/jniLibs/
# Requires: rustup, cargo-ndk, and Android NDK (ANDROID_NDK_HOME).

if ! command -v cargo >/dev/null 2>&1; then
  echo "ERROR: Rust/cargo is not installed. Install via https://rustup.rs" >&2
  exit 1
fi
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  echo "ERROR: ANDROID_NDK_HOME is not set." >&2
  exit 1
fi

rustup target add aarch64-linux-android x86_64-linux-android
cargo install cargo-ndk --locked >/dev/null 2>&1 || true

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
OUT_DIR="${SCRIPT_DIR}/../app/src/main/jniLibs"

(cd "$SCRIPT_DIR" && cargo ndk -p 24 -t arm64-v8a -t x86_64 -o "$OUT_DIR" build --release)
ls -lh "$OUT_DIR"/*/libjermux_core.so
echo "Done. Optional: place W^X-safe libproot.so in $OUT_DIR/arm64-v8a/ and $OUT_DIR/x86_64/."
