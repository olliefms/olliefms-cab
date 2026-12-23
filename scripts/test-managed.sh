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
  adb logcat -d -t 300 -s Cab:V ActivityManager:W AndroidRuntime:E DevicePolicyManager:V || true
  exit 1
}
running() { adb shell dumpsys activity services $CAB/.CabService | tr -d '\r' | grep -q "isForeground=true"; }
wait_running() {
  for _ in $(seq "$1"); do running && return 0; sleep 2; done
  return 1
}
granted() { adb shell dumpsys package $CAB | tr -d '\r' | grep -q "android.permission.$1: granted=true"; }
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
adb shell dpm set-device-owner $MANAGER/.Admin

say "Pairing"
for n in $(seq "${REPEAT:-0}"); do
  adb shell am instrument -w -e class $CAB.RealAndroidTest $CAB.test/androidx.test.runner.AndroidJUnitRunner > /tmp/again.txt
  grep -q "^OK" /tmp/again.txt || { echo "Run $n of $REPEAT:"; cat /tmp/again.txt; }
done
adb shell am instrument -w -e class "$CAB.RealAndroidTest#pairsKeepsItsSecretReadsItsTripAndSendsWhatTheDriverDoes" \
  $CAB.test/androidx.test.runner.AndroidJUnitRunner | tee /tmp/paired.txt
grep -q "OK (1 test)" /tmp/paired.txt || fail "could not pair"

if [ "$SDK" -ge 30 ]; then
  say "Without location all the time, an update asks the driver to open the app"
  adb shell pm grant $CAB android.permission.POST_NOTIFICATIONS 2>/dev/null || true
  adb shell pm grant $CAB android.permission.ACCESS_FINE_LOCATION
  adb shell pm revoke $CAB android.permission.ACCESS_BACKGROUND_LOCATION
  adb shell input keyevent KEYCODE_HOME
  adb install -r $APK/debug/app-debug.apk
  asked() { adb shell dumpsys notification --noredact | tr -d '\r' | grep -q "Location stopped"; }
  for _ in $(seq 15); do asked && break; sleep 2; done
  asked || fail "nobody was asked to open the app"
  adb shell am start -W -n $CAB/.MainActivity
  wait_running 15 || fail "location did not start when the app was opened"
fi

say "Applying the company's policy"
adb shell am broadcast -n $MANAGER/.Apply | tee /tmp/policy.txt
grep -q "uninstallBlocked=true" /tmp/policy.txt || fail "uninstalling is not blocked"
if grep -q "=false" /tmp/policy.txt; then fail "a policy was not taken"; fi
for p in ACCESS_FINE_LOCATION ACCESS_BACKGROUND_LOCATION CAMERA; do granted $p || fail "$p was not granted"; done

say "Opening it: only the battery is still asked for"
adb shell am start -W -n $CAB/.MainActivity
wait_running 15 || fail "location did not start"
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
adb install -r $APK/debug/app-debug.apk
wait_running 30 || fail "location did not start after an update"

say "Restarting the tablet, without opening it"
adb reboot
adb wait-for-device
for _ in $(seq 120); do [ "$(adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ] && break; sleep 2; done
wait_running 90 || fail "location did not start after a restart"
granted ACCESS_BACKGROUND_LOCATION || fail "the permission was lost in a restart"

say "All held"
