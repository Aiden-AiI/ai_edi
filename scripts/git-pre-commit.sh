#!/usr/bin/env bash
set -euo pipefail
# Block accidental repo-root frontend copies, and new files left unstaged
# in the same directory as files already in this commit.

root=$(git rev-parse --show-toplevel)
cd "$root"
staged=$(git diff --cached --name-only)

if printf '%s\n' "$staged" | grep -Eq '^(apps/|package\.json|package-lock\.json|AGENTS\.md)$'; then
  echo "不要把前端文件提交到仓库根目录（apps/、package.json、AGENTS.md）。" >&2
  echo "前端源码只在 frontend/ai-edi-frontend/。" >&2
  exit 1
fi

untracked=$(git ls-files --others --exclude-standard || true)
[ -z "$untracked" ] && exit 0
[ -z "$staged" ] && exit 0

leftover=
while IFS= read -r file; do
  [ -z "$file" ] && continue
  dir=$(dirname "$file")
  prefix="$dir/"
  [ "$dir" = "." ] && prefix=""
  while IFS= read -r other; do
    [ -z "$other" ] && continue
    case "$other" in
      "$prefix"*)
        rest=${other#"$prefix"}
        case "$rest" in
          */*) ;;
          *) leftover="$leftover$other"$'\n' ;;
        esac
        ;;
    esac
  done <<EOF
$untracked
EOF
done <<EOF
$staged
EOF

if [ -n "$leftover" ]; then
  echo "同一目录还有未跟踪文件未纳入本次提交：" >&2
  printf '%s' "$leftover" | sort -u >&2
  echo "请 git add 这些文件，或把它们加入 .gitignore。" >&2
  exit 1
fi
