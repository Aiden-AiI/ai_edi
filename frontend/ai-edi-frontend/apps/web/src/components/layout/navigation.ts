/** 左侧主导航收敛为 4 个工作区；AI 助手作为顶栏全局独立入口，保留原路由与面包屑口径。 */
export const WORKSPACE_GROUPS = ["工作台", "单据", "接入", "治理"] as const
export const GLOBAL_AI_GROUP = "AI 助手"
export const CUSTOM_RECONCILE_ROUTE = "custom-reconcile"

/** Sections of a page reached from the sidebar; the first one is the page's default. */
export const subNavigation: Record<string, [string, string][]> = {
  "ai-settings": [
    ["model", "模型与角色"],
    ["agent", "Agent 运行"],
    ["mcp", "MCP 工具"],
    ["logs", "日志连接"],
    ["analysis", "自动分析"],
  ],
  "edi-settings": [
    ["runtime", "运行参数"],
    ["archive", "归档"],
  ],
  exceptions: [
    ["exceptions", "异常工单"],
    ["reconcile", "全链路对账"],
  ],
  inventory: [
    ["batches", "库存批次"],
    ["imap", "邮箱接入与隔离区"],
  ],
}
export function currentTab(path: string, tab: string) {
  if (path === "ai-settings" && tab === "providers") return "model"
  const tabs = subNavigation[path]
  if (!tabs) return ""
  return tabs.some(([id]) => id === tab) ? tab : tabs[0]![0]
}
