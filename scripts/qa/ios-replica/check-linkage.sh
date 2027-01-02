#!/bin/bash
# PulseBridgeKit also links system SQLite. Both libraries export sqlite3_*.
# An unkeyed SwiftPM test or an embedded framework alone cannot prove which
# implementation the shipped app calls. Inspect every linked architecture.
set -euo pipefail
app=${1:?pass the path to HearthFit.app}
binary="$app/HearthFit"
if [[ -f "$app/HearthFit.debug.dylib" ]]; then
    binary="$app/HearthFit.debug.dylib"
fi
xcrun nm -m "$binary" | awk '
    /\(undefined\).*external _sqlite3_/ {
        if ($0 !~ /\(from SQLCipher\)/) {
            print "Unexpected SQLite binding: " $0 > "/dev/stderr"
            bad = 1
        }
        if ($0 ~ /_sqlite3_key /) key = 1
        if ($0 ~ /_sqlite3_open_v2 /) db = 1
    }
    END {
        if (!key || !db || bad) {
            print "HearthFit must open and key replica databases with SQLCipher" > "/dev/stderr"
            exit 1
        }
    }
'
