#!/usr/bin/env bash
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
kotlinc "$root/android/app/src/main/java/com/nativeautoposter/pro/nativeengine/AuthGate.kt" "$root/tests/android/NativeAuthHost.kt" -include-runtime -d "$work/auth.jar"
java -jar "$work/auth.jar"
