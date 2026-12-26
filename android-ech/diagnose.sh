#!/usr/bin/env bash
# Temporary: repeats the API 21 test and prints the native crash when there is one.
cd "$(dirname "$0")/.."
./gradlew :android-ech:min-sdk:assembleDebugAndroidTest || exit 1
adb wait-for-device
apk="$(find android-ech/min-sdk/build/outputs/apk -name '*androidTest.apk' | head -1)"
until adb install -r "$apk" | grep -q Success; do sleep 3; done
component="$(adb shell pm list instrumentation | tr -d '\r' | sed -n 's/^instrumentation:\([^ ]*minsdk[^ ]*\).*/\1/p')"
crashes=0
for i in $(seq 1 25); do
  adb logcat -c
  out="$(adb shell am instrument -w "$component" 2>&1 | tr -d '\r')"
  if grep -q '^OK (1 test' <<<"$out"; then echo "run $i: ok"; else
    crashes=$((crashes + 1)); echo "run $i: FAILED"; echo "$out" | head -20
    adb logcat -d -v time | grep -vE 'dex2oat' | tail -150
  fi
done
echo "RESULT crashes=$crashes of 25"
