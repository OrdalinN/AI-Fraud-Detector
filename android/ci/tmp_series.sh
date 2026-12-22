#!/usr/bin/env bash
# Temporary: a series of scam SMS, each from another number. Did the app warn?
P=kz.aifrauddetector; SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
export LC_ALL=C.UTF-8
adb install -r AI-Fraud-Detector.apk > /dev/null
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell cmd notification allow_listener $P/$P.NotificationWatcher
adb shell am start -W -n $P/.MainActivity > /dev/null; sleep 8
count() { adb shell dumpsys notification --noredact > now.txt; grep -o "0|$P|[-0-9]*|" now.txt | sort -u | grep -vc "|2147483647|"; }
mapfile -t T < android/ci/tmp_series.txt
warned=0; missed=""
for i in "${!T[@]}"; do
  a=$(count); r=MISS; t0=$(date +%s)
  adb emu sms send 7701555010$i "${T[$i]}" > /dev/null
  for s in $(seq 1 20); do sleep 1; [ "$(count)" -gt "$a" ] && { r="warned"; warned=$((warned+1)); break; }; done
  echo "SERIES $SDK $((i+1)): $r after $(($(date +%s)-t0))s | hidden records: $(grep -c "mSensitiveContent=true" now.txt) | ${T[$i]:0:60}"
  if [ "$r" = MISS ]; then
    missed="$missed $((i+1))"
    echo "SERIES in the dump: $(grep -cF "${T[$i]:0:25}" now.txt)"
    grep -E "NotificationRecord\(.*messaging|mSensitiveContent=|android.text=|android.template=|^ *flags=" now.txt | cut -c1-230 | sed 's/^/SERIES   /' | tail -40
    adb logcat -d | grep -E "FraudWatcher|Scorer|aifraud" | tail -6 | cut -c1-250 | sed 's/^/SERIES log /'
  fi
done
echo "::notice title=series::Android API $SDK: warned $warned of ${#T[@]}; missed:${missed:- none}"
adb logcat -d -b events | grep -E "am_(kill|proc_died|proc_start|freeze|unfreeze|low_memory).*" | grep -E "aifraud|low_memory" | tail -12 | cut -c1-220 | sed 's/^/SERIES event /'
# the screens: from the top, then scrolled to the end
mkdir -p series-out; adb shell am start -W --activity-clear-task -n $P/.MainActivity > /dev/null; sleep 3
adb exec-out screencap -p > series-out/top.png
for i in 1 2 3 4 5 6 7 8 9 10; do adb shell input swipe 160 500 160 120 150; done; sleep 2
adb exec-out screencap -p > series-out/bottom.png
adb shell pm clear $P > /dev/null
