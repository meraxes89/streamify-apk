#!/usr/bin/env bash
# Tier 1 emulator journeys (see .github/workflows/_ci-emulator.yml).
#
# This lives in a file invoked as a single `bash scripts/...` line because
# reactivecircus/android-emulator-runner splits `script:` into lines and runs
# each with a fresh `sh -c` (no shell-variable persistence across lines, and
# multi-line compound commands break) — upstream issue #391.
set -x
set -e

APP_APK=$(find androidApp/build/outputs/apk/ciMinified -name "*universal*.apk" | head -n 1)
if [ -z "$APP_APK" ]; then
  APP_APK=$(find androidApp/build/outputs/apk/ciMinified -name "*x86_64*.apk" | head -n 1)
fi
if [ -z "$APP_APK" ]; then
  APP_APK=$(find androidApp/build/outputs/apk/ciMinified -name "*.apk" | head -n 1)
fi
TEST_APK=$(find androidApp/build/outputs/apk/androidTest/ciMinified -name "*.apk" | head -n 1)
if [ -z "$TEST_APK" ]; then
  TEST_APK=$(find androidApp/build/outputs/androidTest/ciMinified -name "*.apk" | head -n 1)
fi
echo "app=$APP_APK test=$TEST_APK"
test -n "$APP_APK" && test -n "$TEST_APK"

adb install -r -t "$APP_APK"
adb install -r -t "$TEST_APK"
adb logcat -c

set +e
adb shell am instrument -w -r com.streamify.app.test/androidx.test.runner.AndroidJUnitRunner > instrument.log 2>&1
INSTR_RC=$?
adb shell am start -W -a android.intent.action.VIEW -d "streamify://blend/invalid" com.streamify.app > deep-link.log 2>&1
START_RC=$?
set -e

cat instrument.log
cat deep-link.log
sleep 2
adb logcat -d > logcat.txt
python3 scripts/check_logcat.py logcat.txt

if [ "$INSTR_RC" -ne 0 ] || grep -q "FAILURES!!!" instrument.log; then
  echo "FAIL: instrumentation failures in ciMinified journeys (rc=$INSTR_RC)"
  exit 1
fi
grep -q "^OK (" instrument.log || { echo "FAIL: no OK summary from instrumentation"; exit 1; }
if [ "$START_RC" -ne 0 ] || grep -q "^Error:" deep-link.log; then
  echo "FAIL: deep-link am start failed (rc=$START_RC)"
  exit 1
fi
