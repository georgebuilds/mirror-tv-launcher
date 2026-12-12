#!/bin/sh
set -eu
root=$(git rev-parse --show-toplevel)
cd "$root"
rm -rf -- app/build core/build build .gradle .kotlin
