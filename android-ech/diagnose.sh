#!/usr/bin/env bash
# Temporary: runs the real script repeatedly, from a fresh boot each time, and prints the native
# crash when there is one.
cd "$(dirname "$0")/.."
failures=0
for i in $(seq 1 8); do
  if [ "$i" -gt 1 ]; then adb reboot; sleep 5; fi
  adb wait-for-device
  adb logcat -v time >"/tmp/logcat-$i.txt" 2>&1 &
  logcat=$!
  if android-ech/run-ech-test.sh --min-sdk >"/tmp/run-$i.txt" 2>&1; then
    echo "run $i: ok"
  else
    failures=$((failures + 1))
    echo "run $i: FAILED"
    grep -rh -A3 '<failure' android-ech/build/outputs/androidTest-results/ | head -20
    grep -nE 'F/libc|F/DEBUG|I/DEBUG|F/art|A/libc|A/art|AndroidRuntime|TestRunner|minsdk' "/tmp/logcat-$i.txt" | tail -200
  fi
  kill "$logcat"
done
echo "RESULT failures=$failures of 8"
