#!/usr/bin/env bash
# MySQL 8.0 确定性建表与增量升级脚本（幂等可重复执行，带会话互斥锁与迁移历史台账）。
# 用法：
#   MYSQL_HOST=127.0.0.1 MYSQL_PORT=3306 MYSQL_DATABASE=ai_edi \
#   MYSQL_USER=ai_edi MYSQL_PWD='***' MYSQL_SSL_CA=/path/to/ca.pem \
#   bash scripts/apply-mysql-schema.sh
#
# 安全要求：
#   - 严禁在命令行中明文传递密码；脚本将凭据写入权限 0600 的临时 --defaults-extra-file，
#     退出时经 trap 自动清理，且不会将 MYSQL_PWD 透传给 mysql 子进程环境变量；
#   - 生产建议配置 MYSQL_SSL_CA 启用 VERIFY_IDENTITY（未提供 CA 时默认 REQUIRED，禁止 DISABLED）；
#   - 非 DRY_RUN 模式强制先抢占会话级 GET_LOCK('ai_edi_schema_migration', 10)，并维护 edi_schema_migration 台账，
#     发现校验和篡改、RUNNING 残留或其它未恢复 FAILED 版本立即 Fail-Closed。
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
MIGRATION_LOCK_NAME="ai_edi_schema_migration"
MIGRATION_LOCK_TIMEOUT=10

if [ "${MYSQL_SSL_MODE}" = "DISABLED" ] && [ "${ALLOW_INSECURE_MYSQL_SSL:-false}" != "true" ]; then
  echo "禁止以 MYSQL_SSL_MODE=DISABLED 执行迁移（如确属隔离本地测试请显式设 ALLOW_INSECURE_MYSQL_SSL=true）" >&2
  exit 1
fi

validate_script_name() {
  local name="$1"
  if ! printf '%s' "${name}" | grep -Eq '^[a-zA-Z0-9_-]+\.sql$'; then
    echo "非法迁移脚本名: ${name}" >&2
    exit 1
  fi
}

validate_version() {
  local ver="$1"
  if ! printf '%s' "${ver}" | grep -Eq '^[a-zA-Z0-9_-]{1,64}$'; then
    echo "非法迁移版本号: ${ver}" >&2
    exit 1
  fi
}

sha256_file() {
  local file="$1"
  local digest=""
  if command -v sha256sum >/dev/null 2>&1; then
    digest="$(sha256sum "${file}" | awk '{print $1}')"
  elif command -v shasum >/dev/null 2>&1; then
    digest="$(shasum -a 256 "${file}" | awk '{print $1}')"
  else
    echo "缺少 SHA-256 计算工具（需安装 sha256sum 或 shasum）" >&2
    exit 1
  fi
  if ! printf '%s' "${digest}" | grep -Eq '^[0-9a-f]{64}$'; then
    echo "无效的 SHA-256 摘要: ${file}" >&2
    exit 1
  fi
  printf '%s' "${digest}"
}

now_epoch_ms() {
  printf '%s000' "$(date +%s)"
}

sanitize_actor() {
  local raw="$1"
  printf '%s' "${raw}" | LC_ALL=C tr -cd 'a-zA-Z0-9._@-' | LC_ALL=C cut -c1-64
}

