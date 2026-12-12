#!/usr/bin/env bash
# CI only: no Telegram credentials, no third-party prebuilt binaries.
set -euo pipefail
root=$(cd "$(dirname "$0")/.." && pwd)
: "${ANDROID_HOME:?Android SDK required}"
ndk=28.2.13676358
cmake=3.22.1
td=13dc0eb1222c037858df722cb0141ec436bb23b2
ssl=938b2b47eb2a7c2d12fd0f23aa14b560249883ca
# Default invocation remains the original two-ABI build. The private workflow
# may build each ABI independently, with smaller non-debug linker inputs.
abis="${1:-arm64-v8a x86_64}"
case "$abis" in "arm64-v8a x86_64"|arm64-v8a|x86_64) ;; *) echo "Unsupported ABI selection" >&2; exit 2;; esac
profile=upstream-relwithdebinfo
if [[ "$abis" != "arm64-v8a x86_64" ]]; then profile=release-o2; fi
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export CMAKE_BUILD_PARALLEL_LEVEL=2
export ANDROID_NDK_ROOT="$ANDROID_HOME/ndk/$ndk"
export PATH="$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin:$ANDROID_HOME/cmake/$cmake/bin:$PATH"
fetch_exact() {
    git init -q "$2"
    git -C "$2" remote add origin "$1"
    git -C "$2" fetch --depth=1 origin "$3"
    git -C "$2" checkout --detach FETCH_HEAD
    test "$(git -C "$2" rev-parse HEAD)" = "$3"
}
fetch_exact https://github.com/tdlib/td.git "$work/td" "$td"
fetch_exact https://github.com/openssl/openssl.git "$work/openssl" "$ssl"
for abi in $abis; do
    case "$abi" in arm64-v8a) target=android-arm64;; x86_64) target=android-x86_64;; esac
    mkdir "$work/build-$abi"
    (
        cd "$work/build-$abi"
        "$work/openssl/Configure" "$target" no-shared no-tests -U__ANDROID_API__ -D__ANDROID_API__=26 --prefix="$work/ssl/$abi" --libdir=lib
        make -j2 build_libs
        make install_dev
    )
done
# The selected ABI build uses O2 without debug information, rather than
# generating large debug sections that are stripped from delivery anyway.
# Keep a distinct provenance profile and fail if the expected upstream line changes.
if [[ "$profile" == release-o2 ]]; then
    python3 - "$work/td/example/android/build-tdlib.sh" <<'PY'
import pathlib, sys
p = pathlib.Path(sys.argv[1])
s = p.read_text()
old = '-DCMAKE_BUILD_TYPE=RelWithDebInfo'
assert s.count(old) == 1, 'Unexpected pinned upstream build configuration'
p.write_text(s.replace(old, '-DCMAKE_BUILD_TYPE=Release -DCMAKE_CXX_FLAGS_RELEASE="-O2 -DNDEBUG" -DCMAKE_C_FLAGS_RELEASE="-O2 -DNDEBUG"'))
PY
fi
# Official upstream generator, Java wrapper and JNI from the same immutable source commit.
(
    cd "$work/td/example/android"
    bash build-tdlib.sh "$ANDROID_HOME" "$ndk" "$work/ssl" c++_static Java 26 "$abis"
)
out="$root/android/app/generated/tdlib"
rm -rf "$out.new"
mkdir -p "$out.new"
cp -r "$work/td/example/android/tdlib/java" "$out.new/"
mkdir -p "$out.new/libs"
for abi in $abis; do
    mkdir -p "$out.new/libs/$abi"
    cp "$work/td/example/android/tdlib/libs/$abi/libtdjni.so" "$out.new/libs/$abi/"
    "$ANDROID_NDK_ROOT/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-debug "$out.new/libs/$abi/libtdjni.so"
done
cp "$work/td/LICENSE_1_0.txt" "$out.new/TDLIB-LICENSE.txt"
cp "$work/openssl/LICENSE.txt" "$out.new/OPENSSL-LICENSE.txt"
printf 'TDLib=%s\nOpenSSL=%s\nNDK=%s\nCMake=%s\nAPI=26\nABI=%s\n' "$td" "$ssl" "$ndk" "$cmake" "${abis// /,}" > "$out.new/PROVENANCE.txt"
if [[ "$profile" == release-o2 ]]; then printf 'BUILD=%s\n' "$profile" >> "$out.new/PROVENANCE.txt"; fi
(cd "$out.new" && find java libs -type f -print0 | sort -z | xargs -0 sha256sum > SHA256SUMS.txt && sha256sum -c SHA256SUMS.txt)
rm -rf "$out"
mv "$out.new" "$out"
