#!/usr/bin/env bash
# 统一门禁。本地、CI（Gitee Go / GitHub Actions）与 pre-commit 共用同一套命令。
#
# 用法：
#   scripts/ci.sh              # 快速门禁：口令扫描 + 后端单测 + 前端 typecheck/lint/test
#   scripts/ci.sh --wire       # 追加真实 AS2 收发与加密协议测试（较慢，建议夜间）
set -euo pipefail

repo_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_dir"

wire=false
for arg in "$@"; do
  case "$arg" in
    --wire) wire=true ;;
    *) echo "未知参数: $arg" >&2; exit 2 ;;
  esac
done

# 构建必须锁定 JDK 17：机器缺省 JDK（如 26）会让 Mockito/ByteBuddy 插桩失败。
if [ -z "${JAVA_HOME:-}" ]; then
  if /usr/libexec/java_home -v 17 >/dev/null 2>&1; then
    JAVA_HOME="$(/usr/libexec/java_home -v 17)"
    export JAVA_HOME
  else
    echo "缺少 JAVA_HOME，且找不到 JDK 17" >&2
    exit 1
  fi
fi
java_version="$(java -version 2>&1 | head -1)"
case "$java_version" in
  *'"17.'*) ;;
  *) echo "必须使用 JDK 17 构建，当前: $java_version" >&2; exit 1 ;;
esac

echo "==> 1/3 数据库口令与建表基线检查"
python3 scripts/check-database-secrets.py
python3 scripts/check-schema-baseline.py

echo "==> 2/3 后端测试"
mvn -o -B -DskipFrontend=true -DskipTests=false -Dmaven.test.skip=false \
  -Dmaven.test.failure.ignore=false \
  -Das2.wire-tests="$wire" -Dedi.load-tests=false test

echo "==> 3/3 前端 typecheck / lint / test"
if [ -d frontend/ai-edi-frontend/node_modules ]; then
  npm --prefix frontend/ai-edi-frontend run typecheck
  npm --prefix frontend/ai-edi-frontend run lint
  npm --prefix frontend/ai-edi-frontend run test
else
  echo "跳过前端检查：先执行 npm --prefix frontend/ai-edi-frontend ci" >&2
fi

echo "==> AI-off 核心链路回归门禁"
mvn -o -B -pl ai-edi-infrastructure,ai-edi-app -am \
  -DskipFrontend=true -DskipTests=false -Dmaven.test.skip=false \
  -Dmaven.test.failure.ignore=false \
  -Dsurefire.failIfNoSpecifiedTests=false \
  -Dtest="AiOffRegressionTest,PersistenceLayerArchitectureTest" \
  -Dedi.ai.enabled=false -Dedi.ai.base-url=http://127.0.0.1:1 test

echo "门禁通过"
