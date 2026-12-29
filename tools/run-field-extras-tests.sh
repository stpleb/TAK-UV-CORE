#!/bin/bash
# Off-device tests for the relay mesh and repeater directory (plain JDK, no Android, no SDK).
#   bash tools/run-field-extras-tests.sh
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SRC="$ROOT/app/src/main/java/com/uvpro/plugin"
OUT="$(mktemp -d)"
trap 'rm -rf "$OUT"' EXIT
javac -nowarn -d "$OUT" \
  "$SRC/ax25/Ax25Frame.java" "$SRC/relay/Ax25Path.java" "$SRC/relay/RelayMeshCore.java" \
  "$SRC/repeater/MiniJson.java" "$SRC/repeater/RepeaterRecord.java" \
  "$SRC/repeater/RepeaterParsers.java" "$SRC/repeater/RepeaterQuery.java" \
  "$SRC/repeater/RegionCatalog.java" \
  "$SRC/audio/SbcMonoEncoder.java" "$SRC/audio/RadioAudioFramer.java" "$SRC/audio/VoiceLevel.java" \
  "$ROOT/tools/tests/RadioAudioTest.java" \
  "$ROOT/tools/tests/RelayMeshTest.java" "$ROOT/tools/tests/RepeaterTest.java"
java -cp "$OUT" RelayMeshTest
java -cp "$OUT" RepeaterTest
java -cp "$OUT" RadioAudioTest
