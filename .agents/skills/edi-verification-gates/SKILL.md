---
name: edi-verification-gates
description: >-
  Standard verification and local runtime workflow for ai-edi: JDK 17 locking,
  scripts/ci.sh, scripts/test-java.sh (functional/protocol/load), frontend
  typecheck/lint/test/build, secret & schema baseline scans, and scripts/dev.sh.
  Use before finishing any backend, frontend, or config change.
---

# EDI 验证门禁与本地运行指南

本 Skill 帮助在 `ai-edi` 中按改动范围选择正确的验证门禁，避免 JDK 版本错误、遗漏基线检查或误触真实分销商。详细说明参见 [docs/dev-ops/java-test-gates.md](../../../docs/dev-ops/java-test-gates.md)。

## 1. 环境前提

- **强制 JDK 17**：机器默认高版本 JDK 会导致 Mockito / ByteBuddy 插桩失败。执行 Maven 或脚本前确认：
  ```bash
  export JAVA_HOME=$(/usr/libexec/java_home -v 17)
  java -version
  ```
- **前端目录**：所有 npm 命令必须在 `frontend/ai-edi-frontend` 执行（或使用 `npm --prefix frontend/ai-edi-frontend`），需要 Node >= 20.19。

## 2. 按改动范围选择门禁

| 改动范围 | 必跑命令 |
| --- | --- |
| 日常通用改动（后端/前端/SQL） | `bash scripts/ci.sh` |
| AS2 / X12 / 850 / 855 / 856 / 846 / 997 核心协议链路 | `./scripts/test-java.sh protocol`（或 `bash scripts/ci.sh --wire`） |
| 并发策略 / 吞吐 / 846 大文件性能改动 | `./scripts/test-java.sh load` |
| 仅前端改动 | `npm --prefix frontend/ai-edi-frontend run typecheck && npm --prefix frontend/ai-edi-frontend run lint && npm --prefix frontend/ai-edi-frontend run test && npm --prefix frontend/ai-edi-frontend run build` |
| 建表 SQL / 配置安全改动 | `python3 scripts/check-database-secrets.py && python3 scripts/check-schema-baseline.py` |

离线缓存完整时可加 `MAVEN_OFFLINE=true ./scripts/test-java.sh protocol`。

## 3. 检查测试报告的纪律

- 查看各模块 `target/surefire-reports/TEST-*.xml` 时，区分 `tests`、`failures`、`errors`、`skipped`；**绝不将 skipped 统计为通过**，绝不混用修改前的旧报告。
- `ApiTest` 报告必须存在且执行通过；核心链路回归需确认 `As2ApiTest` 等报告已更新。
- 单项 `-Dtest=...` 仅用于定位问题，不能替代对应层级的全量门禁。
- 协议测试仅使用本地端口、临时证书与 H2，**严禁向真实分销商地址发送测试报文**。

## 4. 本地打包与启动联调

- 一键构建前后端并启动（前后端共用 `8091` 端口，日志在 `data/dev/backend.log`）：
  ```bash
  bash scripts/dev.sh restart
  bash scripts/dev.sh status
  bash scripts/dev.sh stop
  ```
- 需要前端热更新时：
  ```bash
  cd frontend/ai-edi-frontend
  npm run dev --workspace web -- --host 127.0.0.1 --port 5173
  ```
- 离线打包跳过前端构建（`mvn -o package -DskipFrontend=true`）前，必须先手动执行 `npm --prefix frontend/ai-edi-frontend run build`，否则 JAR 会打入旧静态资源。
