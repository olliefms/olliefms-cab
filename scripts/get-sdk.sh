#!/usr/bin/env bash
# Fetches the OllieFMS Kotlin SDK's source into .sdk/, at the commit in sdk-version, until it is on Maven Central.
# Usage: scripts/get-sdk.sh [branch, tag or commit]    (given one, sdk-version is changed to it)
set -euo pipefail
cd "$(dirname "$0")/.."
[ -d .sdk/.git ] || git clone --quiet "${SDK_REPO:-https://github.com/olliefms/olliefms-sdk.git}" .sdk
git -C .sdk fetch --quiet origin
if [ $# -gt 0 ]; then
  git -C .sdk rev-parse --verify --quiet "origin/$1^{commit}" > sdk-version ||
    git -C .sdk rev-parse --verify "$1^{commit}" > sdk-version
fi
git -C .sdk checkout --quiet --detach "$(cat sdk-version)"
echo "SDK at $(cat sdk-version)"
