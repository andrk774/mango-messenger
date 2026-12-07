#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
# Rust 1.91.0, wasm-bindgen-cli 0.2.130 and Android NDK 28.2 are the pinned local toolchain.
# Set CARGO_HOME/RUSTUP_HOME outside this script when using an isolated toolchain.
[[ "$(rustc --version)" == rustc\ 1.91.0* ]] || { echo 'Rust 1.91.0 is required' >&2; exit 2; }
case "${1:-web}" in
  web)
    [[ "$(wasm-bindgen --version)" == 'wasm-bindgen 0.2.130' ]] || { echo 'wasm-bindgen-cli 0.2.130 is required' >&2; exit 2; }
    cargo build --locked --release --target wasm32-unknown-unknown
    wasm-bindgen --target web --out-dir build/web --out-name mango_e2ee \
      "${CARGO_TARGET_DIR:-target}/wasm32-unknown-unknown/release/mango_e2ee.wasm"
    ;;
  android)
    : "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to NDK 28.2.13676358}"
    : "${NDK_HOST_TAG:=linux-x86_64}"
    sysroot="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$NDK_HOST_TAG/sysroot"
    mkdir -p build/toolchains build/android/arm64-v8a
    # Works in WSL with the sysroot from the Windows NDK and the Linux clang/lld.
    printf '#!/usr/bin/env bash\nexec clang --target=aarch64-linux-android26 --sysroot=%q -fuse-ld=lld -Wl,-z,max-page-size=16384 -L%q -L%q "$@"\n' \
      "$sysroot" "$sysroot/usr/lib/aarch64-linux-android/26" \
      "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/$NDK_HOST_TAG/lib/clang/19/lib/linux/aarch64" > build/toolchains/android-linker
    chmod +x build/toolchains/android-linker
    export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$PWD/build/toolchains/android-linker"
    export CC_aarch64_linux_android="$PWD/build/toolchains/android-linker"
    export AR_aarch64_linux_android=llvm-ar
    cargo build --locked --release --target aarch64-linux-android
    cp "${CARGO_TARGET_DIR:-target}/aarch64-linux-android/release/libmango_e2ee.so" build/android/arm64-v8a/
    ;;
  *) echo 'Usage: build.sh web|android' >&2; exit 2;;
esac
python3 scripts/provenance.py write "${1:-web}"
