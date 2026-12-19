#!/usr/bin/env bash
# 容器部署脚本。
#
# 关键点（此前版本会丢数据）：
#   1. AS2 原文/MDN/证书必须落在卷上，否则 `docker rm` 会连同数据一起删除；
#   2. 生产必须显式使用 prod profile，不能落到缺省的 dev；
#   3. 数据库凭据与 AS2 密钥必须由环境注入，缺失即退出。
set -euo pipefail

CONTAINER_NAME="${CONTAINER_NAME:-ai-edi}"
IMAGE_NAME="${IMAGE_NAME:-system/ai-edi:1.0-SNAPSHOT}"
BIND_HOST="${BIND_HOST:-127.0.0.1}"
PORT="${PORT:-8091}"

# 数据卷：默认用命名卷（docker rm 不删卷）；也可用宿主机目录，例如
#   AS2_DATA_VOLUME=/srv/ai-edi/as2 EDI_DATA_VOLUME=/srv/ai-edi/data LOG_VOLUME=/srv/ai-edi/log ./start.sh
AS2_DATA_VOLUME="${AS2_DATA_VOLUME:-ai-edi-as2}"
EDI_DATA_VOLUME="${EDI_DATA_VOLUME:-ai-edi-data}"
LOG_VOLUME="${LOG_VOLUME:-ai-edi-log}"
# 停机宽限期必须覆盖 Tomcat 65s 优雅停机 + 43s 并发后台池排空 + 12s 数据库连接池收尾
STOP_GRACE_SECONDS="${STOP_GRACE_SECONDS:-120}"

require() {
  local name="$1"
  if [ -z "${!name:-}" ]; then
    echo "缺少必需环境变量 ${name}" >&2
    echo "请用 .env 或 shell 环境注入；参考 .env.example" >&2
    exit 1
  fi
}

# 生产配置必须是 prod，防止镜像缺省连到 dev 库
if [ "${SPRING_PROFILES_ACTIVE:-}" != "prod" ]; then
  echo "SPRING_PROFILES_ACTIVE 必须显式设为 prod（当前='${SPRING_PROFILES_ACTIVE:-}'）" >&2
  exit 1
fi

for v in DB_URL DB_USERNAME DB_PASSWORD EDI_AS2_KEYSTORE_PASSWORD; do
  require "$v"
done

if [ "${#EDI_AS2_KEYSTORE_PASSWORD}" -lt 16 ]; then
  echo "EDI_AS2_KEYSTORE_PASSWORD 长度不能少于 16 个字符" >&2
  exit 1
fi
if [ -n "${EDI_CREDENTIAL_MASTER_KEY:-}" ] && [ "${#EDI_CREDENTIAL_MASTER_KEY}" -lt 16 ]; then
  echo "EDI_CREDENTIAL_MASTER_KEY 长度不能少于 16 个字符" >&2
  exit 1
fi
if [ -n "${EDI_CREDENTIAL_PREVIOUS_KEY:-}" ] && [ "${#EDI_CREDENTIAL_PREVIOUS_KEY}" -lt 16 ]; then
  echo "EDI_CREDENTIAL_PREVIOUS_KEY 长度不能少于 16 个字符" >&2
  exit 1
fi

# 管理接口认证：默认走公司 OA 统一身份登录；只有在明确关闭 OA 时才必须提供静态令牌。
if [ "${EDI_OA_AUTH_ENABLED:-true}" = "true" ]; then
  : "${EDI_OA_BASE_URL:=https://ytoms-api.cht-group.net}"
  export EDI_OA_BASE_URL
  echo "管理台认证：公司 OA（${EDI_OA_BASE_URL}）"
else
  require EDI_AS2_ADMIN_TOKEN
  if [ "${#EDI_AS2_ADMIN_TOKEN}" -lt 32 ]; then
    echo "关闭 OA 登录时必须提供至少 32 个字符的 EDI_AS2_ADMIN_TOKEN" >&2
    exit 1
  fi
fi

echo "容器部署开始 ${CONTAINER_NAME}"

# 优雅停止旧容器（给 Spring 65s 优雅停机与在途工作流排空窗口），严禁直接 docker rm -f (SIGKILL) 截断交易
if docker ps -a --format '{{.Names}}' | grep -Fxq "${CONTAINER_NAME}"; then
  echo "正在优雅停止旧容器 ${CONTAINER_NAME}（等待上限 ${STOP_GRACE_SECONDS}s）..."
  docker stop -t "${STOP_GRACE_SECONDS}" "${CONTAINER_NAME}" >/dev/null || true
  docker rm "${CONTAINER_NAME}" >/dev/null || true
fi

docker run --name "${CONTAINER_NAME}" \
  -p "${BIND_HOST}:${PORT}:8091" \
  -e SPRING_PROFILES_ACTIVE=prod \
  -e DB_URL \
  -e DB_USERNAME \
  -e DB_PASSWORD \
  -e EDI_AS2_KEYSTORE_PASSWORD \
  -e EDI_OA_AUTH_ENABLED \
  -e EDI_OA_BASE_URL \
  -e EDI_SESSION_COOKIE_SECURE \
  ${EDI_AS2_ADMIN_TOKEN:+-e EDI_AS2_ADMIN_TOKEN} \
  ${EDI_CREDENTIAL_MASTER_KEY:+-e EDI_CREDENTIAL_MASTER_KEY} \
  ${EDI_CREDENTIAL_PREVIOUS_KEY:+-e EDI_CREDENTIAL_PREVIOUS_KEY} \
  ${EDI_AS2_TRUSTED_PROXIES:+-e EDI_AS2_TRUSTED_PROXIES} \
  ${EDI_AUTH_TRUSTED_PROXIES:+-e EDI_AUTH_TRUSTED_PROXIES} \
  ${EDI_OUTBOUND_ALLOWED_HOSTS:+-e EDI_OUTBOUND_ALLOWED_HOSTS} \
  ${EDI_OUTBOUND_ALLOWED_CIDRS:+-e EDI_OUTBOUND_ALLOWED_CIDRS} \
  ${EDI_SHADOW_ENABLED:+-e EDI_SHADOW_ENABLED} \
  ${EDI_LOCAL_AUTH_ENABLED:+-e EDI_LOCAL_AUTH_ENABLED} \
  -e EDI_AS2_DATA_DIR=/data/as2 \
  -e EDI_STORAGE_ROOT=/data/edi \
  -v "${AS2_DATA_VOLUME}:/data/as2" \
  -v "${EDI_DATA_VOLUME}:/data/edi" \
  -v "${LOG_VOLUME}:/data/edi/log" \
  --stop-timeout "${STOP_GRACE_SECONDS}" \
  --restart unless-stopped \
  -d "${IMAGE_NAME}"

echo "容器部署成功 ${CONTAINER_NAME}（AS2 数据卷 ${AS2_DATA_VOLUME}，业务数据卷 ${EDI_DATA_VOLUME}，日志卷 ${LOG_VOLUME}）"

docker logs -f "${CONTAINER_NAME}"
