import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { AppShell } from "../src/components/layout/AppShell"
import { ThemeProvider } from "../src/components/theme-provider"
import { MonitoringPage } from "../src/pages/Monitoring/MonitoringPage"

vi.mock("../src/components/charts/OrderDistribution", () => ({
  OrderDistribution: () => <div data-testid="mock-order-chart">订单分布图</div>,
}))

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

beforeEach(() => {
  window.localStorage.clear()
  document.documentElement.classList.remove("light", "dark")
  delete document.documentElement.dataset.theme
  window.location.hash = "#/dashboard"
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe("Precision Control Plane frontend redesign", () => {
  it("defaults to light theme, toggles to dark, and persists edi-ui-theme", async () => {
    const user = userEvent.setup()
    vi.stubGlobal(
      "fetch",
      vi.fn(async () => new Response("{}", { status: 404 }))
    )

    render(
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <AppShell path="dashboard">
          <div>内容区</div>
        </AppShell>
      </ThemeProvider>
    )

    expect(document.documentElement.classList.contains("light")).toBe(true)
    expect(document.documentElement.classList.contains("dark")).toBe(false)

    const toggleBtn = screen.getByRole("button", { name: "切换深色模式" })
    await user.click(toggleBtn)

    expect(document.documentElement.classList.contains("dark")).toBe(true)
    expect(window.localStorage.getItem("edi-ui-theme")).toBe("dark")
    expect(
      screen.getByRole("button", { name: "切换浅色模式" })
    ).toBeTruthy()
  })

  it("supports collapsible desktop sidebar, operator identity footer, logout, and topbar AI pill", async () => {
    const user = userEvent.setup()
    const onLogout = vi.fn()
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.endsWith("/api/admin/governance/principal")) {
          return jsonOk({
            account: "ops.lead",
            displayName: "林明远",
            role: "ADMIN",
            partnerScopes: ["*"],
            permissions: ["SYSTEM_ADMIN"],
          })
        }
        if (url.endsWith("/api/admin/ai/health")) {
          return jsonOk({
            state: "AI_ON",
            reason: "AI 网关正常运行",
            dailyTokensUsed: 4200,
            dailyTokenBudget: 2000000,
            nextProbeAt: null,
            consecutiveFailures: 0,
            capabilities: [],
          })
        }
        return new Response("{}", { status: 404 })
      })
    )

    const { container } = render(
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <AppShell
          path="ai-settings"
          tab="models"
          session={{
            account: "ops.lead",
            displayName: "林明远",
            role: "ADMIN",
          }}
          onLogout={onLogout}
        >
          <div>AI 配置内容</div>
        </AppShell>
      </ThemeProvider>
    )

    // Persistent topbar renders breadcrumb + live AI pill without colliding with role="status"
    expect(await screen.findByText("AI 在线")).toBeTruthy()
    expect(screen.queryByRole("status")).toBeNull()
    expect(screen.getByText("林明远", { selector: "strong" })).toBeTruthy()
    expect(screen.getByText("ADMIN")).toBeTruthy()

    // Collapse desktop sidebar and persist preference
    const collapseBtn = screen.getByRole("button", { name: "收起侧边栏" })
    await user.click(collapseBtn)
    expect(
      container.querySelector(".admin-shell")?.classList.contains("sidebar-collapsed")
    ).toBe(true)
    expect(window.localStorage.getItem("edi_sidebar_collapsed")).toBe("1")
    expect(screen.getByRole("button", { name: "展开侧边栏" })).toBeTruthy()

    // Operator logout callback triggers cleanly
    await user.click(screen.getByRole("button", { name: "退出登录" }))
    expect(onLogout).toHaveBeenCalledTimes(1)
  })

  it("opens Command Palette via Cmd/Ctrl+K or button, filters partners & routes, switches theme, and closes on Escape", async () => {
    const user = userEvent.setup()
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.endsWith("/api/admin/partners")) {
          return jsonOk([
            {
              partnerCode: "NORTHWIND",
              partnerName: "Northwind Trading",
              as2Id: "NW-AS2",
              status: "ENABLED",
            },
          ])
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <AppShell path="dashboard">
          <div>首页</div>
        </AppShell>
      </ThemeProvider>
    )

    // Open via Ctrl+K keyboard shortcut
    await user.keyboard("{Control>}k{/Control}")
    const dialog = await screen.findByRole("dialog", { name: "全局快捷命令" })
    expect(dialog).toBeTruthy()

    const searchInput = screen.getByRole("searchbox", { name: "搜索命令或页面" })

    // Filter lazy-loaded partner and navigate via Enter
    await waitFor(async () => {
      await user.clear(searchInput)
      await user.type(searchInput, "NORTHWIND")
      expect(screen.getByText("Northwind Trading")).toBeTruthy()
    })

    await user.keyboard("{Enter}")
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "全局快捷命令" })).toBeNull()
    })
    expect(window.location.hash).toContain("/partners?partner=NORTHWIND")

    // Reopen via topbar button and toggle theme from command palette
    await user.click(screen.getByRole("button", { name: "打开快捷命令" }))
    const input2 = await screen.findByRole("searchbox", {
      name: "搜索命令或页面",
    })
    await user.type(input2, "深色")
    await user.click(screen.getByRole("option", { name: /切换为深色控制面主题/ }))
    expect(document.documentElement.classList.contains("dark")).toBe(true)

    // Reopen and dismiss via Escape
    await user.click(screen.getByRole("button", { name: "打开快捷命令" }))
    await screen.findByRole("searchbox", { name: "搜索命令或页面" })
    await user.keyboard("{Escape}")
    await waitFor(() => {
      expect(screen.queryByRole("dialog", { name: "全局快捷命令" })).toBeNull()
    })
  })

  it("renders Phase 1 OpsGuardrailsStrip on dashboard and degrades gracefully when optional ops APIs fail", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/metrics")) {
          return jsonOk({
            workerActive: 2,
            workerQueue: 1,
            globalLimit: 8,
            partnerLimit: 2,
            heapUsedBytes: 268435456,
            "as2.receiveCount": 14,
            "as2.receiveAvgMs": 42,
          })
        }
        if (url.includes("/orders/jobs")) {
          return jsonOk({
            items: [],
            total: 25,
            counts: { SYNCED: 23, ERROR: 2 },
          })
        }
        if (url.includes("/ops/exceptions")) {
          return jsonOk({ items: [], total: 3, page: 1, size: 1 })
        }
        if (url.includes("/ops/certificates/expiry")) {
          return jsonOk({
            scannedAt: Date.now(),
            totalCertificates: 6,
            expiredCount: 0,
            within1dCount: 0,
            within7dCount: 1,
            within30dCount: 2,
            alertsTriggered: 1,
            items: [],
          })
        }
        if (url.endsWith("/api/admin/ai/health")) {
          return jsonOk({
            state: "AI_ON",
            reason: "正常",
            dailyTokensUsed: 18500,
            dailyTokenBudget: 2000000,
            nextProbeAt: null,
            consecutiveFailures: 0,
            capabilities: [],
          })
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(<MonitoringPage dashboard />)

    expect(await screen.findByText("统一异常中心")).toBeTruthy()
    expect(await screen.findByText("3 笔")).toBeTruthy()
    expect(await screen.findByText("6 张证书")).toBeTruthy()
    expect(await screen.findByText("1 张临期")).toBeTruthy()
    expect(await screen.findByText("18,500 tok")).toBeTruthy()
    expect(await screen.findByText("AI 在线")).toBeTruthy()

    // Verify silent degradation when ops endpoints return 403/500
    cleanup()
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/metrics")) return jsonOk({ workerQueue: 0 })
        if (url.includes("/orders/jobs")) {
          return jsonOk({ items: [], total: 0, counts: {} })
        }
        return new Response("{}", { status: 403 })
      })
    )

    render(<MonitoringPage dashboard />)
    expect(await screen.findByText("运行概览")).toBeTruthy()
    expect(screen.getByText("AS2 证书防线")).toBeTruthy()
    expect(screen.getByText("管理员可见")).toBeTruthy()
  })
})
