#!/usr/bin/env bash
# Run the full suite, retry only the observed pre-test package service crash.
set -euo pipefail
expected="${1:-}"
[[ "$expected" == 4096 || "$expected" == 16384 ]] || exit 2
root="$(cd "$(dirname "$0")/.." && pwd)"
cd "$root"
evidence="$root/android/app/build/reports/security/device-$expected"
mkdir -p "$evidence"
ready(){
    local consecutive=0
    for ((i=0;i<60;i++)); do
        if [[ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" == 1 ]] &&
           [[ "$(timeout 10 adb shell getconf PAGE_SIZE 2>/dev/null | tr -d '\r')" == "$expected" ]] &&
           timeout 10 adb shell cmd package path android 2>/dev/null | grep -q '^package:'; then
            consecutive=$((consecutive+1))
            if [[ "$consecutive" == 3 ]]; then return 0; fi
        else
            consecutive=0
        fi
        sleep 5
    done
    return 1
}
for attempt in 1 2; do
    if ! ready; then
        adb logcat -d -t 500 >"$evidence/readiness-$attempt.log" 2>&1 || true
        echo "Emulator package service did not stabilize" >&2
        exit 1
    fi
    log="$evidence/instrumentation-$attempt.log"
    if (cd android && gradle -PnativeTdlib=true :app:connectedDebugAndroidTest --no-daemon) >"$log" 2>&1; then
        cat "$log"
        # Require actual completed tests rather than a zero-test successful command.
        if ! grep -Eq '(Finished|Executed) [1-9][0-9]* tests? on|Tests [1-9][0-9]* completed' "$log"; then
            echo "No nonzero completed instrumentation count in output" >&2
            exit 1
        fi
        exit 0
    fi
    cat "$log"
    adb logcat -d -t 1000 >"$evidence/logcat-$attempt.log" 2>&1 || true
    if [[ -d android/app/build/outputs/androidTest-results ]]; then
        mkdir -p "$evidence/attempt-$attempt"
        cp -a android/app/build/outputs/androidTest-results/. "$evidence/attempt-$attempt/"
    fi
    # Never retry assertion failures, native crashes or tests that actually ran.
    if [[ "$attempt" != 1 ]] ||
       ! grep -Eq 'Finished 0 tests on' "$log" ||
       ! grep -Fq 'Exception thrown during onBeforeAll invocation of plugin AndroidTestApkInstallerPlugin' "$log" ||
       ! grep -Fq 'Failure calling service package: Broken pipe' "$log" ||
       grep -Eq 'AssertionError|(^|[[:space:]])[1-9][0-9]* tests? failed' "$log"; then
        exit 1
    fi
    echo "Observed package-manager installation crash before any tests; retrying once after recovery."
    timeout 60 adb wait-for-device
    sleep 15
done
exit 1
