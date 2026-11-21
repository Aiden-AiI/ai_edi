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
PORT="${PORT:-8091}"

# 数据卷：默认用命名卷（docker rm 不删卷）；也可用宿主机目录，例如
#   AS2_DATA_VOLUME=/srv/ai-edi/as2 LOG_VOLUME=/srv/ai-edi/log ./start.sh
AS2_DATA_VOLUME="${AS2_DATA_VOLUME:-ai-edi-as2}"
LOG_VOLUME="${LOG_VOLUME:-ai-edi-log}"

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

# 停止并删除旧容器；卷仍然保留
docker rm -f "${CONTAINER_NAME}" >/dev/null 2>&1 || true

docker run --name "${CONTAINER_NAME}" \
  -p "${PORT}:${PORT}" \
  -e SPRING_PROFILES_ACTIVE=prod \
  -e DB_URL \
  -e DB_USERNAME \
  -e DB_PASSWORD \
  -e EDI_AS2_KEYSTORE_PASSWORD \
  -e EDI_OA_AUTH_ENABLED \
  -e EDI_OA_BASE_URL \
  -e EDI_SESSION_COOKIE_SECURE \
  ${EDI_AS2_ADMIN_TOKEN:+-e EDI_AS2_ADMIN_TOKEN} \
  -e EDI_AS2_DATA_DIR=/data/as2 \
  -v "${AS2_DATA_VOLUME}:/data/as2" \
  -v "${LOG_VOLUME}:/data/edi/log" \
  --restart unless-stopped \
  -d "${IMAGE_NAME}"

echo "容器部署成功 ${CONTAINER_NAME}（AS2 数据卷 ${AS2_DATA_VOLUME}，日志卷 ${LOG_VOLUME}）"

docker logs -f "${CONTAINER_NAME}"