escape_sql_text() {
  # 控制字符替换为空格并按转义后长度截断，避免在严格 SQL 模式下截断转义序列或超出 VARCHAR(512)。
  local raw="$1"
  printf '%s' "${raw}" \
    | LC_ALL=C tr '\r\n\t\000-\037\177' ' ' \
    | awk '{
        s = $0; out = "";
        for (i = 1; i <= length(s); i++) {
          c = substr(s, i, 1);
          add = (c == "\\" ? "\\\\" : (c == "'"'"'" ? "'"'"''"'"'" : c));
          if (length(out) + length(add) > 512) break;
          out = out add;
        }
        print out;
      }'
}

ORDERED_SQL=(
  "ma1-foundation.sql"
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
  "custom-reconcile.sql"
  "p1-platform.sql"
  "p2-observability.sql"
  "p2-ai.sql"
  "upgrade-p0.sql"
  "upgrade-ma1.sql"
  "upgrade-mb2.sql"
  "upgrade-mb3.sql"
  "upgrade-mb4.sql"
)

is_known_version() {
  local target="$1"
  local s
  for s in "${ORDERED_SQL[@]}"; do
    if [ "${s%.sql}" = "${target}" ]; then
      return 0
    fi
  done
  return 1
}

SSL_ARGS=(--ssl-mode="${MYSQL_SSL_MODE}")
if [ -n "${MYSQL_SSL_CA}" ]; then
  SSL_ARGS+=(--ssl-ca="${MYSQL_SSL_CA}")
fi

TMP_DIR=""
DEFAULTS_FILE=""
LOCK_IN=""
LOCK_OUT=""
LOCK_ERR=""
ERR_FILE=""
LOCK_PID=""
LOCK_HELD="false"

terminate_lock_pid() {
  local pid="$1"
  local i=0
  if [ -z "${pid}" ] || ! kill -0 "${pid}" 2>/dev/null; then
    return 0
  fi
  kill "${pid}" 2>/dev/null || true
  while kill -0 "${pid}" 2>/dev/null && [ "${i}" -lt 20 ]; do
    sleep 0.1
    i=$((i + 1))
  done
  if kill -0 "${pid}" 2>/dev/null; then
    kill -9 "${pid}" 2>/dev/null || true
  fi
  wait "${pid}" 2>/dev/null || true
}

cleanup() {
  local exit_code=$?
  # 防止重复进入；INT/TERM 经独立 trap 转为 exit，保证清理逻辑仅在 EXIT 时执行一次。
  trap - EXIT INT TERM
  if [ "${LOCK_HELD}" = "true" ] && [ -n "${LOCK_PID}" ] && kill -0 "${LOCK_PID}" 2>/dev/null; then
    printf "SELECT RELEASE_LOCK('%s');\nQUIT;\n" "${MIGRATION_LOCK_NAME}" >&3 2>/dev/null || true
    # 立即关闭写端向锁会话投递 EOF，避免子进程卡死时等待无限阻塞并导致明文 mysql.cnf 残留。
    exec 3>&- 2>/dev/null || true
    IFS= read -r -t 5 _ <&4 || true
    exec 4<&- 2>/dev/null || true
    if kill -0 "${LOCK_PID}" 2>/dev/null; then
      local i=0
      while kill -0 "${LOCK_PID}" 2>/dev/null && [ "${i}" -lt 10 ]; do
        sleep 0.1
        i=$((i + 1))
      done
    fi
    if kill -0 "${LOCK_PID}" 2>/dev/null; then
      terminate_lock_pid "${LOCK_PID}"
    else
      wait "${LOCK_PID}" 2>/dev/null || true
    fi
  else
    exec 3>&- 2>/dev/null || true
    exec 4<&- 2>/dev/null || true
    if [ -n "${LOCK_PID}" ]; then
      terminate_lock_pid "${LOCK_PID}"
    fi
  fi
  if [ -n "${TMP_DIR}" ] && [ -d "${TMP_DIR}" ]; then
    rm -rf "${TMP_DIR}"
  fi
  return "${exit_code}"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM

if [ "${DRY_RUN}" = "true" ]; then
  for sql in "${ORDERED_SQL[@]}"; do
    validate_script_name "${sql}"
    version="${sql%.sql}"
    validate_version "${version}"
    file="${SQL_DIR}/${sql}"
    if [ ! -f "${file}" ]; then
      echo "缺失迁移脚本: ${file}" >&2
      exit 1
    fi
    checksum="$(sha256_file "${file}")"
    echo "[DRY-RUN] version=${version} script=${sql} sha256=${checksum} (ssl=${MYSQL_SSL_MODE})"
  done
  echo "MySQL schema dry-run complete (${#ORDERED_SQL[@]} scripts)."
  exit 0
fi

# 预先校验全部迁移脚本存在且命名合规，避免半途才发现缺失文件。
for sql in "${ORDERED_SQL[@]}"; do
  validate_script_name "${sql}"
  validate_version "${sql%.sql}"
  if [ ! -f "${SQL_DIR}/${sql}" ]; then
    echo "缺失迁移脚本: ${SQL_DIR}/${sql}" >&2
    exit 1
  fi
done

umask 077
TMP_DIR="$(mktemp -d)"
DEFAULTS_FILE="${TMP_DIR}/mysql.cnf"
ERR_FILE="${TMP_DIR}/mysql.err"
LOCK_IN="${TMP_DIR}/lock.in"
LOCK_OUT="${TMP_DIR}/lock.out"
LOCK_ERR="${TMP_DIR}/lock.err"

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
chmod 600 "${DEFAULTS_FILE}"

# 仅以无 MYSQL_PWD 的干净子进程执行 mysql，且通过常驻会话保持 GET_LOCK 直到脚本退出。
mysql_query() {
  local query="$1"
  env -u MYSQL_PWD mysql \
    --defaults-extra-file="${DEFAULTS_FILE}" \
    "${SSL_ARGS[@]}" \
    --default-character-set=utf8mb4 \
    -N -B -e "${query}" \
    -- "${MYSQL_DATABASE}"
}

acquire_lock() {
  mkfifo "${LOCK_IN}" "${LOCK_OUT}"
  exec 3<>"${LOCK_IN}"
  exec 4<>"${LOCK_OUT}"
  env -u MYSQL_PWD mysql \
    --defaults-extra-file="${DEFAULTS_FILE}" \
    "${SSL_ARGS[@]}" \
    --default-character-set=utf8mb4 \
    --unbuffered -N -B \
    -- "${MYSQL_DATABASE}" <&3 >&4 2>"${LOCK_ERR}" &
  LOCK_PID=$!
  printf "SELECT GET_LOCK('%s', %d);\n" "${MIGRATION_LOCK_NAME}" "${MIGRATION_LOCK_TIMEOUT}" >&3
  local got=""
  if ! IFS= read -r -t 20 got <&4; then
    echo "获取迁移互斥锁失败（连接异常或超时）" >&2
    [ -s "${LOCK_ERR}" ] && cat "${LOCK_ERR}" >&2
    exit 1
  fi
  got="${got%$'\r'}"
  if [ "${got}" != "1" ]; then
    echo "获取迁移互斥锁失败（GET_LOCK 返回: ${got:-<empty>}），可能存在并发迁移" >&2
    [ -s "${LOCK_ERR}" ] && cat "${LOCK_ERR}" >&2
    exit 1
  fi
  LOCK_HELD="true"
}

acquire_lock

APPLIED_BY="$(sanitize_actor "${MIGRATION_APPLIED_BY:-${MYSQL_USER}}")"
if [ -z "${APPLIED_BY}" ]; then
  APPLIED_BY="schema-script"
fi

# 首次建库先应用 ma1-foundation.sql 确保 edi_schema_migration 台账存在。
bootstrapped_ma1="false"
ledger_exists="$(mysql_query "SHOW TABLES LIKE 'edi_schema_migration';" | tr -d '\r')"
if [ -z "${ledger_exists}" ]; then
  echo "Bootstrapping ma1-foundation.sql -> ${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE} (ssl=${MYSQL_SSL_MODE})"
  if ! env -u MYSQL_PWD mysql \
    --defaults-extra-file="${DEFAULTS_FILE}" \
    "${SSL_ARGS[@]}" \
    --default-character-set=utf8mb4 \
    -- "${MYSQL_DATABASE}" < "${SQL_DIR}/ma1-foundation.sql" 2>"${ERR_FILE}"; then
    echo "初始化迁移台账失败: ma1-foundation.sql" >&2
    [ -s "${ERR_FILE}" ] && cat "${ERR_FILE}" >&2
    exit 1
  fi
  bootstrapped_ma1="true"
fi

# 全局 Fail-Closed 门禁：存在任何 RUNNING 残留立即拒绝执行。
running_rows="$(mysql_query "SELECT version FROM edi_schema_migration WHERE status='RUNNING' ORDER BY version;" | tr -d '\r')"
if [ -n "${running_rows}" ]; then
  echo "检测到未完成的 RUNNING 迁移记录，拒绝继续执行: ${running_rows}" >&2
  exit 1
fi

# 若存在不属于当前脚本列表的 FAILED 版本，也必须人工核查后再执行。
failed_versions=()
failed_raw="$(mysql_query "SELECT version FROM edi_schema_migration WHERE status='FAILED' ORDER BY version;" | tr -d '\r')"
if [ -n "${failed_raw}" ]; then
  while IFS= read -r fv; do
    [ -z "${fv}" ] && continue
    if ! is_known_version "${fv}"; then
      echo "检测到未知 FAILED 迁移版本，拒绝继续执行: ${fv}" >&2
      exit 1
    fi
    failed_versions+=("${fv}")
  done <<< "${failed_raw}"
fi

check_no_other_failed() {
  local current_version="$1"
  local fv
  if [ "${#failed_versions[@]}" -eq 0 ]; then
    return 0
  fi
  for fv in "${failed_versions[@]}"; do
    if [ "${fv}" != "${current_version}" ]; then
      echo "存在其它未恢复的 FAILED 迁移版本 (${fv})，拒绝执行 ${current_version}" >&2
      exit 1
    fi
  done
}

remove_failed_version() {
  local target="$1"
  local remaining=()
  local fv
  if [ "${#failed_versions[@]}" -eq 0 ]; then
    return 0
  fi
  for fv in "${failed_versions[@]}"; do
    if [ "${fv}" != "${target}" ]; then
      remaining+=("${fv}")
    fi
  done
  failed_versions=("${remaining[@]+"${remaining[@]}"}")
}

for sql in "${ORDERED_SQL[@]}"; do
  version="${sql%.sql}"
  file="${SQL_DIR}/${sql}"
  checksum="$(sha256_file "${file}")"

  row="$(mysql_query "SELECT status, checksum_sha256 FROM edi_schema_migration WHERE version='${version}';" | tr -d '\r')"
  existing_status=""
  existing_checksum=""
  if [ -n "${row}" ]; then
    IFS=$'\t' read -r existing_status existing_checksum <<< "${row}"
  fi

  if [ "${existing_status}" = "APPLIED" ]; then
    if [ "${existing_checksum}" != "${checksum}" ]; then
      echo "校验和不一致，禁止篡改已应用脚本: version=${version} script=${sql} expected=${existing_checksum} actual=${checksum}" >&2
      exit 1
    fi
    echo "[SKIP] version=${version} script=${sql} status=APPLIED sha256=${checksum}"
    continue
  fi

  if [ "${existing_status}" = "RUNNING" ]; then
    echo "迁移版本处于 RUNNING 状态，拒绝重入: version=${version}" >&2
    exit 1
  fi

  # 仅允许在无其它 FAILED 版本时执行新版本，或精确重试唯一的 FAILED 版本。
  check_no_other_failed "${version}"

  started_ms="$(now_epoch_ms)"
  if [ "${existing_status}" = "FAILED" ]; then
    updated="$(mysql_query "UPDATE edi_schema_migration SET script_name='${sql}', checksum_sha256='${checksum}', status='RUNNING', applied_by='${APPLIED_BY}', started_at=${started_ms}, finished_at=NULL, error_summary=NULL WHERE version='${version}' AND status='FAILED'; SELECT ROW_COUNT();" | tr -d '\r' | tail -n 1)"
    if [ "${updated}" != "1" ]; then
      echo "抢占 FAILED 迁移版本重试状态失败: version=${version}" >&2
      exit 1
    fi
  elif [ -z "${existing_status}" ]; then
    mysql_query "INSERT INTO edi_schema_migration(version, script_name, checksum_sha256, status, applied_by, started_at, finished_at, error_summary) VALUES('${version}', '${sql}', '${checksum}', 'RUNNING', '${APPLIED_BY}', ${started_ms}, NULL, NULL);" >/dev/null
  else
    echo "未知迁移状态 (${existing_status}): version=${version}" >&2
    exit 1
  fi

  if [ "${bootstrapped_ma1}" = "true" ] && [ "${sql}" = "ma1-foundation.sql" ]; then
    echo "Recorded bootstrapped ${sql} (version=${version}, sha256=${checksum})"
  else
    echo "Applying ${sql} (version=${version}) -> ${MYSQL_HOST}:${MYSQL_PORT}/${MYSQL_DATABASE} (ssl=${MYSQL_SSL_MODE})"
    : > "${ERR_FILE}"
    if ! env -u MYSQL_PWD mysql \
      --defaults-extra-file="${DEFAULTS_FILE}" \
      "${SSL_ARGS[@]}" \
      --default-character-set=utf8mb4 \
      -- "${MYSQL_DATABASE}" < "${file}" 2>"${ERR_FILE}"; then
      err_summary="$(escape_sql_text "$(cat "${ERR_FILE}")")"
      failed_ms="$(now_epoch_ms)"
      mysql_query "UPDATE edi_schema_migration SET status='FAILED', finished_at=${failed_ms}, error_summary='${err_summary}' WHERE version='${version}' AND status='RUNNING';" >/dev/null || true
      echo "迁移失败: ${sql} (version=${version})" >&2
      [ -s "${ERR_FILE}" ] && cat "${ERR_FILE}" >&2
      exit 1
    fi
  fi

  finished_ms="$(now_epoch_ms)"
  mysql_query "UPDATE edi_schema_migration SET status='APPLIED', finished_at=${finished_ms}, error_summary=NULL WHERE version='${version}' AND status='RUNNING';" >/dev/null
  remove_failed_version "${version}"
done

echo "MySQL schema baseline & incremental upgrades complete (${#ORDERED_SQL[@]} scripts)."
