#!/usr/bin/env bash
# deploy/examples/e2e.sh: the example environment's E2E run (PROJ-11 AC-15). Started by the "e2e"
# command of .factory/setup.json, which the pipeline runs for every pull request (and the release
# for its image) with IMAGE set to the image built for it.
#
#  1. starts deploy/compose.examples.yml with that image under its own compose project and port
#     (the test environment of compose.test.yml keeps running next to it);
#  2. AC-5: the one-off loader must exit 0; the OFC must answer /readyz on the published port;
#  3. AC-6: the loader again, with OFC_LOADER_EXPECT=unchanged: every answer must be 200;
#  4. AC-9 to AC-14: the scenario checks (ExamplesE2EIT) against the loaded OFC.
# On failure it prints the logs of the environment; it always removes the environment.
#
#   IMAGE=<ofc image> deploy/examples/e2e.sh   (OFC_EXAMPLES_PORT, default 8180)
set -euo pipefail

: "${IMAGE:?IMAGE must name the OFC image under test}"
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
cd "$ROOT"
export IMAGE
export OFC_EXAMPLES_PORT="${OFC_EXAMPLES_PORT:-8180}"
PROJECT="${OFC_EXAMPLES_PROJECT:-ofc-examples-e2e}"
URL="http://localhost:$OFC_EXAMPLES_PORT"
FILE=deploy/compose.examples.yml

dc() { docker compose -p "$PROJECT" -f "$FILE" "$@"; }

error() {
  echo "ERROR: $1" >&2
  if [ "${GITHUB_ACTIONS:-}" = true ]; then echo "::error::$1"; fi
  exit 1
}

cleanup() {
  local code=$?
  if [ $code -ne 0 ]; then
    echo "== logs of the example environment"
    dc logs --no-color --tail 200 || true
  fi
  dc down -v --remove-orphans >/dev/null 2>&1 || true
  exit $code
}
trap cleanup EXIT

echo "== example environment: start ($FILE, image $IMAGE, port $OFC_EXAMPLES_PORT)"
dc up -d

echo "== AC-5: the loader publishes the examples"
loader=$(dc ps -aq loader)
[ -n "$loader" ] || error "AC-5: no loader container"
code=$(timeout 600 docker wait "$loader") || error "AC-5: the loader did not finish within 600 s"
dc logs --no-color loader
[ "$code" = 0 ] || error "AC-5: the loader exited with $code"
curl -fsS -m 5 "$URL/readyz" >/dev/null || error "AC-5: $URL/readyz does not answer 200"
echo "the OFC answers on $URL"

echo "== AC-6: the loader again; every answer must be an identical re-submission"
dc run --rm --no-deps -e OFC_LOADER_EXPECT=unchanged loader \
  || error "AC-6: the second run of the loader failed"

echo "== AC-9 to AC-14: scenario checks for the documented requests"
OFC_E2E_EXAMPLES=true BASE_URL="$URL" \
  ./mvnw -B -pl off-catalogue-e2e verify -Dit.test=ExamplesE2EIT \
  || error "the scenario checks of the example environment failed"

echo "== example environment: passed"
