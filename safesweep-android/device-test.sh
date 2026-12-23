#!/usr/bin/env bash
# Run by CI inside a running emulator. Installs the app, grants what a user would grant, runs the tests.
set -uo pipefail
P=com.safesweep.app
mkdir -p device-test
./gradlew --no-daemon installDebug installDebugAndroidTest || exit 1
adb shell pm grant $P android.permission.READ_EXTERNAL_STORAGE || true
adb shell pm grant $P android.permission.WRITE_EXTERNAL_STORAGE || true
adb shell appops set --uid $P MANAGE_EXTERNAL_STORAGE allow || true
adb shell appops set $P GET_USAGE_STATS allow
adb logcat -c
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | tee device-test/result.txt
adb logcat -d -b crash > device-test/crash.txt
adb logcat -d > device-test/logcat.txt
adb pull /sdcard/Pictures/SafeSweepShots device-test/ || true
# Force the daily job to run once, as Android would.
adb shell cmd jobscheduler run -f $P 1
grep -q "^OK (" device-test/result.txt
