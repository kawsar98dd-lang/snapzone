#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
K=android/app/src/main/java/com/nativeautoposter/pro/nativeengine
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
kotlinc "$K/OwnerPostRecord.kt" "$K/OwnerPostHistory.kt" "$K/OwnerScheduleControl.kt" "$K/ProjectPostLedger.kt" "$K/OwnerMediaRules.kt" "$K/ProjectMediaRules.kt" "$K/ProjectReviewRules.kt" "$K/AccountRegistry.kt" "$K/RegistryState.kt" "$K/CommercialOperationRules.kt" "$K/CommercialContentRules.kt" "$K/DestinationPermission.kt" "$K/CommercialLogoutProof.kt" "$K/LiveChatSnapshot.kt" tests/android/ProjectMediaReviewHost.kt -include-runtime -d "$TMP/rules.jar"
java -jar "$TMP/rules.jar"
