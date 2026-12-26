#!/usr/bin/env bash
# Store screenshots of the main screen, light and dark, English and German.
set -uo pipefail
P=de.gessm.healthbridge
mkdir -p screenshots
# Start from an empty app with a few believable entries.
adb shell pm clear $P > /dev/null
for perm in $(adb shell dumpsys package $P | grep -o 'android.permission.health.WRITE_[A-Z_]*' | sort -u); do
  adb shell pm grant $P "$perm" 2> /dev/null
done
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2> /dev/null
adb shell am instrument -w -e storeData 1 -e class de.gessm.healthbridge.StoreData \
  de.gessm.healthbridge.test/androidx.test.runner.AndroidJUnitRunner
sleep 8
adb shell settings put global sysui_demo_allowed 1
demo() { adb shell am broadcast -a com.android.systemui.demo -e command "$@" > /dev/null; }
demo enter; demo clock -e hhmm 0941; demo battery -e level 100 -e plugged false
demo network -e wifi show -e level 4; demo notifications -e visible false
shot() {
  adb shell am force-stop $P
  adb shell am start -W -n $P/.MainActivity > /dev/null
  sleep 4
  adb exec-out screencap -p > "screenshots/$1.png"
}
for lang in en-US de-DE; do
  adb shell cmd locale set-app-locales $P --locales $lang
  adb shell cmd uimode night no; shot "$lang-light"
  adb shell cmd uimode night yes; shot "$lang-dark"
done
adb shell cmd uimode night no
ls -l screenshots
