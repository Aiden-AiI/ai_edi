#!/usr/bin/env bash
# Opt-in installer for local Git hooks (pre-commit + pre-push).
# Never invoked automatically without explicit developer action.
set -euo pipefail

repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd)"
hooks_dir="$repo_dir/.git/hooks"

if [ ! -d "$hooks_dir" ]; then
  echo "未找到 .git/hooks 目录: $hooks_dir" >&2
  exit 1
fi

ln -sfn "$repo_dir/scripts/git-pre-commit.sh" "$hooks_dir/pre-commit"
ln -sfn "$repo_dir/scripts/code-review/git-pre-push.sh" "$hooks_dir/pre-push"
chmod +x "$repo_dir/scripts/git-pre-commit.sh" "$repo_dir/scripts/code-review/git-pre-push.sh"

echo "已安装本地 Git Hooks:"
ls -l "$hooks_dir/pre-commit" "$hooks_dir/pre-push"
