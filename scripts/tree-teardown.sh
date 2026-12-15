#!/bin/sh
set -eu

root=$(CDPATH='' cd "$(dirname "$0")/.." && pwd -P)
cd "$root"
rm -rf -- app/build core/build test-fixture/build test-sideload-fixture/build build .gradle .kotlin
