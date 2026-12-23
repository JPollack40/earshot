#!/usr/bin/env bash
# Runs the upgrade test on the emulator that .github/workflows/emulator.yml started (from the repo's root).
set -euo pipefail
mkdir -p results
trap 'adb logcat -d > results/logcat.txt || true' EXIT
version=$(sed -n 's/.*const val VERSION = \([0-9]*\).*/\1/p' android/app/src/main/java/com/earshot/app/data/db/AppDatabase.kt)
python3 android/tools/emulator/upgrade_test.py \
  --old old/earshot-1.0.0.apk \
  --new android/app/build/outputs/apk/release/app-release.apk \
  --version "$version" --out results
