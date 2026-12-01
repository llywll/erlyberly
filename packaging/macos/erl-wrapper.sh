#!/bin/sh
set -eu

ROOTDIR=$(CDPATH= cd -- "$(dirname -- "$0")/../lib/erlang" && pwd)
BINDIR=
for candidate in "$ROOTDIR"/erts-*/bin; do
    [ -d "$candidate" ] || continue
    if [ -n "$BINDIR" ]; then
        echo "multiple ERTS installations found under $ROOTDIR" >&2
        exit 1
    fi
    BINDIR=$candidate
done
if [ -z "$BINDIR" ] || [ ! -f "$BINDIR/erlexec" ] || [ ! -x "$BINDIR/erlexec" ]; then
    echo "ERTS erlexec not found under $ROOTDIR" >&2
    exit 1
fi
EMU=beam
PROGNAME=${0##*/}
export ROOTDIR BINDIR EMU PROGNAME
exec "$BINDIR/erlexec" "$@"
