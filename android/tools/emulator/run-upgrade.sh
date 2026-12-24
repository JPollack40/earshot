#!/usr/bin/env bash
# Needs OLD_DB_VERSION (11 or 18) and old/earshot-old.apk. Runs the upgrade test on the emulator that .github/workflows/emulator.yml started (from the repo's root).
set -euo pipefail
mkdir -p results
# On a failure, Earshot's own log lines go in the job's log too (everything in it is made up).
finish() {
  code=$?
  adb logcat -d > results/logcat.txt || true
  if [[ $code != 0 ]]; then
    echo "== Earshot's log"
    grep -E "Earshot|LibrarySafety|AndroidRuntime|MediaSession" results/logcat.txt | tail -150 || true
  fi
}
trap finish EXIT
version=$(sed -n 's/.*const val VERSION = \([0-9]*\).*/\1/p' android/app/src/main/java/com/earshot/app/data/db/AppDatabase.kt)
python3 android/tools/emulator/upgrade_test.py \
  --from "$OLD_DB_VERSION" --old old/earshot-old.apk \
  --new android/app/build/outputs/apk/release/app-release.apk \
  --version "$version" --out results
