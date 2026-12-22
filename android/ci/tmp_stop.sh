#!/usr/bin/env bash
# Temporary. The phone stops the app, a scam SMS comes, Android connects the
# app again (10 s or more later). Does it warn?
P=kz.aifrauddetector; SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); export LC_ALL=C.UTF-8
diag() {
  adb shell dumpsys notification --noredact > d.txt
  sed -n '/Live notification listeners/,/Snoozed notification listeners/p' d.txt | sed "s/^/DIAG $1 /" | cut -c1-200
  echo "DIAG $1 hidden records: $(grep -c "mSensitiveContent=true" d.txt); ours: $(grep -o "0|$P|[-0-9]*|" d.txt | sort -u | tr '\n' ' ')"
  adb logcat -d -v time | grep -iE "notification listener (service|binding)|not registering.*listener" | tail -14 | cut -c1-200 | sed "s/^/DIAG $1 log /"
  adb logcat -d -b events -v time | grep -E "am_(kill|proc_died|proc_start|crash|low_memory).*" | grep -E "aifraud|am_low" | tail -14 | cut -c1-200 | sed "s/^/DIAG $1 event /"
}
if [ "$1" = diag ]; then diag "$2"; exit 0; fi
count() { adb shell dumpsys notification --noredact > now.txt; grep -o "0|$P|[-0-9]*|" now.txt | sort -u | grep -vc "|2147483647|"; }
adb shell cmd notification allow_listener $P/$P.NotificationWatcher; sleep 3
T=("Служба безопасности банка: на вас оформляют кредит, срочно назовите код из SMS" "Ваш счёт взломан, срочно переведите деньги на безопасный счёт" "Вы выиграли приз! Для получения оплатите доставку по ссылке http://kaspi-priz.xyz")
ok=0
for i in 0 1 2; do
  a=$(count); pid=$(adb shell pidof $P | tr -d '\r')
  adb shell su 0 kill -9 $pid; t0=$(date +%s)
  adb emu sms send 7701666010$i "${T[$i]}" > /dev/null; r=MISS
  for s in $(seq 1 45); do sleep 1; [ "$(count)" -gt "$a" ] && { r=warned; ok=$((ok+1)); break; }; done
  echo "STOP $SDK $2 $((i+1)): killed pid ${pid:-none}, $r after $(($(date +%s)-t0))s, now pid $(adb shell pidof $P | tr -d '\r')"
done
echo "::notice title=stop::Android API $SDK, build $2: the app was stopped, an SMS came: warned $ok of 3"
diag stop
