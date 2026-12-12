#!/usr/bin/env bash
# Private owner acceptance ONLY. No public artifacts, no signing, no credentials in arguments.
# Invoke with bash; use a disposable owner-controlled checkout and an external private output directory.
set +x
set -euo pipefail
umask 077
fail(){ printf '%s\n' "$1" >&2; exit 1; }
[[ "${GITHUB_ACTIONS:-}" != true && -z "${CI:-}" ]] || fail "Use a controlled non-CI build host."
[[ $# == 2 ]] || fail "Usage: bash scripts/build_private_customer_acceptance.sh EXPECTED_SOURCE PRIVATE_OUTPUT_DIRECTORY"
expected="$1"
[[ "$expected" =~ ^[a-f0-9]{40}$ ]] || fail "Expected exact commit SHA."
root="$(git rev-parse --show-toplevel)"
cd "$root"
[[ "$(git rev-parse HEAD)" == "$expected" ]] || fail "Source commit mismatch."
[[ -z "$(git status --porcelain --untracked-files=normal)" ]] || fail "Checkout has changes."
# Ignored outputs are not covered by git status. A private build must not reuse
# an old APK or generated BuildConfig from another credential configuration.
for d in android/app/build android/build android/.gradle; do
  [[ ! -e "$d" && ! -L "$d" ]] || fail "Use a fresh disposable Android checkout without previous build outputs."
done
[[ "${TGPOSTONE_PRIVATE_LOGIN_ACCEPTANCE:-}" == true ]] || fail "Private login not explicitly selected."
[[ "${TGPOSTONE_TELEGRAM_API_ID:-}" =~ ^[1-9][0-9]{0,9}$ ]] || fail "Product API ID missing or invalid."
[[ "${TGPOSTONE_TELEGRAM_API_HASH:-}" =~ ^[0-9a-fA-F]{32}$ ]] || fail "Product API configuration missing or invalid."
case "${TGPOSTONE_PRIVATE_OWNED_TEXT_ACCEPTANCE:-false}" in
 true) [[ "${TGPOSTONE_PRIVATE_OWNED_TEXT_CHAT_ID:-}" =~ ^-[1-9][0-9]{0,18}$ ]] || fail "Pinned owner test channel missing." ;;
 false) [[ -z "${TGPOSTONE_PRIVATE_OWNED_TEXT_CHAT_ID+x}" ]] || fail "Unexpected test channel." ;;
 *) fail "Invalid private text setting." ;;
esac
case "${TGPOSTONE_PRIVATE_OWNED_ONCE_ACCEPTANCE:-false}" in
 true) [[ "${TGPOSTONE_PRIVATE_OWNED_TEXT_ACCEPTANCE:-false}" == true ]] || fail "Private once needs pinned text acceptance." ;;
 false) ;;
 *) fail "Invalid private once setting." ;;
esac
command -v gradle >/dev/null || fail "Install reviewed Gradle 8.10.2."
command -v python3 >/dev/null || fail "Python 3 required."
[[ -n "${ANDROID_HOME:-}" ]] || fail "ANDROID_HOME not configured."
tools="$ANDROID_HOME/build-tools/35.0.0"
[[ -x "$tools/aapt" && -x "$tools/zipalign" && -x "$tools/apksigner" ]] || fail "Android build tools missing."
[[ -d "$2" && ! -L "$2" ]] || fail "Create a private output directory outside this checkout."
out="$(cd "$2" && pwd -P)"
case "$out/" in "$root/"*) fail "Output must be outside source checkout." ;; esac
[[ -z "$(find "$out" -mindepth 1 -maxdepth 1 -print -quit)" ]] || fail "Output directory must be empty."
chmod 700 "$out"
[[ -z "${GRADLE_USER_HOME:-}" ]] || fail "Unset GRADLE_USER_HOME; use isolated build cache."
cache="$(mktemp -d "${TMPDIR:-/tmp}/tgpostone-private-gradle.XXXXXXXX")"
trap 'rm -rf -- "$cache"' EXIT
export GRADLE_USER_HOME="$cache"
# Reuse only prebuilt generated TDLib whose pins/checksums Gradle validates.
# Do not pass API credentials to the TDLib builder, download tooling or any public CI.
[[ -f android/app/generated/tdlib/PROVENANCE.txt && -f android/app/generated/tdlib/SHA256SUMS.txt ]] || fail "Build reviewed pinned TDLib first, without private credentials."
printf '%s\n' "Building private customer acceptance; output is unsigned and confidential."
(
 cd android
 gradle -PnativeTdlib=true :app:assembleCustomerCandidate :app:lintCustomerCandidate :app:testCustomerCandidateUnitTest --no-daemon --no-build-cache --no-configuration-cache >"$out/private-build.log" 2>&1
) || fail "Private build failed. Review private log locally; do not upload it."
unset TGPOSTONE_TELEGRAM_API_ID TGPOSTONE_TELEGRAM_API_HASH TGPOSTONE_PRIVATE_LOGIN_ACCEPTANCE TGPOSTONE_PRIVATE_OWNED_TEXT_ACCEPTANCE TGPOSTONE_PRIVATE_OWNED_TEXT_CHAT_ID TGPOSTONE_PRIVATE_OWNED_ONCE_ACCEPTANCE
shopt -s nullglob
apks=(android/app/build/outputs/apk/customerCandidate/*-unsigned.apk)
[[ "${#apks[@]}" == 1 ]] || fail "Expected exactly one unsigned candidate."
"$tools/aapt" dump badging "${apks[0]}" >"$out/badging.txt"
grep -Fq "package: name='com.nativeautoposter.pro.customer'" "$out/badging.txt" || fail "Package mismatch."
if grep -q '^application-debuggable' "$out/badging.txt"; then fail "Debuggable candidate rejected."; fi
if "$tools/apksigner" verify "${apks[0]}" >/dev/null 2>&1; then fail "Unexpected signed input."; fi
python3 scripts/verify_tdlib_apk.py "${apks[0]}" >"$out/native-verification.txt"
"$tools/zipalign" -c -P 16 4 "${apks[0]}"
cp "${apks[0]}" "$out/TGPostOne-private-unsigned.apk"
printf '%s\n' "$expected" >"$out/source.txt"
(cd "$out" && sha256sum TGPostOne-private-unsigned.apk >SHA256SUMS.txt)
printf '%s\n' "Private unsigned APK prepared. Sign locally with the existing pinned acceptance key. Never upload this APK, log, generated BuildConfig, or checkout to a public service."
