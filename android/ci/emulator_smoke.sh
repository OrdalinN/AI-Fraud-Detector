#!/usr/bin/env bash
# Real-Android smoke test, run inside the CI emulator:
# install the APK, grant notification access, check that the app runs its
# full model there (not the light fallback of Scorer.kt), send a scam SMS in
# Russian and one in Latin letters and check that our app warns about both.
set -u
APK=${1:-AI-Fraud-Detector.apk}
PKG=kz.aifrauddetector
OUT=emulator-out
mkdir -p "$OUT"

adb install -r "$APK"
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS || true
adb shell cmd notification allow_listener $PKG/$PKG.NotificationWatcher
adb shell am start -W -n $PKG/.MainActivity
sleep 6
adb exec-out screencap -p > "$OUT/1_main_screen.png"

# The system binds the listener asynchronously after allow_listener; an SMS
# that arrives before that is never seen (this made the check flaky).
for i in $(seq 1 30); do
  adb shell dumpsys notification | grep -A40 "Live notification listeners" | grep -q "$PKG" && break
  sleep 1
done

# The app logs which model it loaded. A real Android has its own regex engine
# and memory limit, so only this run shows that the full model works on one.
model=""
for i in $(seq 1 30); do
  model=$(adb logcat -d -s Scorer | grep -o "model: .*" | tail -1 | tr -d '\r')
  [ -n "$model" ] && break
  sleep 1
done

# Different notifications of ours (key = user|package|id|...), in a dump
ours_in() { grep -o "0|$PKG|[-0-9]*|" "$1" | sort -u | wc -l; }

SCAM="Срочно! Ваша карта Kaspi заблокирована. Назовите код из SMS сотруднику службы безопасности или перейдите по ссылке http://kaspi-secure.xyz"
# A scam SMS and an ordinary one, delivered to the emulator's SMS app.
adb emu sms send 7001234567 "$SCAM"
sleep 4
adb emu sms send 7007654321 "Привет! Урок математики перенесли на пятницу, не забудь тетрадь"
# wait up to 30 s for our warning
for i in $(seq 1 30); do
  adb shell dumpsys notification --noredact | grep -q "pkg=$PKG" && break
  sleep 1
done

# The light model does not catch this one (0.11), the full model does (0.99+).
LATIN="Vasha karta zablokirovana, srochno soobshchite kod iz SMS"
adb emu sms send 7005550101 "$LATIN"
for i in $(seq 1 30); do
  adb shell dumpsys notification --noredact > "$OUT/now.txt"
  [ "$(ours_in "$OUT/now.txt")" -ge 2 ] && break
  sleep 1
done
rm -f "$OUT/now.txt"

adb shell cmd statusbar expand-notifications
sleep 3
adb exec-out screencap -p > "$OUT/2_notifications.png"
adb shell cmd statusbar collapse

adb shell dumpsys notification --noredact > "$OUT/notifications.txt"
adb logcat -d > "$OUT/logcat.txt"

ours=$(ours_in "$OUT/notifications.txt")
sms_pkgs=$(grep -oE "pkg=com\.(google\.android\.apps\.messaging|android\.messaging|android\.mms)" "$OUT/notifications.txt" | sort -u | tr '\n' ' ')
echo "::notice title=emulator::SMS app notifications from: ${sms_pkgs:-none}; notifications from our app: $ours"
if grep -q "FATAL EXCEPTION" "$OUT/logcat.txt" && grep -A3 "FATAL EXCEPTION" "$OUT/logcat.txt" | grep -q "$PKG"; then
  echo "::error title=emulator::app crashed: $(grep -A6 'FATAL EXCEPTION' "$OUT/logcat.txt" | tr '\n' ' ' | cut -c1-400)"
  exit 1
fi
grep -E "FraudWatcher" "$OUT/logcat.txt" | head -5 | sed 's/^/::warning title=watcher log::/'
case "$model" in
  "model: full"*) echo "::notice title=emulator::$model"
     # A message that arrives while the model loads waits for it. It took 11 s
     # when the app read the model as JSON (now ModelFile.kt).
     ms=$(echo "$model" | grep -oE "[0-9]+ ms" | grep -oE "[0-9]+")
     if [ "${ms:-0}" -gt 3000 ]; then echo "::warning title=emulator::the model took $ms ms to load"; fi ;;
  *) echo "::error title=emulator::the app does not run its full model: ${model:-no log line}"
     grep -A8 "Scorer *:" "$OUT/logcat.txt" | head -12 | sed 's/^/::error title=model log::/'
     exit 1 ;;
esac
if [ -z "$sms_pkgs" ]; then
  echo "::warning title=emulator::the emulator's SMS app posted no notification - can't check the end-to-end path here"
  exit 0
fi
if [ "$ours" -lt 1 ]; then
  echo "::error title=emulator::scam SMS arrived but no fraud warning was posted"
  exit 1
fi
if [ "$ours" -lt 2 ]; then
  if grep -q "Vasha karta" "$OUT/notifications.txt"; then
    echo "::error title=emulator::the scam SMS in Latin letters arrived but got no fraud warning"
    exit 1
  fi
  echo "::warning title=emulator::the emulator did not show the SMS in Latin letters - that step was not checked here"
fi
echo "::notice title=emulator::end-to-end OK: scam SMS -> fraud warning ($ours warnings)"
