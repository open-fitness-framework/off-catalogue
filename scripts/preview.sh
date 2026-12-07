#!/usr/bin/env bash
# Starts the preview of a pull request (PROJ-15 AC-21): the OFC on $PORT with embedded PostgreSQL,
# the filesystem store and the vendored specification examples. Built by the "install" command of
# .factory/setup.json (target/ofc-preview.jar). PostgreSQL refuses to run as root, so a root
# container starts the preview as the unprivileged user "nobody".
set -euo pipefail
cd "$(dirname "$0")/.."
JAR=off-catalogue-preview/target/ofc-preview.jar
export OFC_PREVIEW_EXAMPLES="$PWD/vendor/off-specification/examples"
if [ "$(id -u)" -eq 0 ]; then
  TMP=$(mktemp -d)
  chmod 0755 "$TMP"
  chown 65534:65534 "$TMP"
  exec setpriv --reuid=65534 --regid=65534 --clear-groups \
    env HOME="$TMP" java -Djava.io.tmpdir="$TMP" -jar "$JAR"
fi
exec java -jar "$JAR"
