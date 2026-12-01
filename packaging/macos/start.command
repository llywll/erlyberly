#!/bin/sh
set -eu

ROOT=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
JDK_HOME="$ROOT/runtime/jdk/Contents/Home"
JAVA="$JDK_HOME/bin/java"
ERL="$ROOT/runtime/erlang/bin/erl"
JAR="$ROOT/app/erlyberly-web-__VERSION__.jar"
PORT=${ERLYBERLY_PORT-8080}

invalid_port() {
    echo "ERLYBERLY_PORT must be an integer from 1 to 65535" >&2
    exit 2
}

case "$PORT" in
    ''|*[!0-9]*) invalid_port ;;
esac
PORT_NUMBER=$PORT
while [ "${PORT_NUMBER#0}" != "$PORT_NUMBER" ]; do
    PORT_NUMBER=${PORT_NUMBER#0}
done
[ -n "$PORT_NUMBER" ] || PORT_NUMBER=0
[ "${#PORT_NUMBER}" -le 5 ] || invalid_port
if [ "$PORT_NUMBER" -lt 1 ] || [ "$PORT_NUMBER" -gt 65535 ]; then
    invalid_port
fi
PORT=$PORT_NUMBER

for required in "$JAVA" "$ERL" "$JAR"; do
    if [ ! -f "$required" ] || { [ "$required" != "$JAR" ] && [ ! -x "$required" ]; }; then
        echo "Standalone package is incomplete: $required" >&2
        exit 1
    fi
done

JAVA_VERSION=$("$JAVA" -version 2>&1 | awk -F'"' '/version/ {print $2; exit}')
JAVA_MAJOR=${JAVA_VERSION%%.*}
if [ "$JAVA_MAJOR" != "25" ]; then
    echo "Bundled Java 25 is required, found: ${JAVA_VERSION:-unknown}" >&2
    exit 1
fi
if OTP_VERSION=$(
    exec 3>&2
    "$ERL" -noshell -eval 'io:format("~s", [erlang:system_info(otp_release)]), halt().' 2>&3
); then
    :
else
    OTP_STATUS=$?
    echo "Bundled Erlang/OTP failed to start (exit $OTP_STATUS)" >&2
    exit 1
fi
if [ -z "$OTP_VERSION" ]; then
    echo "Bundled Erlang/OTP failed to start: no OTP release was returned" >&2
    exit 1
fi

PATH="$ROOT/runtime/erlang/bin:$JDK_HOME/bin:/usr/bin:/bin:/usr/sbin:/sbin"
JAVA_HOME=$JDK_HOME
export PATH JAVA_HOME

URL="http://127.0.0.1:$PORT"
if [ "${ERLYBERLY_NO_BROWSER:-0}" != "1" ]; then
    (
        deadline=$(( $(date +%s) + 60 ))
        while :; do
            remaining=$(( deadline - $(date +%s) ))
            [ "$remaining" -gt 0 ] || break
            if curl --connect-timeout 1 --max-time "$remaining" -fsS "$URL/api/status" >/dev/null 2>&1; then
                open "$URL"
                exit 0
            fi
            sleep 1
        done
        echo "Service did not become ready within 60 seconds; browser was not opened." >&2
    ) &
fi

printf 'erlyberly standalone is starting at %s\n' "$URL"
printf 'Bundled Java: %s; Bundled Erlang/OTP: %s\n' "$JAVA_VERSION" "$OTP_VERSION"
printf 'Close this window or press Ctrl-C to stop.\n'
exec "$JAVA" -jar "$JAR" --server.port="$PORT"
