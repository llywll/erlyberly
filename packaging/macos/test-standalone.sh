#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
PACKAGER="$ROOT/packaging/macos/package-standalone.sh"
TMP=$(mktemp -d "${TMPDIR:-/tmp}/erlyberly-standalone-test.XXXXXX")
trap 'rm -rf "$TMP"' EXIT INT TERM

show_captured_output() {
    if [ -s "$TMP/command.out" ]; then
        echo "--- captured stdout ---" >&2
        cat "$TMP/command.out" >&2
    fi
    if [ -s "$TMP/command.err" ]; then
        echo "--- captured stderr ---" >&2
        cat "$TMP/command.err" >&2
    fi
}

fail() {
    echo "FAIL: $*" >&2
    show_captured_output
    exit 1
}

assert_fails() {
    if "$@" >"$TMP/command.out" 2>"$TMP/command.err"; then
        fail "command unexpectedly succeeded: $*"
    fi
}

assert_exit_status() {
    expected_status=$1
    shift
    if "$@" >"$TMP/command.out" 2>"$TMP/command.err"; then
        fail "command unexpectedly succeeded: $*"
    else
        actual_status=$?
    fi
    [ "$actual_status" -eq "$expected_status" ] \
        || fail "expected exit status $expected_status, got $actual_status: $*"
}

assert_diagnostic() {
    grep -Fqi -- "$1" "$TMP/command.out" "$TMP/command.err" \
        || fail "missing diagnostic containing '$1'"
}

[ -x "$PACKAGER" ] || fail "missing executable packager: $PACKAGER"

FIXTURE="$TMP/source runtime 中文"
JDK="$FIXTURE/jdk"
ERLANG="$FIXTURE/erlang"
JAR="$FIXTURE/app.jar"
ZIP="$TMP/output/erlyberly-0.7.0-macos-x86_64-standalone.zip"
mkdir -p "$JDK/Contents/Home/bin" "$JDK/Contents/Home/legal" \
    "$ERLANG/bin" "$ERLANG/lib/erlang/bin" "$ERLANG/lib/erlang/erts-11.2.2.8/bin" \
    "$(dirname "$JAR")" "$(dirname "$ZIP")"

cat >"$JDK/Contents/Home/bin/java" <<'EOF'
#!/bin/sh
if [ "${1:-}" = "-version" ]; then
    echo 'openjdk version "25.0.0"' >&2
    exit 0
fi
[ -z "${JAVA_MARKER:-}" ] || printf '%s\n' "$@" >"$JAVA_MARKER"
EOF
cat >"$ERLANG/bin/erl" <<'EOF'
#!/bin/sh
printf '23'
EOF
cat >"$ERLANG/lib/erlang/bin/erl" <<'EOF'
#!/bin/sh
ROOTDIR="/build/machine/absolute/erlang"
printf '23'
EOF
cat >"$ERLANG/lib/erlang/erts-11.2.2.8/bin/erlexec" <<'EOF'
#!/bin/sh
RUNTIME_ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd -P)
printf '%s\n' "$RUNTIME_ROOT" >"$RUNTIME_ROOT/.erlexec-relocation-proof"
if [ "${FAIL_RELOCATED_OTP:-0}" = 1 ]; then
    echo 'relocated OTP dylib failure' >&2
    exit 9
fi
case "$*" in
    *otp_release*) printf '23' ;;
esac
EOF
printf 'fixture jar\n' >"$JAR"
printf 'fixture license\n' >"$JDK/Contents/Home/legal/LICENSE"
printf 'fixture copyright\n' >"$ERLANG/lib/erlang/COPYRIGHT"
chmod 755 "$JDK/Contents/Home/bin/java" "$ERLANG/bin/erl" \
    "$ERLANG/lib/erlang/bin/erl" "$ERLANG/lib/erlang/erts-11.2.2.8/bin/erlexec"

package_to() {
    "$PACKAGER" --jar "$JAR" --version 0.7.0 --jdk-home "$JDK" \
        --erlang-home "$ERLANG" --git-head test-head --output "$1"
}

package() {
    package_to "$ZIP"
}

assert_fails "$PACKAGER"
assert_diagnostic "Usage:"
package
[ -f "$ZIP" ] || fail "ZIP was not created"

