#!/usr/bin/env bash
# Puts a virtual tablet under company management, as docs/managed-tablets.md describes, and checks that Cab keeps
# sending location whatever a driver does to it. Never run it on a tablet in use: it takes over the whole tablet.
# Needs :app:assembleDebug, :app:assembleDebugAndroidTest and :manager:assembleDebug first.
set -euo pipefail
cd "$(dirname "$0")/.."
CAB=org.olliefms.cab
MANAGER=$CAB.manager
APK=app/build/outputs/apk
[ "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" = 1 ] || { echo "Only for a virtual tablet"; exit 2; }
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r')

say() { echo "== $*"; }
fail() {
  echo "FAILED: $*"
  adb shell dumpsys activity services $CAB | head -60 || true
  adb shell am broadcast -n $MANAGER/.Gps || true
  adb shell settings get secure location_mode || true
  adb shell dumpsys location | head -80 || true
  adb logcat -d -t 300 -s Cab:V ActivityManager:W AndroidRuntime:E BroadcastQueue:W DevicePolicyManager:V || true
  exit 1
}
# Into a variable first: grep -q stops reading at the first match, which pipefail takes for a failure.
has() { local text; text=$(adb shell "$1" | tr -d '\r'); grep -q "$2" <<< "$text"; }
running() { has "dumpsys activity services $CAB/.CabService" "isForeground=true"; }
granted() { has "dumpsys package $CAB" "android.permission.$1: granted=true"; }
# CabService.OPEN is 2. Its words are no use here: the channel has them too, and stays.
asked() { has "dumpsys notification --noredact" "NotificationRecord(.*pkg=$CAB .* id=2 "; }
# Android refuses now and then, while something is writing to it. Old lines must not pass for new ones.
clear_log() {
  for _ in $(seq 10); do adb logcat -c && return 0; sleep 1; done
  fail "the log could not be cleared"
}
# Whether Cab was given a location since the log was last cleared.
arrives() {
  for _ in $(seq "$1"); do
    adb shell am broadcast -n $MANAGER/.Gps >/dev/null
    has "logcat -d -s Cab:I" "Location arrives" && running && return 0
    sleep 2
  done
  return 1
}
screen() {
  adb shell uiautomator dump /sdcard/screen.xml >/dev/null 2>&1 || true
  adb shell cat /sdcard/screen.xml | tr -d '\r'
}

say "Installing on Android API $SDK"
adb uninstall $CAB >/dev/null 2>&1 || true
adb uninstall $CAB.test >/dev/null 2>&1 || true
adb install $APK/debug/app-debug.apk
adb install $APK/androidTest/debug/app-debug-androidTest.apk
adb install -t manager/build/outputs/apk/debug/manager-debug.apk
# Just after it starts, Android 16 now and then takes itself to have accounts, and refuses.
for n in $(seq 12); do
  adb shell dpm set-device-owner $MANAGER/.Admin && break
  [ "$n" -lt 12 ] || { adb shell dumpsys account | head -40; fail "it cannot be managed"; }
  sleep 5
done
adb shell appops set $MANAGER android:mock_location allow

# From Android 11 on, the policy switches location on.
[ "$SDK" -ge 30 ] || adb shell settings put secure location_mode 3

say "Pairing"
adb shell am instrument -w -e class "$CAB.RealAndroidTest#pairsKeepsItsSecretReadsItsTripAndSendsWhatTheDriverDoes" \
  $CAB.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/paired.txt
grep -q "OK (1 test)" /tmp/paired.txt || fail "could not pair"

if [ "$SDK" -ge 30 ]; then
  say "Without location all the time, an update asks the driver to open the app"
  adb shell pm grant $CAB android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  adb shell pm grant $CAB android.permission.ACCESS_FINE_LOCATION
  adb shell pm revoke $CAB android.permission.ACCESS_BACKGROUND_LOCATION
  adb shell input keyevent KEYCODE_HOME
  clear_log
  adb install -r $APK/debug/app-debug.apk
  for _ in $(seq 15); do asked && break; sleep 2; done
  asked || fail "nobody was asked to open the app"
  if arrives 10; then fail "location arrived without leave, so this proves nothing"; fi
  clear_log
  adb shell am start -W -n $CAB/.MainActivity
  arrives 30 || fail "location did not start when the app was opened"
  if asked; then fail "the driver is still asked to open the app"; fi
fi

say "Applying the company's policy"
# So that it starts afresh below: the policy ends force stops.
adb shell am force-stop $CAB
adb shell am broadcast -n $MANAGER/.Apply | tee /tmp/policy.txt
grep -q "ACCESS_FINE_LOCATION=true" /tmp/policy.txt || fail "the policy was not applied"
if grep -q "=false" /tmp/policy.txt; then fail "a policy was not taken"; fi
for p in ACCESS_FINE_LOCATION ACCESS_BACKGROUND_LOCATION CAMERA; do granted $p || fail "$p was not granted"; done

