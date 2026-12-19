#!/usr/bin/env bash
# MySQL 8.0 确定性建表与 P0 增量升级脚本（幂等可重复执行）。
# 用法：
#   MYSQL_HOST=127.0.0.1 MYSQL_PORT=3306 MYSQL_DATABASE=ai_edi \
#   MYSQL_USER=ai_edi MYSQL_PWD='***' MYSQL_SSL_CA=/path/to/ca.pem \
#   bash scripts/apply-mysql-schema.sh
#
# 安全要求：
#   - 严禁在命令行中明文传递密码；脚本将凭据写入权限 0600 的临时 --defaults-extra-file，
#     退出时经 trap 自动清理，且不会将 MYSQL_PWD 透传给 mysql 子进程环境变量；
#   - 生产建议配置 MYSQL_SSL_CA 启用 VERIFY_IDENTITY（未提供 CA 时默认 REQUIRED，禁止 DISABLED）。
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SQL_DIR="${ROOT_DIR}/docs/dev-ops/mysql/sql"

require() {
  local name="$1"
  if [ -z "${!name:-}" ]; then
    echo "缺少必需环境变量 ${name}" >&2
    exit 1
  fi
}

for v in MYSQL_HOST MYSQL_DATABASE MYSQL_USER MYSQL_PWD; do
  require "$v"
done

MYSQL_PORT="${MYSQL_PORT:-3306}"
MYSQL_SSL_CA="${MYSQL_SSL_CA:-}"
if [ -n "${MYSQL_SSL_CA}" ]; then
  MYSQL_SSL_MODE="${MYSQL_SSL_MODE:-VERIFY_IDENTITY}"
else
  MYSQL_SSL_MODE="${MYSQL_SSL_MODE:-REQUIRED}"
fi
DRY_RUN="${DRY_RUN:-false}"

if [ "${MYSQL_SSL_MODE}" = "DISABLED" ] && [ "${ALLOW_INSECURE_MYSQL_SSL:-false}" != "true" ]; then
  echo "禁止以 MYSQL_SSL_MODE=DISABLED 执行迁移（如确属隔离本地测试请显式设 ALLOW_INSECURE_MYSQL_SSL=true）" >&2
  exit 1
fi

DEFAULTS_FILE=""
cleanup() {
  if [ -n "${DEFAULTS_FILE}" ] && [ -f "${DEFAULTS_FILE}" ]; then
    rm -f "${DEFAULTS_FILE}"
  fi
}
trap cleanup EXIT INT TERM

if [ "${DRY_RUN}" != "true" ]; then
  umask 077
  DEFAULTS_FILE="$(mktemp)"
  chmod 600 "${DEFAULTS_FILE}"
  mysql_quote() {
    local v="$1"
    v="${v//\\/\\\\}"
    v="${v//\"/\\\"}"
    printf '"%s"' "${v}"
  }
  {
    printf '[client]\n'
    printf 'host=%s\n' "$(mysql_quote "${MYSQL_HOST}")"
    printf 'port=%s\n' "${MYSQL_PORT}"
    printf 'user=%s\n' "$(mysql_quote "${MYSQL_USER}")"
    printf 'password=%s\n' "$(mysql_quote "${MYSQL_PWD}")"
  } > "${DEFAULTS_FILE}"
fi

ORDERED_SQL=(
  "ai_edi.sql"
  "order850.sql"
  "order850_concurrency.sql"
  "order850_inflight_idempotency.sql"
  "activity-evidence.sql"
  "order855.sql"
  "order856.sql"
  "inventory846.sql"
  "inventory846-imap.sql"
  "invoice810.sql"
  "x12_ack.sql"
  "as2-async-mdn.sql"
  "workflow.sql"
  "workflow-mapping.sql"
  "workflow-port-log.sql"
  "workflow-webhook.sql"
  "governance.sql"
  "ops-foundation.sql"
  "reconcile.sql"
  "p1-platform.sql"
  "p2-observability.sql"
  "p2-ai.sql"
  "upgrade-p0.sql"
)

SSL_ARGS=(--ssl-mode="${MYSQL_SSL_MODE}")
if [ -n "${MYSQL_SSL_CA}" ]; then
  SSL_ARGS+=(--ssl-ca="${MYSQL_SSL_CA}")
fi

for sql in "${ORDERED_SQL[@]}"; do
  file="${SQL_DIR}/${sql}"
  if [ ! -f "${file}" ]; then
    echo "缺失迁移脚本: ${file}" >&2
    exit 1
  fi
  if [ "${DRY_RUN}" = "true" ]; then
    echo "[DRY-RUN] ${sql} (ssl=${MYSQL_SSL_MODE})"
  else
    echo "Applying ${sql} -> ${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE} (ssl=${MYSQL_SSL_MODE})"
    env -u MYSQL_PWD mysql \
      --defaults-extra-file="${DEFAULTS_FILE}" \
      "${SSL_ARGS[@]}" \
      --default-character-set=utf8mb4 \
      -- "${MYSQL_DATABASE}" < "${file}"
  fi
done

echo "MySQL schema baseline & P0 upgrade complete (${#ORDERED_SQL[@]} scripts)."