EXTRACT="$TMP/extracted runtime 中文"
mkdir -p "$EXTRACT"
EXTRACT=$(CDPATH= cd -- "$EXTRACT" && pwd -P)
unzip -q "$ZIP" -d "$EXTRACT"
NAME=erlyberly-0.7.0-macos-x86_64
BUNDLE="$EXTRACT/$NAME"
LAUNCHER="$BUNDLE/启动 erlyberly.command"
WRAPPER="$BUNDLE/runtime/erlang/bin/erl"

[ -x "$LAUNCHER" ] || fail "launcher lost executable permission"
[ -f "$BUNDLE/app/erlyberly-web-0.7.0.jar" ] || fail "JAR missing"
[ -x "$BUNDLE/runtime/jdk/Contents/Home/bin/java" ] || fail "bundled Java missing"
[ -f "$BUNDLE/runtime/jdk/Contents/Home/legal/LICENSE" ] || fail "JDK license missing"
[ -f "$BUNDLE/runtime/erlang/lib/erlang/COPYRIGHT" ] || fail "Erlang license missing"
[ -f "$BUNDLE/build-manifest.txt" ] || fail "manifest missing"
grep -q '^git_head=test-head$' "$BUNDLE/build-manifest.txt" \
    || fail "manifest missing Git HEAD propagation"
if grep -q '/build/machine/absolute/erlang' "$WRAPPER"; then
    fail "Erlang wrapper retained source absolute path"
fi
RELOCATION_PROOF="$BUNDLE/runtime/erlang/lib/erlang/.erlexec-relocation-proof"
rm -f "$RELOCATION_PROOF"
[ "$("$WRAPPER" -noshell -eval 'io:format("~s", [erlang:system_info(otp_release)]), halt().')" = "23" ] \
    || fail "relocated Erlang wrapper failed"
[ -f "$RELOCATION_PROOF" ] || fail "relocated Erlang wrapper did not execute extracted erlexec"
[ "$(cat "$RELOCATION_PROOF")" = "$BUNDLE/runtime/erlang/lib/erlang" ] \
    || fail "relocated Erlang wrapper executed erlexec outside the extracted runtime"

JAVA_MARKER="$TMP/java-invocation.txt"
for PORT in 0 65536 abc; do
    rm -f "$JAVA_MARKER"
    assert_fails env JAVA_MARKER="$JAVA_MARKER" ERLYBERLY_PORT="$PORT" "$LAUNCHER"
    assert_diagnostic "ERLYBERLY_PORT"
    [ ! -e "$JAVA_MARKER" ] || fail "invalid port $PORT invoked Java"
done

rm -f "$JAVA_MARKER"
if ! env JAVA_MARKER="$JAVA_MARKER" ERLYBERLY_PORT=18080 ERLYBERLY_NO_BROWSER=1 \
    "$LAUNCHER" >"$TMP/command.out" 2>"$TMP/command.err"; then
    fail "valid-port launcher invocation failed"
fi
[ -f "$JAVA_MARKER" ] || fail "valid-port launcher invocation did not reach Java"
grep -Fx -- '-jar' "$JAVA_MARKER" >/dev/null || fail "launcher did not pass -jar to Java"
grep -Fx -- "$BUNDLE/app/erlyberly-web-0.7.0.jar" "$JAVA_MARKER" >/dev/null \
    || fail "launcher did not pass the bundled JAR to Java"
grep -Fx -- '--server.port=18080' "$JAVA_MARKER" >/dev/null \
    || fail "launcher did not pass --server.port=18080 to Java"

SOURCE_ZIP="$ERLANG/output/erlyberly-0.7.0-macos-x86_64-standalone.zip"
mkdir -p "$(dirname "$SOURCE_ZIP")"
assert_fails "$PACKAGER" --jar "$JAR" --version 0.7.0 --jdk-home "$JDK" \
    --erlang-home "$ERLANG" --git-head test-head --output "$SOURCE_ZIP"
assert_diagnostic "overlap"
[ ! -f "$SOURCE_ZIP" ] || fail "overlapping output published a ZIP"

