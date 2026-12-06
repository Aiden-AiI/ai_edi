#!/usr/bin/env bash
# Lightweight local pre-push guard for ai_edi (<2s).
# Checks secrets, dual-DDL baseline, forbidden paths, and local quality-gate snapshot freshness
# across both gate-state.json and iterations/*.json.
set -euo pipefail

repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
cd "$repo_dir"

echo "==> [pre-push] 1/3 数据库口令扫描"
python3 scripts/check-database-secrets.py

echo "==> [pre-push] 2/3 双份 DDL 基线检查"
python3 scripts/check-schema-baseline.py

echo "==> [pre-push] 3/3 Quality Gate 本地快照一致性检查"
if [ -f "docs/code-review/local-reports/gate-state.json" ] || [ -d "docs/code-review/local-reports/iterations" ]; then
  if ! python3 scripts/code-review/quality-gate.py status --auto --format markdown; then
    echo "警告：本地 edi-quality-gate 未通过或已因新提交失效（STALE）。请运行 edi-quality-gate 或确认后由远程 CI 独立门禁把关。" >&2
    if [ "${AI_EDI_ENFORCE_LOCAL_GATE:-false}" = "true" ]; then
      exit 1
    fi
  fi
else
  echo "提示：未检测到本地 gate-state.json 或 iterations 快照；推送后远程 CI 仍将独立执行风险分级与门禁检查。" >&2
fi
