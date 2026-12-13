#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
K=android/app/src/main/java/com/nativeautoposter/pro/nativeengine
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
kotlinc "$K/OwnerPostRecord.kt" "$K/OwnerPostHistory.kt" "$K/OwnerScheduleControl.kt" "$K/ProjectPostLedger.kt" tests/android/ProjectPostLedgerHost.kt -include-runtime -d "$TMP/ledger.jar"
java -jar "$TMP/ledger.jar"
