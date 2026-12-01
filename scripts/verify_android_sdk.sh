#!/usr/bin/env bash
# Run after setup-android; fail before Gradle if the SDK is missing.
set -euo pipefail
fail() { printf 'Android SDK preflight: %s\n' "$*" >&2; exit 1; }
command -v sdkmanager >/dev/null || fail 'sdkmanager not on PATH; check Setup Android SDK step'
root="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
[[ -n "$root" && -d "$root" ]] || fail 'ANDROID_HOME / ANDROID_SDK_ROOT missing or invalid'
if [[ -n "${ANDROID_HOME:-}" && -n "${ANDROID_SDK_ROOT:-}" ]]; then
  [[ "$(realpath "$ANDROID_HOME")" == "$(realpath "$ANDROID_SDK_ROOT")" ]] || fail 'ANDROID_HOME and ANDROID_SDK_ROOT disagree'
fi
[[ -s "$root/platforms/android-35/android.jar" ]] || fail 'platforms;android-35 not installed'
for tool in aapt apksigner zipalign; do
  [[ -x "$root/build-tools/35.0.0/$tool" ]] || fail "build-tools;35.0.0 missing $tool"
done
sdkmanager --version
# Persist consistent root for later Gradle and signing steps on GitHub Actions.
if [[ -n "${GITHUB_ENV:-}" ]]; then
  printf 'ANDROID_HOME=%s\nANDROID_SDK_ROOT=%s\n' "$root" "$root" >> "$GITHUB_ENV"
fi
printf 'Android SDK preflight OK: API 35 / Build Tools 35.0.0\n'
