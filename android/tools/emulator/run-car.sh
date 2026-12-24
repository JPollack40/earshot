#!/usr/bin/env bash
# Runs the car tests on the emulator that .github/workflows/emulator.yml started (from the repo's root).
set -euo pipefail
mkdir -p results
trap 'adb logcat -d > results/logcat.txt || true' EXIT
out=android/app/build/outputs/apk
adb install -r -g "$out/emulatortest/app-emulatortest.apk"
adb install -r -g "$out/androidTest/emulatortest/app-emulatortest-androidTest.apk"
adb shell am instrument -w com.jpollack.earshot.emulatortest.test/androidx.test.runner.AndroidJUnitRunner | tee results/car.txt
# "am instrument" reports success even when tests fail, so read its answer: every test ran and passed.
grep -Eq '^OK \([1-9][0-9]* tests?\)' results/car.txt || { echo "::error::Car tests failed (see above)"; exit 1; }
