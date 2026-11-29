#!/bin/bash
# Build liborien_bridge.so for aarch64-linux-android (release).
# Sets the phase-1 rustup env plus the NDK compiler env the `cc` crate needs
# (blake3 compiles its C implementation for the target).
set -e
BASE=/home/hatch/workspace/orien-wallet-apk
NDK=$BASE/toolchain/android-ndk-r27b
LLVM=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
export RUSTUP_HOME=$BASE/toolchain/rustup
export CARGO_HOME=$BASE/toolchain/cargo
export PATH=$CARGO_HOME/bin:$PATH
export CC_aarch64_linux_android=$LLVM/aarch64-linux-android26-clang
export CXX_aarch64_linux_android=$LLVM/aarch64-linux-android26-clang++
export AR_aarch64_linux_android=$LLVM/llvm-ar
export CFLAGS_aarch64_linux_android="-DANDROID"
cd $BASE/jni-bridge
cargo build --release --target aarch64-linux-android "$@"
ls -la target/aarch64-linux-android/release/liborien_bridge.so