clear_log
say "Opening it: only the battery is still asked for"
adb shell am start -W -n $CAB/.MainActivity
arrives 30 || fail "location did not start"
for _ in $(seq 10); do screen > /tmp/screen.xml; grep -q "Run in the background" /tmp/screen.xml && break; sleep 2; done
grep -q "Run in the background" /tmp/screen.xml || { cat /tmp/screen.xml; fail "expected the battery question"; }

say "Closed for another app"
adb shell input keyevent KEYCODE_HOME
sleep 5
running || fail "location stopped behind another app"

say "Uninstalling"
adb shell pm uninstall $CAB | tee /tmp/uninstall.txt || true
adb shell pm path $CAB | grep -q package: || fail "it was uninstalled"

if [ "$SDK" -ge 30 ]; then
  say "Force stop"
  before=$(adb shell pidof $CAB | tr -d '\r')
  adb shell am force-stop $CAB
  sleep 3
  [ "$(adb shell pidof $CAB | tr -d '\r')" = "$before" ] || fail "force stop worked"
  running || fail "location stopped at a force stop"
fi

say "Updating it, without opening it"
clear_log
adb install -r $APK/debug/app-debug.apk
arrives 30 || fail "location did not start after an update"

say "Restarting the tablet, without opening it"
adb reboot
adb wait-for-device
for _ in $(seq 120); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
arrives 90 || fail "location did not start after a restart"
granted ACCESS_BACKGROUND_LOCATION || fail "the permission was lost in a restart"

# As on a tablet where somebody allowed it, for what follows needs it.
adb shell dumpsys deviceidle whitelist +$CAB >/dev/null
adb shell am start -W -n $CAB/.MainActivity
arrives 30 || fail "location did not start"

# No proof by itself: opened after the update, the app starts location too. The next part is.
say "Updating it while it is open, and is opened again in the middle"
for n in 1 2 3; do
  clear_log
  # On the tablet itself, where nothing slows it down. It ends when the update does.
  adb shell 'touch /data/local/tmp/updating; while [ -e /data/local/tmp/updating ]; do am start -n '$CAB'/.MainActivity >/dev/null 2>&1; done' &
  again=$!
  sleep 1
  adb install -r $APK/debug/app-debug.apk
  adb shell rm -f /data/local/tmp/updating
  wait $again || true
  adb shell input keyevent KEYCODE_HOME
  adb logcat -d | grep -E "INVALID START|Starting location again|pkg removed" | cut -c1-200 || true
  arrives 120 || fail "location did not start again after update $n"
done

say "Updating it while it is open, and nobody touches it"
adb shell am start -W -n $CAB/.MainActivity
sleep 5
clear_log
adb install -r $APK/debug/app-debug.apk
arrives 15 || fail "location did not start again at once"
for _ in $(seq 15); do has "dumpsys notification --noredact" "NotificationRecord(.*pkg=$CAB .* id=3 " && told=1 && break; sleep 2; done
[ "${told:-}" = 1 ] || fail "nobody is told that it closed"

say "Ended, and its process started for nothing, as an update can leave it"
adb root || true
# The connection drops a moment after this, not at once.
sleep 5
adb wait-for-device
for _ in $(seq 15); do [ "$(adb shell id -u 2>/dev/null | tr -d '\r')" = 0 ] && break; sleep 2; done
[ "$(adb shell id -u | tr -d '\r')" = 0 ] || fail "only root can end it, and this virtual tablet has none"
end() {
  adb shell input keyevent KEYCODE_HOME
  # The service has to have run for a moment, to have set the alarm.
  sleep 10
  clear_log
  # Which says 255 when it did stop one.
  adb shell am stopservice -n $CAB/.CabService || true
  # It may be gone already. What starts it again below shows that it was.
  adb shell "kill -9 \$(pidof $CAB)" || true
  sleep 3
  if running; then fail "it was not ended, so this proves nothing"; fi
}
end
# Refused, but only once the process runs.
adb shell content query --uri content://$CAB.androidx-startup || true
arrives 15 || fail "the process did not start location"
adb logcat -d -s Cab:I | grep "Starting location again: nothing else did" || fail "something else started it"

say "Ended with nobody told, as when an update's message is lost"
end
arrives 120 || fail "nothing started location again"
adb logcat -d -s Cab:I | grep "Starting location again: $CAB.WATCH" || fail "something else started it"

# Started by a waking, with nobody opening it: Android then says in its log that it may not have location.
# SOAK is for how many minutes to see that it does, and keeps it. Parked, a point is kept every 5.
if [ "${SOAK:-0}" -gt 0 ]; then
  say "Left alone for $SOAK minutes after that"
  for n in $(seq $((SOAK / 6))); do
    clear_log
    for _ in $(seq 24); do adb shell am broadcast -n $MANAGER/.Gps >/dev/null; sleep 15; done
    points=$(adb logcat -d -s Cab:D | grep -c "Point kept" || true)
    echo "Minute $((n * 6)): $points kept"
    [ "$points" -gt 0 ] || fail "no point was kept for 6 minutes"
  done
fi

say "All held"
