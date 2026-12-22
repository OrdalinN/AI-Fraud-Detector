#!/usr/bin/env bash
# Temporary: which messages does Android hide from the app, and can it read them a little later?
P=kz.aifrauddetector; SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); export LC_ALL=C.UTF-8
for m in com.google.android.ext.services com.android.ext.services; do
  echo "HIDE $SDK module $m: $(adb shell dumpsys package $m | grep -m2 -E "versionName|versionCode" | tr -s ' \r\n' ' ')"
done
echo "HIDE $SDK low ram: $(adb shell getprop ro.config.low_ram | tr -d '\r'); sms app: $(adb shell settings get secure sms_default_application | tr -d '\r')"
adb install -r app-B.apk > /dev/null
adb shell pm grant $P android.permission.POST_NOTIFICATIONS
adb shell cmd notification allow_listener $P/$P.NotificationWatcher
adb shell am start -W -n $P/.MainActivity > /dev/null; sleep 10
send() {
  adb logcat -c; adb emu sms send "$1" "$2" > /dev/null; sleep 13
  echo "HIDE $SDK SMS from $1: $2"
  adb logcat -d -s HideTest:I | grep -o "at [0-9]* ms.*" | sed "s/^/HIDE $SDK    /"
}
send 77011112233 "Срочно! Ваша карта заблокирована. Назовите код из SMS сотруднику банка"
send 7001234567 "Срочно! Ваш счёт заблокирован. Назовите код из SMS сотруднику банка"
send 77011112244 "Переведите 5000 тенге на карту, срочно, потом верну"
send 77011112255 "Срочно переведите 150 000 тенге на безопасный счёт"
send 77011112266 "Срочно! Ваша карта заблокирована. Назовите код 4821 сотруднику банка"
send 77011112277 "Картаңыз бұғатталды! 4821 кодын банк қызметкеріне айтыңыз"
send 77011112288 "Your account is locked. Reply with code 481920 to unlock your account"
# the same from an app that is not the SMS app
adb shell "cmd notification post -S messaging --conversation Chat --message 'Anna:Privet, kak dela segodnya' t1 'Privet'" > /dev/null
adb shell "cmd notification post -S messaging --conversation Chat --message 'Anna:Your code is 481920, do not share it' t2 'code'" > /dev/null
adb shell "cmd notification post -S messaging --conversation Chat --message 'Anna:Perevedi 5000 tenge na kartu' t3 'summa'" > /dev/null
sleep 4; adb shell dumpsys notification --noredact > d.txt
for t in t1 t2 t3; do
  echo "HIDE $SDK another app, $t: $(sed -n "/NotificationRecord(.*pkg=com.android.shell.*tag=$t /,/mSensitiveContent=/p" d.txt | grep -m1 -o "mSensitiveContent=[a-z]*")"
done
grep -oE "NotificationRecord\(.*pkg=com.android.shell[^:]*" d.txt | head -3 | sed "s/^/HIDE $SDK    /"
