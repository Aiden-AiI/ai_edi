# AI_EDI React 前端工作区

这是本项目唯一的前端应用，使用 npm workspaces。

- `apps/web`：Vite + React + TypeScript 业务页面及测试。
- `packages/ui`：共享 shadcn Mira / Base UI 组件与样式。

启动、验证与 Maven 自动部署方式见 [前端说明](../README.md)。

安装基础组件时在此目录执行：

```sh
npx shadcn@latest add <组件名> -c apps/web
```

业务应用中通过 `@workspace/ui/components/*` 引用共享组件。
