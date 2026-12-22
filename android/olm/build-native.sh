#!/usr/bin/env bash
# Builds libmehar_olm.so for phones from the pinned vodozemac source, then checks the result.
# Needs Rust with the Android targets, cargo-ndk and ANDROID_NDK_HOME.
set -euo pipefail
cd "$(dirname "$0")/native"; OUT=$PWD/../jniLibs; rm -rf "$OUT"
cargo ndk --platform 26 -t arm64-v8a -t armeabi-v7a -t x86_64 -o "$OUT" build --release --locked
RE=$(ls "$ANDROID_NDK_HOME"/toolchains/llvm/prebuilt/*/bin/llvm-readelf)
WANT=$(python3 - <<'P'
import re; b=next(x for x in open('Cargo.lock').read().split('[[package]]') if '\nname = "vodozemac"\n' in x)
print(re.search(r'version = "(.+)"',b)[1], 'sha256:'+re.search(r'checksum = "(.+)"',b)[1])
P
)
for abi in arm64-v8a armeabi-v7a x86_64; do
  so="$OUT/$abi/libmehar_olm.so"
  grep -aqF "$WANT" "$so" || { echo "WRONG vodozemac in $abi"; exit 1; }
  "$RE" --dyn-syms "$so" | grep -q Java_com_mehar_chat_olm_OlmNative_call || { echo "missing entry point in $abi"; exit 1; }
  if [ $abi != armeabi-v7a ]; then "$RE" -lW "$so" | awk '/LOAD/ && $NF != "0x4000" && $NF != "0x10000" {bad=1} END {exit bad}' || { echo "$abi is not aligned for 16 KB pages"; exit 1; }; fi
  echo "$abi ok: vodozemac $WANT, $(stat -c %s "$so") bytes"
done
