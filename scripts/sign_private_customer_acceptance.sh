#!/usr/bin/env bash
# Owner-controlled private host only. Never upload plaintext APKs or key material.
set +x
set -euo pipefail
umask 077
fail(){ printf '%s\n' "$1" >&2; exit 1; }
[[ "${GITHUB_ACTIONS:-}" != true && -z "${CI:-}" ]] || fail "Private signing requires a controlled non-CI host."
[[ $# == 3 ]] || fail "Usage: bash sign_private_customer_acceptance.sh EXPECTED_SOURCE PRIVATE_BUILD_DIR PRIVATE_DELIVERY_DIR"
expected="$1"
[[ "$expected" =~ ^[a-f0-9]{40}$ ]] || fail "Expected exact source SHA."
[[ -d "$2" && ! -L "$2" && -d "$3" && ! -L "$3" ]] || fail "Private directories required."
input="$(cd "$2" && pwd -P)"
out="$(cd "$3" && pwd -P)"
case "$out/" in "$input/"*) fail "Delivery directory must be separate." ;; esac
case "$input/" in "$out/"*) fail "Build directory must be separate." ;; esac
[[ -z "$(find "$out" -mindepth 1 -maxdepth 1 -print -quit)" ]] || fail "Delivery directory must be empty."
for file in source.txt SHA256SUMS.txt TGPostOne-private-unsigned.apk badging.txt; do
  [[ -f "$input/$file" && ! -L "$input/$file" ]] || fail "Missing or unsafe private build input."
