#!/usr/bin/env bash
# Run from any directory; never target the running backend or real distributors.
set -euo pipefail
repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_dir"
mode="${1:-functional}"
if [[ $# -gt 1 ]]; then
  echo "Usage: scripts/test-java.sh [functional|protocol|load]" >&2
  exit 2
fi
maven_args=()
if [[ "${MAVEN_OFFLINE:-false}" == "true" ]]; then maven_args+=(-o); fi
case "$mode" in
  functional)
    maven_args+=(-Das2.wire-tests=false -Dedi.load-tests=false)
    ;;
  protocol)
    maven_args+=(-Das2.wire-tests=true -Dedi.load-tests=false)
    ;;
  load)
    maven_args+=(-Das2.wire-tests=true -Dedi.load-tests=true)
    ;;
  *)
    echo "Usage: scripts/test-java.sh [functional|protocol|load]" >&2
    exit 2
    ;;
esac
exec mvn "${maven_args[@]}" -DskipFrontend=true -DskipTests=false \
  -Dmaven.test.skip=false -Dmaven.test.failure.ignore=false test
