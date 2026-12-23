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
for f in $(find device-test -name "*.png" | sort); do
  python3 -c "import PIL" 2>/dev/null || pip install -q --break-system-packages pillow
  python3 -c "from PIL import Image;import sys;i=Image.open(sys.argv[1]).convert('RGB');i.thumbnail((540,1200));i.save('/tmp/s.jpg',quality=60)" $f
  echo "SHOT $(basename $f) $(base64 -w0 /tmp/s.jpg)"
done
# Force the daily job to run once, as Android would.
adb shell cmd jobscheduler run -f $P 1
grep -q "^OK (" device-test/result.txt
