#!/usr/bin/env bash
# Manual APK build (Gradle daemon cannot connect in this VM).
# Same signing key as v1.0 (build/debug.keystore) so v1.1 upgrades in place.
set -euo pipefail
cd "$(dirname "$0")"
export JAVA_HOME="$PWD/tools/jdk-17.0.21.1+2"
export PATH="$JAVA_HOME/bin:$PATH"
BT=tools/android-sdk/build-tools/34.0.0
AJAR=tools/android-sdk/platforms/android-34/android.jar
SRC=app/src/main/java/ir/emad/intercomalarm
rm -rf build/v11 && mkdir -p build/v11/res build/v11/gen build/v11/classes build/v11/test-classes build/v11/dex

echo "== aapt2 compile/link =="
$BT/aapt2 compile --dir app/src/main/res -o build/v11/res/res.zip
$BT/aapt2 link -o build/v11/base.apk -I $AJAR \
  --manifest app/src/main/AndroidManifest.xml \
  --java build/v11/gen \
  --min-sdk-version 26 --target-sdk-version 34 --version-code 2 --version-name 1.1 \
  build/v11/res/res.zip

echo "== compile R + kotlin =="
javac -cp $AJAR -d build/v11/classes $(find build/v11/gen -name '*.java')
tools/kotlinc/bin/kotlinc -cp $AJAR:build/v11/classes -d build/v11/classes $SRC/*.kt

echo "== unit tests =="
tools/kotlinc/bin/kotlinc -cp $AJAR:build/v11/classes:tools/junit.jar:tools/hamcrest.jar \
  -d build/v11/test-classes app/src/test/java/ir/emad/intercomalarm/DetectorTest.kt
java -cp build/v11/test-classes:build/v11/classes:$AJAR:tools/junit.jar:tools/hamcrest.jar:tools/kotlinc/lib/kotlin-stdlib.jar \
  org.junit.runner.JUnitCore ir.emad.intercomalarm.DetectorTest

echo "== dex =="
(cd build/v11/classes && jar cf ../app.jar .)
$BT/d8 --lib $AJAR --min-api 26 --output build/v11/dex build/v11/app.jar tools/kotlinc/lib/kotlin-stdlib.jar

echo "== package/sign =="
cp build/v11/base.apk build/v11/unsigned.apk
(cd build/v11/dex && zip -q ../unsigned.apk classes.dex)
$BT/zipalign -f 4 build/v11/unsigned.apk build/v11/aligned.apk
$BT/apksigner sign --ks build/debug.keystore --ks-pass pass:android \
  --ks-key-alias androiddebugkey --key-pass pass:android \
  --out intercom-alarm-v1.1.apk build/v11/aligned.apk
$BT/apksigner verify --verbose intercom-alarm-v1.1.apk | head -5
$BT/aapt dump badging intercom-alarm-v1.1.apk | head -5
ls -l intercom-alarm-v1.1.apk
sha256sum intercom-alarm-v1.1.apk
