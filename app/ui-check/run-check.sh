#!/bin/bash
# Compile and run the standalone JVM checks for the app's pure-Kotlin
# UI logic (FeeMath, NavGraph, PullTracker, Recents, Wallets,
# Currencies, SwapMath, QrPixels) against the app's own sources.
# Offline: every jar comes from the toolchain's Gradle cache.
# (This harness began as the QrPixels check in app/qr-check/; the QR
# left the app in v0.4.1, §19, and the harness moved here. In §23
# the QR — and its checks — returned, so QrPixels compiles here
# again, against the same ZXing core jar the app ships.)
set -e
BASE=/home/hatch/workspace/orien-wallet-apk
CACHE=$BASE/toolchain/gradle-home/caches/modules-2/files-2.1
STDLIB=$(find $CACHE/org.jetbrains.kotlin/kotlin-stdlib -name 'kotlin-stdlib-2*.jar' | grep -v sources | head -1)
COMPILER=$(find $CACHE/org.jetbrains.kotlin/kotlin-compiler-embeddable -name '*.jar' | head -1)
COROUTINES=$(find $CACHE/org.jetbrains.kotlinx -name 'kotlinx-coroutines-core-jvm-*.jar' | grep -v sources | head -1)
TROVE=$(find $CACHE/org.jetbrains.intellij.deps -name 'trove4j-*.jar' | grep -v sources | head -1)
ANNOTATIONS=$(find $CACHE/org.jetbrains/annotations -name 'annotations-*.jar' | grep -v sources | head -1)
ZXING=$(find $CACHE/com.google.zxing -name 'core-3.5.3.jar' | grep -v sources | head -1)
JAVA=$BASE/toolchain/jdk/bin/java
OUT=$(mktemp -d)

$JAVA -cp "$COMPILER:$STDLIB:$COROUTINES:$TROVE:$ANNOTATIONS" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -cp "$STDLIB:$ZXING" -d "$OUT" -no-stdlib -no-reflect \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/FeeMath.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Nav.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/PullGesture.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Recents.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Wallets.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Currencies.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/SwapMath.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/QrPixels.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Themes.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Strings.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/ChooserFiles.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/RefreshGate.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Solana.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/PinLock.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Contacts.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/ChartMath.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Explorer.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Network.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/MiniApps.kt \
    $BASE/app/app/src/main/java/id/wiie/orienwallet/Menu.kt \
    $BASE/app/ui-check/UiLogicCheck.kt

$JAVA -cp "$OUT:$STDLIB:$ZXING" UiLogicCheckKt
rm -rf "$OUT"