cat >"$JDK/Contents/Home/bin/java" <<'EOF'
#!/bin/sh
echo 'openjdk version "24.0.0"' >&2
EOF
chmod 755 "$JDK/Contents/Home/bin/java"
rm -f "$ZIP"
assert_fails package
assert_diagnostic "25 is required"
assert_diagnostic "24.0.0"
[ ! -f "$ZIP" ] || fail "wrong Java version published a ZIP"

DERIVED_ZIP="$TMP/derived/erlyberly-0.7.0-macos-x86_64-standalone.zip"
mkdir -p "$(dirname "$DERIVED_ZIP")"
cat >"$JDK/Contents/Home/bin/java" <<'EOF'
#!/bin/sh
if [ "${1:-}" = "-version" ]; then
    echo 'openjdk version "25.0.0"' >&2
    exit 0
fi
[ -z "${JAVA_MARKER:-}" ] || printf '%s\n' "$@" >"$JAVA_MARKER"
EOF
chmod 755 "$JDK/Contents/Home/bin/java"
"$PACKAGER" --jar "$JAR" --version 0.7.0 --jdk-home "$JDK" \
    --erlang-home "$ERLANG" --output "$DERIVED_ZIP"
EXPECTED_HEAD=$(git -C "$ROOT" rev-parse HEAD)
DERIVED_MANIFEST="$TMP/derived-build-manifest.txt"
unzip -p "$DERIVED_ZIP" "$NAME/build-manifest.txt" >"$DERIVED_MANIFEST"
grep -Fx -- "git_head=$EXPECTED_HEAD" "$DERIVED_MANIFEST" >/dev/null \
    || fail "manifest did not derive git_head from repository HEAD"

# Run the focused regressions independently so one RED does not hide the others.
REGRESSION_FAILURES=0
run_regression() {
    regression_name=$1
    shift
    : >"$TMP/command.out"
    : >"$TMP/command.err"
    if ( "$@" ); then
        echo "PASS: $regression_name"
    else
        REGRESSION_FAILURES=$((REGRESSION_FAILURES + 1))
        echo "FAIL: $regression_name" >&2
        show_captured_output
    fi
}

regression_huge_port() {
    huge_port=99999999999999999999999999999999999999
    rm -f "$JAVA_MARKER"
    assert_exit_status 2 env JAVA_MARKER="$JAVA_MARKER" ERLYBERLY_PORT="$huge_port" \
        ERLYBERLY_NO_BROWSER=1 "$LAUNCHER"
    assert_diagnostic "ERLYBERLY_PORT"
    [ ! -e "$JAVA_MARKER" ] || fail "huge port invoked Java"

    zero_padded_port=00000000000000000000000000000000000000000000000000065535
    rm -f "$JAVA_MARKER"
    if ! env JAVA_MARKER="$JAVA_MARKER" ERLYBERLY_PORT="$zero_padded_port" \
        ERLYBERLY_NO_BROWSER=1 "$LAUNCHER" >"$TMP/command.out" 2>"$TMP/command.err"; then
        fail "zero-padded valid port was rejected"
    fi
    [ -f "$JAVA_MARKER" ] || fail "zero-padded valid port did not reach Java"
}

regression_staging_root_symlink() {
    output_dir="$TMP/staging-symlink-output"
    mkdir -p "$output_dir"
    ln -s "$ERLANG" "$output_dir/standalone"
    output="$output_dir/result.zip"
    assert_fails package_to "$output"
    assert_diagnostic "staging"
    assert_diagnostic "symlink"
    [ -L "$output_dir/standalone" ] || fail "staging symlink was replaced"
    [ ! -e "$output" ] || fail "unsafe staging root published a ZIP"
}

regression_final_output_directory() {
    output="$TMP/final-output-directory/result.zip"
    mkdir -p "$output"
    assert_fails package_to "$output"
    assert_diagnostic "output"
    assert_diagnostic "regular file"
    [ -d "$output" ] || fail "output directory was replaced"
    [ -z "$(find "$output" -mindepth 1 -maxdepth 1 -print -quit)" ] \
        || fail "archive was moved into the output directory"
}

