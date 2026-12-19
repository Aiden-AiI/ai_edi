import { preloadPage } from "@/services/pageModules"
import { GLOBAL_AI_GROUP, currentTab, subNavigation } from "./navigation"
import { hasPermission, useAiHealth, usePrincipal } from "@/hooks/usePrincipal"
import { useTheme } from "@/components/theme-provider"
import type { AdminSession } from "@/services/adminAuth"
import { useEffect, useRef, useState } from "react"
import type { ReactNode } from "react"
import { Button } from "@workspace/ui/components/button"
import { TooltipProvider } from "@workspace/ui/components/tooltip"
import { CommandPalette } from "./CommandPalette"

const SIDEBAR_STORAGE_KEY = "edi_sidebar_collapsed"

export const navigation: [string, string, string][] = [
  // 4 个核心工作区（对齐 24-CONSOLE-UI-DESIGN-SPEC §2；默认落点保持 dashboard）
  ["dashboard", "运行概览", "工作台"],
  ["work-items", "我的待办", "工作台"],
  ["custom-reconcile", "业务对账", "工作台"],
  ["monitoring", "运行监控", "工作台"],
  ["exceptions", "异常中心", "工作台"],
  ["alerts", "告警与证书", "工作台"],
  ["messages", "报文记录", "单据"],
  ["order-sync", "订单同步", "单据"],
  ["confirmations", "订单确认", "单据"],
  ["shipments", "发货记录", "单据"],
  ["invoices", "发票记录", "单据"],
  ["inventory", "库存同步", "单据"],
  ["partners", "交易伙伴", "接入"],
  ["flows", "工作流", "接入"],
  ["governance", "权限与审计", "治理"],
  ["edi-settings", "EDI 设置", "治理"],
  ["ai-settings", "AI 配置", "治理"],
  // 全局 AI 助手独立入口（不占左侧 4 格导航，保留用于面包屑、标题与 ⌘K 检索）
  ["ai-chat", "AI 对话", GLOBAL_AI_GROUP],
  ["ai-analysis", "AI 分析", GLOBAL_AI_GROUP],
]

function NavIcon({ page }: { page: string }) {
  const paths: Record<string, string> = {
    dashboard: "M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z",
    "work-items": "M4 6h16 M4 12h10 M4 18h10 M16 14l2 2 4-4",
    "custom-reconcile": "M4 7h10 M4 12h7 M4 17h10 M17 7v10 M14 14l3 3 3-3",
    messages: "M5 3h14v18H5z M8 8h8 M8 12h8 M8 16h5",
    "order-sync": "M4 5h16v14H4z M8 9h8 M8 13h5",
    confirmations: "M5 3h14v18H5z M8 8h8 M8 14l3 3 5-6",
    inventory: "M3 7h18v14H3z M3 7l9-4 9 4 M12 7v14 M7 12h3 M15 12h3",
    shipments:
      "M3 6h11v12H3z M14 10h4l3 4v4h-7 M6 18a2 2 0 1 0 4 0 M15 18a2 2 0 1 0 4 0",
    invoices: "M5 3h14v18l-3-2-2 2-2-2-2 2-2-2-3 2V3z M8 8h8 M8 12h6",
    monitoring: "M3 12h4l3-7 4 14 3-7h4",
    exceptions: "M12 3L2 20h20L12 3z M12 9v5 M12 17h.01",
    alerts: "M6 8a6 6 0 1 1 12 0c0 5 2 7 2 7H4s2-2 2-7 M10 19a2 2 0 0 0 4 0",
    partners: "M8 7a4 4 0 1 0 8 0a4 4 0 1 0-8 0 M4 21v-3a8 6 0 0 1 16 0v3",
    flows: "M3 5h6v6H3z M15 13h6v6h-6z M9 8h9v5",
    "edi-settings": "M4 4h16v16H4z M8 8h8 M8 12h8 M8 16h5",
    "ai-settings": "M8 8h8v8H8z M12 3v5 M12 16v5 M3 12h5 M16 12h5",
    "ai-analysis": "M4 20V4 M4 20h16 M8 16v-4 M12 16V8 M16 16V5",
    "ai-chat": "M4 4h16v12H9l-5 4z M8 8h8 M8 12h5",
    governance: "M12 3l7 3v6c0 5-3.5 8-7 9-3.5-1-7-4-7-9V6z",
  }
  return (
    <span className="nav-icon-wrap" aria-hidden="true">
      <svg
        width="16"
        height="16"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        strokeWidth="1.65"
        strokeLinecap="round"
        strokeLinejoin="round"
      >
        <path d={paths[page] ?? paths.dashboard} />
      </svg>
    </span>
  )
}

