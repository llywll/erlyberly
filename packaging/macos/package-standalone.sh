#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/../.." && pwd)
SCRIPT_DIR="$ROOT/packaging/macos"
JAR=
VERSION=
JDK_HOME=
ERLANG_HOME=
GIT_HEAD=
GIT_HEAD_SPECIFIED=0
OUTPUT=

die() {
    echo "standalone package: $*" >&2
    exit 1
}

usage() {
    echo "Usage: $0 --jar FILE --version VERSION --jdk-home DIR --erlang-home DIR [--git-head SHA] --output FILE" >&2
    exit 2
}

while [ "$#" -gt 0 ]; do
    case "$1" in
        --jar) [ "$#" -ge 2 ] || usage; JAR=$2; shift 2 ;;
        --version) [ "$#" -ge 2 ] || usage; VERSION=$2; shift 2 ;;
        --jdk-home) [ "$#" -ge 2 ] || usage; JDK_HOME=$2; shift 2 ;;
        --erlang-home) [ "$#" -ge 2 ] || usage; ERLANG_HOME=$2; shift 2 ;;
        --git-head) [ "$#" -ge 2 ] || usage; GIT_HEAD=$2; GIT_HEAD_SPECIFIED=1; shift 2 ;;
        --output) [ "$#" -ge 2 ] || usage; OUTPUT=$2; shift 2 ;;
        *) usage ;;
    esac
done

[ -n "$JAR" ] && [ -n "$VERSION" ] && [ -n "$JDK_HOME" ] \
    && [ -n "$ERLANG_HOME" ] && [ -n "$OUTPUT" ] || usage
[ "$(uname -s)" = "Darwin" ] || die "standalone packaging requires macOS"
[ "$(uname -m)" = "x86_64" ] || die "standalone packaging requires x86_64"
[ -f "$JAR" ] || die "JAR not found: $JAR"
JDK_SOURCE=$JDK_HOME
JDK_IS_BUNDLE=0
if [ -f "$JDK_SOURCE/Contents/Home/bin/java" ] && [ -x "$JDK_SOURCE/Contents/Home/bin/java" ]; then
    JDK_HOME="$JDK_SOURCE/Contents/Home"
    JDK_IS_BUNDLE=1
fi
[ -f "$JDK_HOME/bin/java" ] && [ -x "$JDK_HOME/bin/java" ] \
    || die "JDK bin/java executable regular file not found: $JDK_SOURCE"
[ -d "$JDK_HOME/legal" ] || die "JDK legal directory not found: $JDK_HOME"
[ -f "$ERLANG_HOME/bin/erl" ] && [ -x "$ERLANG_HOME/bin/erl" ] \
    || die "Erlang bin/erl executable regular file not found: $ERLANG_HOME"
[ -d "$ERLANG_HOME/lib/erlang" ] || die "Erlang lib/erlang not found: $ERLANG_HOME"
command -v ditto >/dev/null 2>&1 || die "macOS ditto is required"

JDK_SOURCE=$(CDPATH= cd -- "$JDK_SOURCE" && pwd -P)
if [ "$JDK_IS_BUNDLE" -eq 1 ]; then
    JDK_HOME="$JDK_SOURCE/Contents/Home"
else
    JDK_HOME=$JDK_SOURCE
fi
ERLANG_HOME=$(CDPATH= cd -- "$ERLANG_HOME" && pwd -P)
JDK_HOME=$(CDPATH= cd -- "$JDK_HOME" && pwd -P)
JAR=$(CDPATH= cd -- "$(dirname -- "$JAR")" && pwd -P)/$(basename "$JAR")
OUTPUT_PARENT=$(dirname -- "$OUTPUT")
[ -d "$OUTPUT_PARENT" ] || die "output directory not found: $OUTPUT_PARENT"
OUTPUT_DIR=$(CDPATH= cd -- "$OUTPUT_PARENT" && pwd -P)
OUTPUT="$OUTPUT_DIR/$(basename -- "$OUTPUT")"
STAGE_ROOT="$OUTPUT_DIR/standalone"

validate_output() {
    if [ -L "$OUTPUT" ]; then
        die "output path must not be a symlink: $OUTPUT"
    fi
    if [ -e "$OUTPUT" ] && [ ! -f "$OUTPUT" ]; then
        die "output path is not a regular file: $OUTPUT"
    fi
}

validate_output
if [ -L "$STAGE_ROOT" ]; then
    die "staging root must not be a symlink: $STAGE_ROOT"
fi
if [ -e "$STAGE_ROOT" ] && [ ! -d "$STAGE_ROOT" ]; then
    die "staging root is not a directory: $STAGE_ROOT"
fi
if [ -d "$STAGE_ROOT" ]; then
    STAGE_ROOT=$(CDPATH= cd -- "$STAGE_ROOT" && pwd -P) \
        || die "could not canonicalize staging root: $STAGE_ROOT"
fi