regression_final_output_symlink_to_directory() {
    output_dir="$TMP/final-output-symlink-directory"
    target="$TMP/final-output-symlink-target"
    mkdir -p "$output_dir" "$target"
    output="$output_dir/result.zip"
    ln -s "$target" "$output"
    assert_fails package_to "$output"
    assert_diagnostic "output"
    assert_diagnostic "symlink"
    [ -L "$output" ] || fail "output symlink was replaced"
    [ -z "$(find "$target" -mindepth 1 -maxdepth 1 -print -quit)" ] \
        || fail "archive was moved through the output symlink"
}

regression_final_output_symlink_to_file() {
    output_dir="$TMP/final-output-symlink-file"
    target="$TMP/final-output-prior.zip"
    mkdir -p "$output_dir"
    printf 'prior final artifact\n' >"$target"
    output="$output_dir/result.zip"
    ln -s "$target" "$output"
    assert_fails package_to "$output"
    assert_diagnostic "output"
    assert_diagnostic "symlink"
    [ -L "$output" ] || fail "output symlink was replaced"
    [ "$(cat "$target")" = "prior final artifact" ] || fail "output symlink target changed"
}

regression_exclusive_temp_preserves_prior_output() {
    output_dir="$TMP/exclusive-temp-output"
    fake_bin="$TMP/exclusive-temp-bin"
    mkdir -p "$output_dir" "$fake_bin"
    output_dir=$(CDPATH= cd -- "$output_dir" && pwd -P)
    output="$output_dir/result.zip"
    printf 'prior successful output\n' >"$output"
    cp "$output" "$TMP/prior-successful-output.copy"
    prior_sha=$(shasum -a 256 "$output" | awk '{print $1}')
    cat >"$fake_bin/ditto" <<'EOF'
#!/bin/sh
set -eu
if [ "${1:-}" != "-c" ]; then
    exec /usr/bin/ditto "$@"
fi
for destination do :; done
case "$destination" in
    "$EXPECTED_OUTPUT_DIR"/*) ;;
    *) echo "temporary archive escaped output directory: $destination" >&2; exit 8 ;;
esac
if [ ! -f "$destination" ] || [ -L "$destination" ]; then
    ln -s "$PRIOR_ARTIFACT" "$destination"
    /usr/bin/ditto "$@"
    echo "injected late archive failure" >&2
    exit 9
fi
mode=$(stat -f '%Lp' "$destination")
if [ "$mode" != 600 ]; then
    echo "temporary archive is not private: $destination (mode $mode)" >&2
    exit 8
fi
printf '%s\n' "$destination" >"$TEMP_PROBE_LOG"
echo "injected late archive failure" >&2
exit 9
EOF
    chmod 755 "$fake_bin/ditto"
    assert_fails env PATH="$fake_bin:$PATH" EXPECTED_OUTPUT_DIR="$output_dir" \
        PRIOR_ARTIFACT="$output" TEMP_PROBE_LOG="$TMP/temp-probe.log" \
        "$PACKAGER" --jar "$JAR" --version 0.7.0 --jdk-home "$JDK" \
        --erlang-home "$ERLANG" --git-head test-head --output "$output"
    assert_diagnostic "injected late archive failure"
    final_sha=$(shasum -a 256 "$output" | awk '{print $1}')
    [ "$final_sha" = "$prior_sha" ] || fail "late archive failure changed the prior output"
    cmp -s "$output" "$TMP/prior-successful-output.copy" \
        || fail "prior output was not preserved byte-for-byte"
    [ -s "$TMP/temp-probe.log" ] || fail "private temporary archive was not observed"
}

regression_source_otp_failure() {
    source_erl="$ERLANG/bin/erl"
    backup="$TMP/source-erl.backup"
    cp "$source_erl" "$backup"
    trap 'cp "$backup" "$source_erl"; chmod 755 "$source_erl"' EXIT HUP INT TERM
    cat >"$source_erl" <<'EOF'
#!/bin/sh
echo 'source OTP dylib failure' >&2
exit 7
EOF
    chmod 755 "$source_erl"
    output_dir="$TMP/source-otp-failure"
    mkdir -p "$output_dir"
    output="$output_dir/result.zip"
    assert_fails package_to "$output"
    assert_diagnostic "source Erlang/OTP"
    assert_diagnostic "source OTP dylib failure"
    [ ! -e "$output" ] || fail "source OTP failure published a ZIP"
}

regression_relocated_otp_failure() {
    output_dir="$TMP/relocated-otp-failure"
    mkdir -p "$output_dir"
    output="$output_dir/result.zip"
    assert_fails env FAIL_RELOCATED_OTP=1 "$PACKAGER" --jar "$JAR" --version 0.7.0 \
        --jdk-home "$JDK" --erlang-home "$ERLANG" --git-head test-head --output "$output"
    assert_diagnostic "relocated Erlang/OTP"
    assert_diagnostic "relocated OTP dylib failure"
    [ ! -e "$output" ] || fail "relocated OTP failure published a ZIP"
}

regression_launcher_otp_failure() {
    rm -f "$JAVA_MARKER"
    assert_fails env JAVA_MARKER="$JAVA_MARKER" FAIL_RELOCATED_OTP=1 \
        ERLYBERLY_NO_BROWSER=1 "$LAUNCHER"
    assert_diagnostic "Bundled Erlang/OTP"
    assert_diagnostic "relocated OTP dylib failure"
    [ ! -e "$JAVA_MARKER" ] || fail "Erlang probe failure invoked Java"
}

regression_browser_readiness_deadline() {
    fixture="$TMP/readiness-bundle"
    mkdir -p "$fixture/app" "$fixture/runtime/erlang/bin"
    cp "$JAR" "$fixture/app/erlyberly-web-0.7.0.jar"
    cp -R "$JDK" "$fixture/runtime/jdk"
    cp "$ERLANG/bin/erl" "$fixture/runtime/erlang/bin/erl"
    sed 's/60/1/g; s/sleep 1$/sleep 0.1/' "$LAUNCHER" >"$fixture/launcher"
    chmod 755 "$fixture/launcher" "$fixture/runtime/erlang/bin/erl"
    cat >"$fixture/runtime/erlang/bin/curl" <<'EOF'
#!/bin/sh
printf '%s\n' "$@" >"$CURL_ARGS_LOG"
sleep 5
exit 7
EOF
    cat >"$fixture/runtime/jdk/Contents/Home/bin/java" <<'EOF'
#!/bin/sh
echo 'openjdk version "25.0.0"' >&2
sleep 2
exit 0
EOF
    chmod 755 "$fixture/runtime/erlang/bin/curl" "$fixture/runtime/jdk/Contents/Home/bin/java"
    start_seconds=$(date +%s)
    env CURL_ARGS_LOG="$TMP/readiness-curl-args" ERLYBERLY_NO_BROWSER=0 \
        "$fixture/launcher" >"$TMP/command.out" 2>"$TMP/command.err" \
        || fail "readiness fixture launcher failed"
    elapsed=$(( $(date +%s) - start_seconds ))
    [ "$elapsed" -lt 6 ] || fail "readiness wait ignored its absolute deadline (${elapsed}s)"
    grep -Fx -- '--connect-timeout' "$TMP/readiness-curl-args" >/dev/null \
        || fail "readiness curl has no connection timeout"
    grep -Fx -- '--max-time' "$TMP/readiness-curl-args" >/dev/null \
        || fail "readiness curl has no request timeout"
}

run_regression "huge and zero-padded ports" regression_huge_port
run_regression "staging-root symlink rejection" regression_staging_root_symlink
run_regression "final-output directory rejection" regression_final_output_directory
run_regression "final-output symlink-to-directory rejection" regression_final_output_symlink_to_directory
run_regression "final-output symlink-to-file rejection" regression_final_output_symlink_to_file
run_regression "exclusive private temporary archive and late-failure preservation" \
    regression_exclusive_temp_preserves_prior_output
run_regression "source Erlang/OTP failure diagnostics" regression_source_otp_failure
run_regression "relocated Erlang/OTP failure diagnostics" regression_relocated_otp_failure
run_regression "launcher Erlang/OTP failure diagnostics" regression_launcher_otp_failure
run_regression "browser readiness absolute deadline and curl timeouts" regression_browser_readiness_deadline

if [ "$REGRESSION_FAILURES" -ne 0 ]; then
    echo "FAIL: $REGRESSION_FAILURES focused regression case(s)" >&2
    exit 1
fi

echo "PASS: standalone packaging contract"
