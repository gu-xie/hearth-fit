#!/bin/bash
set -euo pipefail
mkdir -p build
kit=vault/bridges/ios/PulseBridgeKit/Sources/PulseBridgeKit
nice -n 15 swiftc -j 2 "$kit/E2EECrypto.swift" "$kit/Models.swift" scripts/qa/ios-replica/main.swift -o build/fixture-envelope
build/fixture-envelope "${1:?pass a new synthetic UUID}" | python3 -u scripts/qa/ios-replica/serve.py
