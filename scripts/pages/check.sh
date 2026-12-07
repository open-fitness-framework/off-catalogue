#!/usr/bin/env bash
# PROJ-15 AC-6: accessibility (axe-core) and HTML (Nu checker) check of the OFC pages at BASE_URL,
# with the pages PagesE2EIT listed (off-catalogue-e2e/target/pages-urls.txt) plus those reachable
# from "/". Needs Node 20+, Java (for the Nu checker) and Chromium or Google Chrome.
#
#   BASE_URL=http://localhost:8080 scripts/pages/check.sh
set -euo pipefail
: "${BASE_URL:?BASE_URL must point to a running OFC}"
DIR=$(cd "$(dirname "$0")" && pwd)
LIST="$DIR/../../off-catalogue-e2e/target/pages-urls.txt"
cd "$DIR"
npm ci --no-audit --no-fund --loglevel=error
node check.mjs "$LIST"
