---
paths:
  - "frontend/ai-edi-frontend/apps/web/src/**/*.ts"
  - "frontend/ai-edi-frontend/apps/web/src/**/*.tsx"
  - "frontend/ai-edi-frontend/apps/web/src/**/*.css"
  - "frontend/ai-edi-frontend/packages/ui/src/**/*.ts"
  - "frontend/ai-edi-frontend/packages/ui/src/**/*.tsx"
  - "frontend/ai-edi-frontend/package.json"
  - "frontend/ai-edi-frontend/apps/web/package.json"
---

# Frontend Rules

## Structure & Packaging

- 唯一前端源码目录：`frontend/ai-edi-frontend/`（Turborepo：`apps/web` 为管理台应用，`packages/ui` 为共享 UI 组件）。
- 禁止修改 `ai-edi-app/target/classes/static/` 构建副本；Maven 打包时自动构建并打入 JAR 的 `static/`。
- 禁止在仓库根目录放置 `apps/`、`package.json` 或 `package-lock.json`（`scripts/git-pre-commit.sh` 会拦截）。
- 页面放在 `apps/web/src/pages/`，通用组件放在 `apps/web/src/components/`，API 服务放在 `apps/web/src/services/`，共享类型放在 `apps/web/src/types/`，自定义 Hook 放在 `apps/web/src/hooks/`。

## API & Auth

- 所有接口请求复用 `apps/web/src/services/api.ts`，统一携带 `authHeaders()` 并通过 `ApiError` 处理错误。
- 管理令牌仅经 `authStore` 存入 `sessionStorage`，禁止写入 `localStorage`；通过 `?token=...` 引导后立刻从地址栏清理。
- 遵循现有按业务拆分的 service 文件（`edi.ts`、`workflows.ts`、`mapping.ts`、`order855.ts`、`order856.ts`、`inventory846.ts`、`webhook.ts`、`portLogs.ts`、`ai.ts` 等），不要在页面组件里散落裸 `fetch` 配置。

## UI & Interaction

- 延续 React 19 + TailwindCSS 4 + `@workspace/ui` + `@hugeicons/react` + `@xyflow/react` + `@tanstack/react-table` + `echarts` 技术栈，不引入新的 UI 框架。
- 表单与操作按钮必须处理 loading、disabled、error 与保存反馈状态（复用 `services/saveFeedback.ts` 等既有模式）。
- 涉及报文原文/MDN/997 查看时，保留原始字节下载与原始文本/格式化切换能力，不破坏原文可读性。

## Verification

- 前端改动后在 `frontend/ai-edi-frontend/` 运行：
  - `npm run typecheck`
  - `npm run lint`
  - `npm run test`
  - `npm run build`
- 离线执行 `mvn -o package -DskipFrontend=true` 前必须先自行完成前端 `npm run build`，避免打入过期静态资源。
