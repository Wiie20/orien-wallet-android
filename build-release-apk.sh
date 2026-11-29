#!/bin/bash
# Build the Orien Wallet RELEASE APK on this VM (SECURITY-REVIEW-2 F1).
#
# Same toolchain env as build-apk.sh (the IPv4 flags matter: with default
# settings the Gradle client cannot complete its handshake with the
# forked daemon in this sandbox), plus:
#   - the Rust bridge is rebuilt for Android first, so the packaged .so
#     always matches the current jni-bridge source;
#   - release signing reads the private keystore that lives OUTSIDE this
#     project tree (~/.orien-wallet-release/, dir 700 / files 600). The
#     keystore path and the password FILE path are handed to Gradle via
#     the environment; the password itself is never written into this
#     tree (app/app/build.gradle.kts reads it from that file at build
#     time).
set -e
BASE=/home/hatch/workspace/orien-wallet-apk
export JAVA_HOME=$BASE/toolchain/jdk
export ANDROID_HOME=$BASE/toolchain/android-sdk
export GRADLE_USER_HOME=$BASE/toolchain/gradle-home
export GRADLE_OPTS="-Djava.net.preferIPv4Stack=true -Djava.net.preferIPv6Addresses=false"
export RUSTUP_HOME=$BASE/toolchain/rustup
export CARGO_HOME=$BASE/toolchain/cargo
export PATH=$CARGO_HOME/bin:$PATH
export ORIEN_KEYSTORE_PATH=$HOME/.orien-wallet-release/orien-release.jks
export ORIEN_KEYSTORE_PASSWORD_FILE=$HOME/.orien-wallet-release/keystore-password.txt

# 1. Rebuild the JNI bridge for aarch64-linux-android (release).
$BASE/jni-bridge/build-android.sh

# 2. Package the fresh .so.
SO=$BASE/jni-bridge/target/aarch64-linux-android/release/liborien_bridge.so
mkdir -p $BASE/app/app/src/main/jniLibs/arm64-v8a
cp "$SO" $BASE/app/app/src/main/jniLibs/arm64-v8a/
echo "packaging liborien_bridge.so ($(stat -c%s "$SO") bytes)"

# 3. Signed release build. Phase 3b ships beside the v0.2.0 release APK,
#    which stays untouched: the output name is versioned.
cd $BASE/app
$BASE/toolchain/gradle/bin/gradle assembleRelease --no-daemon -Djava.net.preferIPv4Stack=true "$@"
cp app/build/outputs/apk/release/app-release.apk $BASE/orien-wallet-release-v060.apk
ls -la $BASE/orien-wallet-release-v060.apk
