#!/bin/bash
# Build UV-CORE (with relay mesh, repeater directory and key-up) against your local ATAK SDKs.
#
# Usage (Terminal on the Mac):
#   bash ~/Developer/TAK-UV-CORE-field/tools/build-uvcore-plus.sh          # every SDK found
#   bash ~/Developer/TAK-UV-CORE-field/tools/build-uvcore-plus.sh 5.8.0    # one version
#   bash ~/Developer/TAK-UV-CORE-field/tools/build-uvcore-plus.sh install  # build for the
#        ATAK version on the USB-connected phone, then adb install it
#
# APKs land in ~/Developer/atak-sdks/out/. A plugin only loads in the ATAK version it was
# built for, so build the one that matches the phone (Settings > About in ATAK).
set -uo pipefail

REPO="$(cd "$(dirname "$0")/.." && pwd)"
SDKS="${ATAK_SDKS:-$HOME/Developer/atak-sdks}"
OUT="$SDKS/out"
ANDROID_SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
mkdir -p "$OUT"

if JH=$(/usr/libexec/java_home -v 17 2>/dev/null); then
  export JAVA_HOME="$JH"
else
  echo "JDK 17 not found (/usr/libexec/java_home -v 17). Install it first." >&2
  exit 1
fi

sdk_dir_for() {   # 5.8.0 -> ~/Developer/atak-sdks/sdk-5.8.0.*/atak-civ-*
  local v="$1"
  ls -d "$SDKS"/sdk-"$v".*/atak-civ-* 2>/dev/null | head -1
}

phone_atak_version() {
  command -v adb >/dev/null || return 1
  adb get-state >/dev/null 2>&1 || return 1
  adb shell dumpsys package com.atakmap.app.civ 2>/dev/null \
    | sed -n 's/.*versionName=\([0-9]*\.[0-9]*\.[0-9]*\).*/\1/p' | head -1
}

build_one() {
  local v="$1" sdk
  sdk="$(sdk_dir_for "$v")"
  if [[ -z "$sdk" || ! -f "$sdk/main.jar" ]]; then
    echo "No ATAK $v SDK under $SDKS (expected sdk-$v.*/atak-civ-*/main.jar)." >&2
    return 1
  fi
  echo "===== ATAK $v  ($sdk)"
  mkdir -p "$REPO/app/libs/atak-civ"
  cp -f "$sdk/main.jar" "$sdk/android_keystore" "$REPO/app/libs/atak-civ/"
  [[ -f "$sdk/proguard-release-keep.txt" ]] && cp -f "$sdk/proguard-release-keep.txt" "$REPO/app/libs/atak-civ/"
  cat > "$REPO/local.properties" <<P
sdk.dir=$ANDROID_SDK
takdev.plugin=$sdk/atak-gradle-takdev.jar
atak.version=$v
P
  (cd "$REPO" && ./gradlew --no-daemon -q clean >/dev/null 2>&1)
  mkdir -p "$REPO/app/build" && cp -f "$sdk/android_keystore" "$REPO/app/build/android_keystore"
  (cd "$REPO" && ./gradlew --no-daemon -PlocalDev=true -Patak.version="$v" assembleCivDebug) \
      > "$OUT/uvcore-build-$v.log" 2>&1
  local rc=$?
  grep -E 'error:|BUILD ' "$OUT/uvcore-build-$v.log" | head -40
  if [[ $rc -ne 0 ]]; then
    echo "Build for $v failed. Full log: $OUT/uvcore-build-$v.log" >&2
    return $rc
  fi
  find "$REPO/app/build/outputs/apk" -name '*.apk' -exec cp -f {} "$OUT/" \;
  ls -1t "$OUT"/ATAK-Plugin-UVPro-*-"$v"-civ-debug.apk 2>/dev/null | head -1
}

case "${1:-all}" in
  install)
    v="$(phone_atak_version || true)"
    if [[ -z "${v:-}" ]]; then
      echo "No phone found over adb, or ATAK CIV is not installed on it." >&2
      exit 1
    fi
    echo "Phone runs ATAK $v"
    apk="$(build_one "$v" | tail -1)" || exit 1
    [[ -f "$apk" ]] || { echo "APK not found after build." >&2; exit 1; }
    adb install -r "$apk" && echo "Installed. In ATAK, accept the load-plugin prompt, then restart ATAK."
    ;;
  all)
    rc=0
    for d in "$SDKS"/sdk-*; do
      [[ -d "$d" ]] || continue
      v="$(basename "$d" | sed -E 's/^sdk-([0-9]+\.[0-9]+\.[0-9]+).*/\1/')"
      build_one "$v" || rc=1
    done
    exit $rc
    ;;
  *)
    build_one "$1"
    ;;
esac