done
[[ "$(cat "$input/source.txt")" == "$expected" ]] || fail "Private build source mismatch."
[[ "$(wc -l < "$input/SHA256SUMS.txt")" == 1 ]] || fail "Unexpected checksum entries."
grep -Eq '^[a-f0-9]{64}  TGPostOne-private-unsigned\.apk$' "$input/SHA256SUMS.txt" || fail "Invalid checksum manifest."
(cd "$input" && sha256sum --check SHA256SUMS.txt >/dev/null) || fail "Unsigned APK checksum mismatch."
[[ "${DEV_APK_CERT_SHA256:-}" =~ ^[a-f0-9]{64}$ ]] || fail "Existing certificate pin required."
[[ -n "${DEV_APK_KEYSTORE_PATH:-}" && -f "$DEV_APK_KEYSTORE_PATH" && ! -L "$DEV_APK_KEYSTORE_PATH" ]] || fail "Existing private keystore required."
[[ -n "${DEV_APK_STORE_PASSWORD:-}" ]] || fail "Existing keystore password required."
[[ "${CUSTOMER_ARTIFACT_PASSWORD:-}" =~ ^[A-Za-z0-9_-]{24,128}$ && "$CUSTOMER_ARTIFACT_PASSWORD" != "$DEV_APK_STORE_PASSWORD" ]] || fail "Separate strong delivery password required."
[[ -n "${ANDROID_HOME:-}" ]] || fail "ANDROID_HOME not configured."
tools="$ANDROID_HOME/build-tools/35.0.0"
for tool in aapt zipalign apksigner; do [[ -x "$tools/$tool" ]] || fail "Android build tools missing."; done
command -v keytool >/dev/null && command -v 7z >/dev/null || fail "keytool and 7z required."
chmod 700 "$out"
tmp="$(mktemp -d "${TMPDIR:-/tmp}/tgpostone-private-sign.XXXXXXXX")"
trap 'rm -rf -- "$tmp"' EXIT
mkdir "$tmp/payload"
payload="$tmp/payload"
apk="$input/TGPostOne-private-unsigned.apk"
# Pin the existing key before signing. Never create or import a new key.
keytool -exportcert -alias native-review -storetype PKCS12 -keystore "$DEV_APK_KEYSTORE_PATH" -storepass:env DEV_APK_STORE_PASSWORD -file "$tmp/cert.der" >/dev/null 2>&1 || fail "Existing certificate export failed."
[[ "$(sha256sum "$tmp/cert.der" | cut -d' ' -f1)" == "$DEV_APK_CERT_SHA256" ]] || fail "Existing certificate pin mismatch."
"$tools/aapt" dump badging "$apk" >"$tmp/unsigned-badging.txt"
cmp "$input/badging.txt" "$tmp/unsigned-badging.txt" >/dev/null || fail "Unsigned metadata mismatch."
grep -Eq "^package: name='com\.nativeautoposter\.pro\.customer' versionCode='34' versionName='11\.2\.3-customer-candidate'([[:space:]]|$)" "$tmp/unsigned-badging.txt" || fail "Unexpected package/version."
grep -Fxq "application-label:'TGPostOne'" "$tmp/unsigned-badging.txt" || fail "Unexpected application label."
grep -Fxq "sdkVersion:'26'" "$tmp/unsigned-badging.txt" || fail "Unexpected minimum SDK."
grep -Fxq "targetSdkVersion:'35'" "$tmp/unsigned-badging.txt" || fail "Unexpected target SDK."
if grep -q '^application-debuggable' "$tmp/unsigned-badging.txt"; then fail "Debuggable APK rejected."; fi
if "$tools/apksigner" verify "$apk" >/dev/null 2>&1; then fail "Unexpected signed input."; fi
"$tools/zipalign" -c -P 16 4 "$apk"
"$tools/apksigner" sign --ks "$DEV_APK_KEYSTORE_PATH" --ks-type PKCS12 --ks-key-alias native-review --ks-pass env:DEV_APK_STORE_PASSWORD --key-pass env:DEV_APK_STORE_PASSWORD --out "$payload/TGPostOne-private-acceptance.apk" "$apk"
unset DEV_APK_STORE_PASSWORD
"$tools/zipalign" -c -P 16 4 "$payload/TGPostOne-private-acceptance.apk"
"$tools/apksigner" verify --verbose --print-certs "$payload/TGPostOne-private-acceptance.apk" >"$payload/certificates.txt"
grep -Eq '^Verified using v2 scheme .*: true[[:space:]]*$' "$payload/certificates.txt" || fail "APK signature v2 verification failed."
[[ "$(grep -Ec '^Signer #[0-9]+ certificate SHA-256 digest:' "$payload/certificates.txt")" == 1 ]] || fail "Unexpected signer count."
actual="$(sed -n 's/^Signer #1 certificate SHA-256 digest:[[:space:]]*//p' "$payload/certificates.txt" | tr -d ':\r' | tr '[:upper:]' '[:lower:]')"
[[ "$actual" == "$DEV_APK_CERT_SHA256" ]] || fail "Signed APK certificate mismatch."
"$tools/aapt" dump badging "$payload/TGPostOne-private-acceptance.apk" >"$payload/badging.txt"
cmp "$tmp/unsigned-badging.txt" "$payload/badging.txt" >/dev/null || fail "Signed metadata mismatch."
cp "$input/source.txt" "$payload/source.txt"
cp "$input/SHA256SUMS.txt" "$payload/unsigned-SHA256SUMS.txt"
printf '%s\n' 'Private acceptance only. Not production. Keep credentials and this APK private.' >"$payload/README.txt"
(cd "$payload" && sha256sum TGPostOne-private-acceptance.apk >SHA256SUMS.txt)
# Header encryption protects filenames too. 7z password may be visible to other
# local processes, so the host must be exclusively controlled by the owner.
(cd "$payload" && 7z a -t7z -mhe=on -p"$CUSTOMER_ARTIFACT_PASSWORD" "$tmp/acceptance.7z" ./* >/dev/null)
7z t -p"$CUSTOMER_ARTIFACT_PASSWORD" "$tmp/acceptance.7z" >/dev/null
unset CUSTOMER_ARTIFACT_PASSWORD
mv "$tmp/acceptance.7z" "$out/TGPostOne-private-acceptance.7z"
(cd "$out" && sha256sum TGPostOne-private-acceptance.7z >SHA256SUMS.txt)
printf '%s\n' 'Encrypted private acceptance archive prepared. No production release or upload.'
