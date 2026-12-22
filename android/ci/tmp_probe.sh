#!/usr/bin/env bash
# Temporary. Android 8.0: give the access through the setting. Android 13+:
# does the app info show the three dots with and without the app's number?
P=kz.aifrauddetector; SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
adb install AI-Fraud-Detector.apk
if [ "$SDK" = 26 ]; then adb shell settings put secure enabled_notification_listeners $P/$P.NotificationWatcher; sleep 3; adb shell settings get secure enabled_notification_listeners; fi
[ "$SDK" -ge 33 ] || exit 0
adb shell appops set $P ACCESS_RESTRICTED_SETTINGS ignore
U=$(adb shell dumpsys package $P | grep -oE "(userId|appId)=[0-9]+" | head -1 | cut -d= -f2)
probe() { # prints how many "More options" buttons the app info has
  adb shell am force-stop com.android.settings; adb shell am start -W -a android.settings.APPLICATION_DETAILS_SETTINGS -d package:$P "$@" > /dev/null
  sleep 5; adb shell rm -f /sdcard/ui.xml; adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb shell cat /sdcard/ui.xml | tr '>' '\n' | grep -c 'content-desc="More options"'
}
echo "::notice title=probe::Android API $SDK, uid $U, three dots without uId: $(probe), with uId: $(probe --ei uId $U), without again: $(probe)"
adb shell appops set $P ACCESS_RESTRICTED_SETTINGS default
adb shell am force-stop com.android.settings
