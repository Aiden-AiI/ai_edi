import { preloadPage } from "@/services/pageModules"
import { currentTab, subNavigation } from "./navigation"
import { hasPermission, useAiHealth, usePrincipal } from "@/hooks/usePrincipal"
import { useEffect, useRef, useState } from "react"
import type { ReactNode } from "react"
import { Button } from "@workspace/ui/components/button"
import { TooltipProvider } from "@workspace/ui/components/tooltip"
export const navigation = [
  ["dashboard", "运行概览", "运营"],
  ["messages", "报文记录", "运营"],
  ["flows", "工作流", "运营"],
  ["ai-analysis", "AI 分析", "运营"],
  ["order-sync", "订单同步", "业务"],
  ["confirmations", "订单确认", "业务"],
  ["shipments", "发货记录", "业务"],
  ["inventory", "库存同步", "业务"],
  ["ai-chat", "AI 对话", "业务"],
  ["monitoring", "运行监控", "运维"],
  ["exceptions", "异常中心", "运维"],
  ["alerts", "告警与证书", "运维"],
  ["partners", "交易伙伴", "配置"],
  ["ai-settings", "AI 配置", "配置"],
  ["edi-settings", "EDI 设置", "配置"],
  ["governance", "权限与审计", "系统"],
]
function NavIcon({ page }: { page: string }) {
  const paths: Record<string, string> = {
    dashboard: "M3 3h7v7H3z M14 3h7v7h-7z M3 14h7v7H3z M14 14h7v7h-7z",
    messages: "M5 3h14v18H5z M8 8h8 M8 12h8 M8 16h5",
    "order-sync": "M4 5h16v14H4z M8 9h8 M8 13h5",
    confirmations: "M5 3h14v18H5z M8 8h8 M8 14l3 3 5-6",
    inventory: "M3 7h18v14H3z M3 7l9-4 9 4 M12 7v14 M7 12h3 M15 12h3",
    shipments:
      "M3 6h11v12H3z M14 10h4l3 4v4h-7 M6 18a2 2 0 1 0 4 0 M15 18a2 2 0 1 0 4 0",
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
export function AppShell({
  path,
  tab = "",
  children,
}: {
  path: string
  tab?: string
  children: ReactNode
}) {
  const [menu, setMenu] = useState(false)
  const menuButtonRef = useRef<HTMLButtonElement>(null)
  const sidebarRef = useRef<HTMLElement>(null)
  const principal = usePrincipal()
  const aiHealth = useAiHealth()
  const visibleNavigation = navigation.filter(
    ([route]) =>
      (route !== "governance" && route !== "alerts") ||
      hasPermission(principal, "SYSTEM_ADMIN")
  )
  const current = navigation.find((r) => r[0] === path)
  const currentName = current?.[1] ?? "模块未开放"
  const closeMenu = (restoreFocus = false) => {
    setMenu(false)
    if (restoreFocus) menuButtonRef.current?.focus()
  }
  const navigateFromMenu = () => {
    setMenu(false)
    // 路由切换后把读屏与键盘焦点交给新页面，避免留在即将隐藏的抽屉中。
    requestAnimationFrame(() => document.getElementById("main")?.focus({ preventScroll: true }))
  }
  useEffect(() => {
    document.title = currentName + " · 智能 EDI 协同平台"
  }, [currentName])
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
      <div className="admin-shell">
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
          <a className="brand" href="#/dashboard" aria-label="智能 EDI 协同平台，返回运行概览">
            <span className="brand-mark" aria-hidden="true">
              <svg viewBox="0 0 36 36" width="30" height="30" fill="none" stroke="currentColor" strokeWidth="1.65" strokeLinecap="round" strokeLinejoin="round">
                <path d="M9 10h10v8H9zM17 18h10v8H17z" />
                <path d="M14 14h8M14 18v4M6 14h3M19 22h8M22 26v4" />
              </svg>
            </span>
            <span className="brand-copy">
              <strong>AI EDI</strong>
              <small>智能业务协同平台</small>
            </span>
          </a>
          <nav aria-label="主导航">
            {visibleNavigation.map(([route, name, group], i) => (
              <div key={route}>
                {(i === 0 || visibleNavigation[i - 1][2] !== group) && (
                  <p className="nav-group">{group}</p>
                )}
                <a
                  href={"#/" + route}
                  data-route={route}
                  className={path === route ? "active" : ""}
                  aria-current={path === route ? "page" : undefined}
                  onPointerEnter={() => preloadPage(route)}
                  onFocus={() => preloadPage(route)}
                  onPointerDown={() => preloadPage(route)}
                  onClick={navigateFromMenu}
                >
                  <NavIcon page={route} />
                  {name}
                </a>
                {path === route && subNavigation[route] && (
                  <div className="nav-sub" role="group" aria-label={name + "子菜单"}>
                    {subNavigation[route].map(([id, label]) => {
                      const active = currentTab(route, tab) === id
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
            <span className="workspace-indicator" aria-hidden="true" />
            <span><strong>EDI 工作空间</strong><small>业务协同 · 数据交换</small></span>
          </footer>
        </aside>
        <div className="workspace min-w-0">
          <div className="mobile-navigation-bar">
            <Button
              ref={menuButtonRef}
              variant="outline"
              className="menu-button"
              aria-label="切换导航"
              aria-expanded={menu}
              aria-controls="main-navigation"
              onClick={() => setMenu(true)}
            >
              <svg
                viewBox="0 0 24 24"
                width="20"
                height="20"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.8"
                strokeLinecap="round"
                aria-hidden="true"
              >
                <path d="M4 6h16M4 12h16M4 18h16" />
              </svg>
            </Button>
            <span className="mobile-navigation-title">{currentName}</span>
            <span className="mobile-navigation-context">EDI 工作空间</span>
          </div>
          <main id="main" tabIndex={-1}>
            {aiHealth && aiHealth.state !== "AI_ON" ? (
              <div
                role="status"
                className={
                  "mb-4 flex flex-wrap items-center justify-between gap-2 rounded-md border px-3 py-2 text-xs " +
                  (aiHealth.state === "AI_OFF"
                    ? "border-slate-300 bg-slate-50 text-slate-800"
                    : "border-amber-300 bg-amber-50 text-amber-900")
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
                <a href="#/ai-settings" className="font-medium underline">
                  查看 AI 配置与网关状态 →
                </a>
              </div>
            ) : null}
            {children}
          </main>
        </div>
      </div>
    </TooltipProvider>
  )
}