function readCollapsedPreference(): boolean {
  try {
    return window.localStorage.getItem(SIDEBAR_STORAGE_KEY) === "1"
  } catch {
    return false
  }
}

function operatorInitials(label: string): string {
  const clean = label.trim()
  if (!clean) return "ED"
  return clean.slice(0, 2).toUpperCase()
}

export function AppShell({
  path,
  tab = "",
  session,
  onLogout,
  children,
}: {
  path: string
  tab?: string
  session?: AdminSession
  onLogout?: () => void
  children: ReactNode
}) {
  const [menu, setMenu] = useState(false)
  const [collapsed, setCollapsed] = useState(readCollapsedPreference)
  const [paletteOpen, setPaletteOpen] = useState(false)
  const [aiMenuOpen, setAiMenuOpen] = useState(false)
  const menuButtonRef = useRef<HTMLButtonElement>(null)
  const sidebarRef = useRef<HTMLElement>(null)
  const aiWrapRef = useRef<HTMLDivElement>(null)
  const aiButtonRef = useRef<HTMLButtonElement>(null)
  const principal = usePrincipal()
  const aiHealth = useAiHealth()
  const { resolvedTheme, toggleTheme } = useTheme()

  const visibleNavigation = navigation.filter(
    ([route]) =>
      (route !== "governance" && route !== "alerts") ||
      hasPermission(principal, "SYSTEM_ADMIN")
  )
  const sidebarNavigation = visibleNavigation.filter(
    ([, , group]) => group !== GLOBAL_AI_GROUP
  )
  const current = navigation.find((r) => r[0] === path)
  const currentName = current?.[1] ?? "模块未开放"
  const currentGroup = current?.[2] ?? "控制面"
  const activeSubId = currentTab(path, tab)
  const activeSubLabel = subNavigation[path]?.find(
    ([id]) => id === activeSubId
  )?.[1]

  const operatorName =
    principal?.displayName ||
    principal?.account ||
    session?.displayName ||
    session?.account ||
    "EDI 运维台"
  const operatorRole = principal?.role || session?.role || ""
  const operatorScope = principal
    ? principal.partnerScopes?.includes("*")
      ? "全部交易伙伴"
      : `${principal.partnerScopes?.length ?? 0} 个受限伙伴`
    : "业务协同 · 确定性内核"

  const closeMenu = (restoreFocus = false) => {
    setMenu(false)
    if (restoreFocus) menuButtonRef.current?.focus()
  }

  const navigateFromMenu = () => {
    setMenu(false)
    // 路由切换后把读屏与键盘焦点交给新页面，避免留在即将隐藏的抽屉中。
    requestAnimationFrame(() =>
      document.getElementById("main")?.focus({ preventScroll: true })
    )
  }

  const toggleCollapsed = () => {
    setCollapsed((prev) => {
      const next = !prev
      try {
        window.localStorage.setItem(SIDEBAR_STORAGE_KEY, next ? "1" : "0")
      } catch {
        // 忽略受限存储环境
      }
      return next
    })
  }

  useEffect(() => {
    document.title = currentName + " · 智能 EDI 协同平台"
  }, [currentName])

  // 全局 Cmd/Ctrl + K 快捷命令监听
  useEffect(() => {
    const handleGlobalKey = (event: KeyboardEvent) => {
      if ((event.metaKey || event.ctrlKey) && event.key.toLowerCase() === "k") {
        event.preventDefault()
        setMenu(false)
        setPaletteOpen((prev) => !prev)
      }
    }
    window.addEventListener("keydown", handleGlobalKey)
    return () => window.removeEventListener("keydown", handleGlobalKey)
  }, [])

  useEffect(() => {
    if (!menu) return
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = "hidden"
    sidebarRef.current?.querySelector<HTMLAnchorElement>("nav a")?.focus()
    const handleMenuKeyboard = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setMenu(false)
        menuButtonRef.current?.focus()
        return
      }
      if (event.key !== "Tab") return
      // 移动端抽屉打开时限制焦点范围，避免 Tab 移到遮罩后的业务操作。
      const controls = sidebarRef.current?.querySelectorAll<HTMLElement>(
        'a[href], button:not([disabled]), [tabindex="0"]'
      )
      if (!controls?.length) return
      const first = controls[0]
      const last = controls[controls.length - 1]
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault()
        first.focus()
      }
    }
    window.addEventListener("keydown", handleMenuKeyboard)
    return () => {
      document.body.style.overflow = previousOverflow
      window.removeEventListener("keydown", handleMenuKeyboard)
    }
  }, [menu])

  useEffect(() => {
    if (!aiMenuOpen) return
    const handleOutside = (event: MouseEvent) => {
      if (!aiWrapRef.current?.contains(event.target as Node)) {
        setAiMenuOpen(false)
      }
    }
    const handleEsc = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        setAiMenuOpen(false)
        aiButtonRef.current?.focus()
      }
    }
    document.addEventListener("mousedown", handleOutside)
    window.addEventListener("keydown", handleEsc)
    return () => {
      document.removeEventListener("mousedown", handleOutside)
      window.removeEventListener("keydown", handleEsc)
    }
  }, [aiMenuOpen])

  const aiPillState = !aiHealth
    ? { cls: "state-idle", label: "AI 助手" }
    : aiHealth.state === "AI_ON"
      ? { cls: "state-on", label: "AI 在线" }
      : aiHealth.state === "AI_OFF"
        ? { cls: "state-off", label: "规则模式（AI 已关闭）" }
        : aiHealth.state === "HALF_OPEN"
          ? { cls: "state-warn", label: "AI 探测中" }
          : { cls: "state-warn", label: "AI 已降级" }

  return (
    <TooltipProvider>
      <a
        className="skip-link"
        href="#main"
        onClick={(e) => {
          e.preventDefault()
          document.getElementById("main")?.focus()
        }}
      >
        跳到页面内容
      </a>
      <div
        className={"admin-shell" + (collapsed ? " sidebar-collapsed" : "")}
      >
        {menu && (
          <button
            className="nav-backdrop"
            aria-label="关闭导航遮罩"
            onClick={() => closeMenu(true)}
          />
        )}
        <aside
          ref={sidebarRef}
          id="main-navigation"
          className={"sidebar " + (menu ? "open" : "")}
          aria-label="工作台导航"
        >
          <button
            className="sidebar-close"
            aria-label="关闭导航"
            onClick={() => closeMenu(true)}
          >
            <svg
              viewBox="0 0 24 24"
              width="18"
              height="18"
              fill="none"
              stroke="currentColor"
              strokeWidth="1.8"
              aria-hidden="true"
            >
              <path d="M5 5l14 14M19 5L5 19" />
            </svg>
          </button>

          <div className="sidebar-header">
            <a
              className="brand"
              href="#/dashboard"
              aria-label="智能 EDI 协同平台，返回运行概览"
            >
              <span className="brand-mark" aria-hidden="true">
                <svg
                  viewBox="0 0 36 36"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.75"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                >
                  <path d="M9 10h10v8H9zM17 18h10v8H17z" />
                  <path d="M14 14h8M14 18v4M6 14h3M19 22h8M22 26v4" />
                </svg>
              </span>
              <span className="brand-copy">
                <strong>AI EDI</strong>
                <small>Control Plane</small>
              </span>
            </a>
            <button
              type="button"
              className="sidebar-collapse-btn"
              aria-label={collapsed ? "展开侧边栏" : "收起侧边栏"}
              title={collapsed ? "展开侧边栏" : "收起侧边栏"}
              onClick={toggleCollapsed}
            >
              <svg
                viewBox="0 0 20 20"
                width="15"
                height="15"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.6"
                strokeLinecap="round"
                strokeLinejoin="round"
                aria-hidden="true"
              >
                {collapsed ? (
                  <path d="M7 5l5 5-5 5M14 4v12" />
                ) : (
                  <path d="M13 5l-5 5 5 5M6 4v12" />
                )}
              </svg>
            </button>
          </div>

          <nav aria-label="主导航">
            {sidebarNavigation.map(([route, name, group], i) => (
              <div key={route}>
                {(i === 0 || sidebarNavigation[i - 1]![2] !== group) && (
                  <p className="nav-group">{group}</p>
                )}
                <a
                  href={"#/" + route}
                  data-route={route}
                  title={collapsed ? name : undefined}
                  className={path === route ? "active" : ""}
                  aria-current={path === route ? "page" : undefined}
                  onPointerEnter={() => preloadPage(route)}
                  onFocus={() => preloadPage(route)}
                  onPointerDown={() => preloadPage(route)}
                  onClick={navigateFromMenu}
                >
                  <NavIcon page={route} />
                  <span className="nav-item-label">{name}</span>
                </a>
                {path === route && subNavigation[route] && (
                  <div
                    className="nav-sub"
                    role="group"
                    aria-label={name + "子菜单"}
                  >
                    {subNavigation[route].map(([id, label]) => {
                      const active = activeSubId === id
                      return (
                        <a
                          key={id}
                          href={"#/" + route + "?tab=" + id}
                          className={active ? "active" : ""}
                          aria-current={active ? "page" : undefined}
                          onClick={navigateFromMenu}
                        >
                          {label}
                        </a>
                      )
                    })}
                  </div>
                )}
              </div>
            ))}
          </nav>

          <footer className="workspace-footer">
            <span className="operator-avatar" aria-hidden="true">
              {operatorInitials(operatorName)}
            </span>
            <span className="operator-meta">
              <span className="operator-name-row">
                <strong title={operatorName}>{operatorName}</strong>
                {operatorRole && (
                  <span className="operator-role-pill">{operatorRole}</span>
                )}
              </span>
              <small title={operatorScope}>{operatorScope}</small>
            </span>
            {onLogout && session && (
              <button
                type="button"
                className="operator-logout"
                aria-label="退出登录"
                title="退出登录"
                onClick={onLogout}
              >
                <svg
                  viewBox="0 0 20 20"
                  width="15"
                  height="15"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.65"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  aria-hidden="true"
                >
                  <path d="M8 4H5a1 1 0 0 0-1 1v10a1 1 0 0 0 1 1h3M13 14l4-4-4-4M17 10H8" />
                </svg>
              </button>
            )}
          </footer>
        </aside>

        <div className="workspace min-w-0">
          <header className="workspace-topbar" aria-label="工作台顶栏">
            <div className="topbar-left">
              <Button
                ref={menuButtonRef}
                variant="outline"
                className="menu-button topbar-menu-btn"
                aria-label="切换导航"
                aria-expanded={menu}
                aria-controls="main-navigation"
                onClick={() => setMenu(true)}
              >
                <svg
                  viewBox="0 0 24 24"
                  width="18"
                  height="18"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.8"
                  strokeLinecap="round"
                  aria-hidden="true"
                >
                  <path d="M4 6h16M4 12h16M4 18h16" />
                </svg>
              </Button>
              <div className="topbar-breadcrumb">
                <span className="topbar-group">{currentGroup}</span>
                <span className="topbar-sep" aria-hidden="true">
                  /
                </span>
                <span className="topbar-current">{currentName}</span>
                {activeSubLabel && (
                  <>
                    <span className="topbar-sep" aria-hidden="true">
                      /
                    </span>
                    <span className="topbar-group">{activeSubLabel}</span>
                  </>
                )}
              </div>
            </div>

            <div className="topbar-right">
              <button
                type="button"
                className="topbar-cmd-trigger"
                aria-label="打开快捷命令"
                onClick={() => setPaletteOpen(true)}
              >
                <svg
                  viewBox="0 0 24 24"
                  width="14"
                  height="14"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.8"
                  strokeLinecap="round"
                  strokeLinejoin="round"
                  aria-hidden="true"
                >
                  <circle cx="11" cy="11" r="7" />
                  <path d="m20 20-3.5-3.5" />
                </svg>
                <span className="topbar-cmd-label">快速跳转…</span>
                <kbd>⌘K</kbd>
              </button>

              <div className="topbar-ai-wrap" ref={aiWrapRef}>
                <button
                  ref={aiButtonRef}
                  type="button"
                  className={"topbar-ai-pill is-ai-entry " + aiPillState.cls}
                  aria-label="打开 AI 助手入口"
                  aria-expanded={aiMenuOpen}
                  aria-haspopup="menu"
                  title={
                    aiHealth
                      ? `AI 助手 · ${aiHealth.reason || aiPillState.label}`
                      : "打开 AI 助手工作台"
                  }
                  onClick={() => setAiMenuOpen((prev) => !prev)}
                >
                  <span className="topbar-ai-dot" aria-hidden="true" />
                  <span>{aiPillState.label}</span>
                </button>
                {aiMenuOpen && (
                  <div
                    className="topbar-ai-popover"
                    role="menu"
                    aria-label="AI 助手菜单"
                  >
                    <div
                      className={
                        "topbar-ai-popover-status" +
                        (aiHealth?.state === "AI_OFF" ? " is-off" : "")
                      }
                    >
                      <strong>
                        {aiHealth?.state === "AI_OFF"
                          ? "规则模式（AI 已关闭）"
                          : aiHealth?.state === "DEGRADED"
                            ? "AI 服务已降级"
                            : aiHealth?.state === "HALF_OPEN"
                              ? "AI 恢复探测中"
                              : aiHealth?.state === "AI_ON"
                                ? "AI 助手可用"
                                : "AI 助手入口"}
                      </strong>
                      <span>
                        {aiHealth?.state === "AI_OFF"
                          ? "核心 EDI 收发、待办与核对不受影响。"
                          : aiHealth?.reason ||
                            "智能对话、运营分析与网关状态不占主工作区导航。"}
                      </span>
                    </div>
                    <a
                      href="#/ai-chat"
                      role="menuitem"
                      className="wi-ai-menu-item"
                      onPointerEnter={() => preloadPage("ai-chat")}
                      onClick={() => setAiMenuOpen(false)}
                    >
                      <span>智能对话</span>
                      <small>单据上下文诊断与问答</small>
                    </a>
                    <a
                      href="#/ai-analysis"
                      role="menuitem"
                      className="wi-ai-menu-item"
                      onPointerEnter={() => preloadPage("ai-analysis")}
                      onClick={() => setAiMenuOpen(false)}
                    >
                      <span>AI 分析</span>
                      <small>运营异常与趋势只读洞察</small>
                    </a>
                    <a
                      href="#/ai-settings"
                      role="menuitem"
                      className="wi-ai-menu-item"
                      onPointerEnter={() => preloadPage("ai-settings")}
                      onClick={() => setAiMenuOpen(false)}
                    >
                      <span>AI 配置与网关</span>
                      <small>模型供应商、角色绑定与降级策略</small>
                    </a>
                  </div>
                )}
              </div>

              <button
                type="button"
                className="topbar-icon-btn"
                aria-label={
                  resolvedTheme === "dark" ? "切换浅色模式" : "切换深色模式"
                }
                title={
                  resolvedTheme === "dark" ? "切换浅色模式" : "切换深色模式"
                }
                onClick={toggleTheme}
              >
                {resolvedTheme === "dark" ? (
                  <svg
                    viewBox="0 0 24 24"
                    width="16"
                    height="16"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.75"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <circle cx="12" cy="12" r="4" />
                    <path d="M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M6.34 17.66l-1.41 1.41M19.07 4.93l-1.41 1.41" />
                  </svg>
                ) : (
                  <svg
                    viewBox="0 0 24 24"
                    width="16"
                    height="16"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.75"
                    strokeLinecap="round"
                    strokeLinejoin="round"
                    aria-hidden="true"
                  >
                    <path d="M12 3a6 6 0 0 0 9 9 9 9 0 1 1-9-9Z" />
                  </svg>
                )}
              </button>
            </div>
          </header>

          <main id="main" tabIndex={-1}>
            {aiHealth && aiHealth.state !== "AI_ON" ? (
              <div
                role="status"
                className={
                  "ai-health-banner" +
                  (aiHealth.state === "AI_OFF" ? " is-off" : "")
                }
              >
                <span>
                  <strong>
                    {aiHealth.state === "DEGRADED"
                      ? "AI 服务已降级"
                      : aiHealth.state === "HALF_OPEN"
                        ? "AI 服务恢复探测中"
                        : "AI 已关闭 / 规则模式"}
                  </strong>
                  {" · "}
                  {aiHealth.reason}（EDI 收发、映射与确定性规则链路不受影响）
                </span>
                <a href="#/ai-settings">查看 AI 配置与网关状态 →</a>
              </div>
            ) : null}
            {children}
          </main>
        </div>
      </div>

      <CommandPalette
        open={paletteOpen}
        onClose={() => setPaletteOpen(false)}
        visibleNavigation={visibleNavigation}
        resolvedTheme={resolvedTheme}
        onToggleTheme={toggleTheme}
      />
    </TooltipProvider>
  )
}