paths_overlap() {
    [ "$1" = "$2" ] && return 0
    case "$1" in "${2%/}"/*) return 0 ;; esac
    case "$2" in "${1%/}"/*) return 0 ;; esac
    return 1
}

check_runtime_overlaps() {
    for source in "$JDK_SOURCE" "$JDK_HOME" "$ERLANG_HOME"; do
        for destination in "$OUTPUT" "$OUTPUT_DIR" "$STAGE_ROOT"; do
            if paths_overlap "$destination" "$source"; then
                die "output or staging path overlaps runtime source: $destination and $source"
            fi
        done
    done
}

check_runtime_overlaps

if [ "$GIT_HEAD_SPECIFIED" -eq 0 ]; then
    GIT_HEAD=$(git -C "$ROOT" rev-parse HEAD 2>/dev/null) \
        || die "could not derive Git HEAD; pass --git-head SHA"
fi

JAVA_VERSION=$("$JDK_HOME/bin/java" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}')
JAVA_MAJOR=${JAVA_VERSION%%.*}
[ "$JAVA_MAJOR" = "25" ] || die "JDK 25 is required, found: ${JAVA_VERSION:-unknown}"
if OTP_VERSION=$(
    exec 3>&2
    "$ERLANG_HOME/bin/erl" -noshell -eval \
        'io:format("~s", [erlang:system_info(otp_release)]), halt().' 2>&3
); then
    :
else
    OTP_STATUS=$?
    die "source Erlang/OTP failed verification (exit $OTP_STATUS)"
fi
[ -n "$OTP_VERSION" ] || die "source Erlang/OTP release could not be read"

NAME="erlyberly-$VERSION-macos-x86_64"
mkdir -p "$STAGE_ROOT"
STAGE_ROOT=$(CDPATH= cd -- "$STAGE_ROOT" && pwd -P) \
    || die "could not canonicalize staging root: $STAGE_ROOT"
check_runtime_overlaps
STAGE=$(mktemp -d "$STAGE_ROOT/stage.XXXXXX")
TMP_ZIP=
cleanup() {
    rm -rf "$STAGE"
    [ -z "$TMP_ZIP" ] || rm -f "$TMP_ZIP"
}
trap cleanup 0
trap 'exit 1' HUP INT TERM
STAGE=$(CDPATH= cd -- "$STAGE" && pwd -P) \
    || die "could not canonicalize staging directory: $STAGE"
case "$STAGE" in
    "$STAGE_ROOT"/*) ;;
    *) die "staging directory escaped canonical staging root: $STAGE" ;;
esac
TMP_ZIP=$(mktemp "$OUTPUT_DIR/.${OUTPUT##*/}.tmp.XXXXXX") \
    || die "could not create temporary archive in: $OUTPUT_DIR"
TMP_PARENT=$(CDPATH= cd -- "$(dirname -- "$TMP_ZIP")" && pwd -P) \
    || die "could not canonicalize temporary archive directory"
[ "$TMP_PARENT" = "$OUTPUT_DIR" ] \
    || die "temporary archive escaped output directory: $TMP_ZIP"
require_private_temp() {
    [ -f "$TMP_ZIP" ] && [ ! -L "$TMP_ZIP" ] \
        || die "temporary archive is not a regular file: $TMP_ZIP"
    [ "$(stat -f '%Lp' "$TMP_ZIP")" = 600 ] \
        || die "temporary archive is not private: $TMP_ZIP"
}
require_private_temp
BUNDLE="$STAGE/$NAME"
mkdir -p "$BUNDLE/app" "$BUNDLE/runtime"

cp "$JAR" "$BUNDLE/app/erlyberly-web-$VERSION.jar"
if [ "$JDK_IS_BUNDLE" -eq 0 ]; then
    mkdir -p "$BUNDLE/runtime/jdk"
    ditto "$JDK_HOME" "$BUNDLE/runtime/jdk/Contents/Home"
else
    ditto "$JDK_SOURCE" "$BUNDLE/runtime/jdk"
fi
ditto "$ERLANG_HOME" "$BUNDLE/runtime/erlang"
rm -f "$BUNDLE/runtime/erlang/bin/erl"
cp "$SCRIPT_DIR/erl-wrapper.sh" "$BUNDLE/runtime/erlang/bin/erl"
chmod 755 "$BUNDLE/runtime/erlang/bin/erl"
awk -v version="$VERSION" '{gsub(/__VERSION__/, version); print}' \
    "$SCRIPT_DIR/start.command" >"$BUNDLE/启动 erlyberly.command"
chmod 755 "$BUNDLE/启动 erlyberly.command"

if BUNDLED_OTP=$(
    exec 3>&2
    "$BUNDLE/runtime/erlang/bin/erl" -noshell -eval \
        'io:format("~s", [erlang:system_info(otp_release)]), halt().' 2>&3
); then
    :
else
    OTP_STATUS=$?
    die "relocated Erlang/OTP failed verification (exit $OTP_STATUS)"
fi
[ "$BUNDLED_OTP" = "$OTP_VERSION" ] \
    || die "relocated Erlang/OTP failed verification: expected $OTP_VERSION, found: ${BUNDLED_OTP:-unknown}"
JAR_SHA=$(shasum -a 256 "$BUNDLE/app/erlyberly-web-$VERSION.jar" | awk '{print $1}')

cat >"$BUNDLE/build-manifest.txt" <<EOF
application=erlyberly
version=$VERSION
git_head=$GIT_HEAD
built_at_utc=$(date -u '+%Y-%m-%dT%H:%M:%SZ')
platform=macos-x86_64
java_version=$JAVA_VERSION
erlang_otp_version=$OTP_VERSION
jar_sha256=$JAR_SHA
jdk_source=$JDK_SOURCE
erlang_source=$ERLANG_HOME
EOF

require_private_temp
ditto -c -k --sequesterRsrc --keepParent "$BUNDLE" "$TMP_ZIP"
[ -s "$TMP_ZIP" ] || die "ZIP creation produced no archive"
require_private_temp
validate_output
mv "$TMP_ZIP" "$OUTPUT"
printf 'Created %s\n' "$OUTPUT"
