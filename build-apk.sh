#!/bin/bash
# Build the Orien Wallet debug APK on this VM.
# The IPv4 flags matter: with default settings the Gradle client cannot
# complete its handshake with the forked daemon in this sandbox
# ("The first result from the daemon was empty").
set -e
BASE=/home/hatch/workspace/orien-wallet-apk
export JAVA_HOME=$BASE/toolchain/jdk
export ANDROID_HOME=$BASE/toolchain/android-sdk
export GRADLE_USER_HOME=$BASE/toolchain/gradle-home
export GRADLE_OPTS="-Djava.net.preferIPv4Stack=true -Djava.net.preferIPv6Addresses=false"
export RUSTUP_HOME=$BASE/toolchain/rustup
export CARGO_HOME=$BASE/toolchain/cargo
export PATH=$CARGO_HOME/bin:$PATH
# Package the Rust JNI bridge if it has been built (jni-bridge/build-android.sh).
SO=$BASE/jni-bridge/target/aarch64-linux-android/release/liborien_bridge.so
if [ -f "$SO" ]; then
  mkdir -p $BASE/app/app/src/main/jniLibs/arm64-v8a
  cp "$SO" $BASE/app/app/src/main/jniLibs/arm64-v8a/
  echo "packaging liborien_bridge.so ($(stat -c%s "$SO") bytes)"
fi
cd $BASE/app
$BASE/toolchain/gradle/bin/gradle assembleDebug --no-daemon -Djava.net.preferIPv4Stack=true "$@"
ls -la app/build/outputs/apk/debug/
