#!/usr/bin/env bash
# Clone libdd-rc at the pinned commit and apply the ring patch.
set -euo pipefail
cd "$(dirname "$0")"
REV=15f78ce43f64ec0cd1e7582cdd3c29c0d8eaddfb
[ -d ../libdd-rc-ring ] || git clone -q https://github.com/DataDog/libdd-rc ../libdd-rc-ring
git -C ../libdd-rc-ring checkout -q -f $REV
git -C ../libdd-rc-ring apply "$PWD/../patches/libdd-rc-ring.patch"
