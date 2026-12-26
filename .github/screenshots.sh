#!/usr/bin/env bash
# Store screenshots of the main screen, light and dark, English and German.
# Runs after the tests, which leave a simulated watchapp and a "Tasker" automation behind.
set -uo pipefail
P=de.gessm.healthbridge
mkdir -p screenshots
for perm in $(adb shell dumpsys package $P | grep -o 'android.permission.health.WRITE_[A-Z_]*' | sort -u); do
  adb shell pm grant $P "$perm" 2> /dev/null
done
adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2> /dev/null
key=$(adb shell run-as $P sqlite3 databases/bridge.db "'select key from keys limit 1'" | tr -d '\r')
now=$(adb shell date +%s | tr -d '\r')
add() { # type value seconds-ago [extra args]
  adb shell am broadcast -a $P.ADD -p $P --es key "$key" --es type "$1" --es value "$2" \
    --es end "$((now - $3))" "${@:4}" > /dev/null
}
if [ -n "$key" ]; then
  add hydration 250 9000; add hydration 330 6600; add hydration 200 4200
  add hydration 500 1500; add weight 72400 8000; add resting_heart_rate 56 7000
fi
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
