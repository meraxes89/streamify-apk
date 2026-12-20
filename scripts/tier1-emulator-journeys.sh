#!/usr/bin/env bash
# Emulator journeys on the ciMinified APK (see .github/workflows/_ci-emulator.yml).
#
# This lives in a file invoked as a single `bash scripts/...` line because
# reactivecircus/android-emulator-runner splits `script:` into lines and runs
# each with a fresh `sh -c` (no shell-variable persistence across lines, and
# multi-line compound commands break) — upstream issue #391.
#
# Usage: tier1-emulator-journeys.sh [tier1|tier2]
#   tier1  smoke subset (class filter: launch smoke, journeys, all-screens
#          smoke, critical flows)
#   tier2  full androidTest suite on the minified APK (no class filter)
set -x
set -e

SUITE="${1:-tier1}"
case "$SUITE" in
  tier1)
    INSTR_ARGS="-e class com.maxrave.simpmusic.LaunchSmokeTest,com.maxrave.simpmusic.Tier1JourneysTest,com.maxrave.simpmusic.tier1.Tier1ScreensSmokeTest,com.maxrave.simpmusic.tier1.Tier1CriticalFlowsTest"
    ;;
  tier2)
    INSTR_ARGS=""
    ;;
  *)
    echo "FAIL: unknown suite '$SUITE' (expected tier1|tier2)"
    exit 1
    ;;
esac
echo "suite=$SUITE instrument_args=$INSTR_ARGS"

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
# INSTR_ARGS is either empty (tier2: all classes) or a single -e class
# filter (tier1); word splitting is intended.
# shellcheck disable=SC2086
adb shell am instrument -w -r $INSTR_ARGS com.streamify.app.test/androidx.test.runner.AndroidJUnitRunner > instrument.log 2>&1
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
  echo "FAIL: instrumentation failures in ciMinified suite ($SUITE, rc=$INSTR_RC)"
  exit 1
fi
grep -q "^OK (" instrument.log || { echo "FAIL: no OK summary from instrumentation"; exit 1; }
if [ "$START_RC" -ne 0 ] || grep -q "^Error:" deep-link.log; then
  echo "FAIL: deep-link am start failed (rc=$START_RC)"
  exit 1
fi
