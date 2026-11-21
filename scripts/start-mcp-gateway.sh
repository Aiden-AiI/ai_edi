#!/usr/bin/env bash
# Compatibility entry point: use the gateway project's complete local launcher.
set -euo pipefail
repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_dir"
gateway_dir="${MCP_GATEWAY_DIR:-$(dirname "$repo_dir")/ai-mcp-gateway}"
exec bash "$gateway_dir/scripts/dev.sh" "$@"
