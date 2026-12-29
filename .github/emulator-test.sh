#!/usr/bin/env bash
set -euo pipefail
adb install -r simulator/build/outputs/apk/debug/simulator-debug.apk
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb shell am instrument -w \
  de.gessm.healthbridge.test/androidx.test.runner.AndroidJUnitRunner | tee result.txt
if ! grep -q '^OK (' result.txt; then
  adb logcat -d > logcat.txt
  grep -E 'HealthBridge|PebbleKit|PebbleSimulator|AndroidRuntime|WM-|HealthConnect' logcat.txt | grep -vE ':\s+at ' | tail -120
  echo "--- system messages about the bridge and the simulator"
  grep -E 'ActivityManager|AppOps|ActiveServices' logcat.txt | grep -vE ':\s+at ' | grep -iE 'healthbridge|simulator|AppOps' | tail -40
  exit 1
fi
# The privacy text promises this.
if adb shell dumpsys package de.gessm.healthbridge | grep -q 'android.permission.INTERNET'; then
  echo "The app must not request internet access" && exit 1
fi
