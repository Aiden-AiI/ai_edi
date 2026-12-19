import { cleanup, render, screen, waitFor, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { AppShell } from "../src/components/layout/AppShell"
import { ThemeProvider } from "../src/components/theme-provider"
import { useRoute } from "../src/hooks/useRoute"
import { MonitoringPage } from "../src/pages/Monitoring/MonitoringPage"
import { WorkItemsPage } from "../src/pages/WorkItems/WorkItemsPage"
import type { WorkItemDetail, WorkItemPage, WorkItemSummary } from "../src/services/workItems"

vi.mock("../src/components/charts/OrderDistribution", () => ({
  OrderDistribution: () => <div data-testid="mock-order-chart">订单分布图</div>,
}))

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

const makeItem = (overrides: Partial<WorkItemSummary> = {}): WorkItemSummary => ({
  workItemId: "wi_001",
  orgId: "default",
  partnerCode: "ACME",
  environment: "PROD",
  sourceType: "EXCEPTION",
  sourceId: "case_001",
  businessRef: "PO-000123",
  docType: "850",
  riskRank: 1,
  status: "OPEN",
  assignee: "ops.lead",
  dueAt: 1766188800000,
  firstSeenAt: 1766185200000,
  lastEvidenceAt: 1766186000000,
  sourceVersion: 3,
  summary: "850 接口返回 200，但 OMS 实际建单尚未核实",
  updatedAt: 1766186000000,
  ...overrides,
})

const makeDetail = (item: WorkItemSummary, overrides: Partial<WorkItemDetail> = {}): WorkItemDetail => ({
  item,
  attemptId: "att_1",
  asOfMs: 1766187000000,
  blockingLayer: "OMS_PERSISTENCE",
  businessImpact: "无法确认采购订单已在 OMS 正式落单",
  recommendedNextStep: "查询授权 OMS 只读流水，或等待人工核对依据",
  evidenceLayers: [
    {
      layer: "AS2_TRANSPORT",
      label: "AS2 通信",
      state: "VERIFIED",
      headline: "已收到 850 原文",
      detail: "AS2 验签与解密通过",
      observedAt: 1766185200000,
      sourceRef: "msg-001",
    },
    {
      layer: "MDN",
      label: "MDN 回执",
      state: "VERIFIED",
      headline: "已向伙伴返回签名 MDN",
      detail: "MIC 匹配",
      observedAt: 1766185260000,
      sourceRef: "mdn-001",
    },
    {
      layer: "X12_PARSE",
      label: "X12 解析",
      state: "VERIFIED",
      headline: "ST/SE 校验通过",
      detail: "版本 004010",
      observedAt: 1766185320000,
      sourceRef: "x12-001",
    },
    {
      layer: "ACK_997",
      label: "997 功能回执",
      state: "VERIFIED",
      headline: "997 已发送",
      detail: "AK1/AK9 接受",
      observedAt: 1766185400000,
      sourceRef: "ack-001",
    },
    {
      layer: "OMS_DELIVERY",
      label: "OMS 接口投递",
      state: "VERIFIED",
      headline: "HTTP 200 接口已受理",
      detail: "仅证明传输投递成功",
      observedAt: 1766185500000,
      sourceRef: "att_1",
    },
    {
      layer: "OMS_PERSISTENCE",
      label: "OMS 实际建单",
      state: "MISSING",
      headline: "尚未取得权威入库凭证",
      detail: "HTTP 200 不等于已建单",
      observedAt: null,
      sourceRef: null,
    },
    {
      layer: "RECONCILIATION",
      label: "业务对账",
      state: "PENDING",
      headline: "等待下一个对账窗口",
      detail: "尚未覆盖此订单",
      observedAt: null,
      sourceRef: null,
    },
  ],
  missingSources: ["OMS_READONLY_LEDGER"],
  attempts: [
    {
      attemptId: "att_1",
      status: "SYNCED",
      startedAt: 1766185490000,
      finishedAt: 1766185500000,
      detail: "HTTP 200",
    },
  ],
  allowedActions: [
    {
      action: "OPEN_ORDER",
      label: "查看订单追踪",
      href: "#/order-sync?partner=ACME&query=PO-000123",
      enabled: true,
      disabledReason: null,
    },
    {
      action: "UNSAFE_LINK",
      label: "危险外链",
      href: "javascript:alert(1)",
      enabled: true,
      disabledReason: null,
    },
  ],
  ...overrides,
})

function RouteProbe() {
  const route = useRoute()
  return (
    <div data-testid="route-probe">
      {route.path}|{route.view}|{route.workItemId}|{route.attemptId}|{route.partner}
    </div>
  )
}

beforeEach(() => {
  window.localStorage.clear()
  window.location.hash = ""
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe("M-B1 Console Foundation & WorkItemsPage", () => {
  it("defaults to dashboard (never AI chat) and exposes workItemId/attemptId/view deep-link params", () => {
    window.location.hash = ""
    const { rerender } = render(<RouteProbe />)
    expect(screen.getByTestId("route-probe").textContent).toBe("dashboard|orders|||")

    window.location.hash = "#/work-items?id=wi_99&attemptId=att_7&view=mine&partner=ACME"
    window.dispatchEvent(new HashChangeEvent("hashchange"))
    rerender(<RouteProbe />)
    expect(screen.getByTestId("route-probe").textContent).toBe(
      "work-items|mine|wi_99|att_7|ACME"
    )
  })

  it("renders 4 converged workspace groups in sidebar and global AI assistant pill with AI_OFF copy", async () => {
    const user = userEvent.setup()
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.endsWith("/api/admin/ai/health")) {
          return jsonOk({
            state: "AI_OFF",
            reason: "管理员已关闭 AI 开关",
            dailyTokensUsed: 0,
            dailyTokenBudget: 2000000,
            nextProbeAt: null,
            consecutiveFailures: 0,
            capabilities: [],
          })
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <AppShell path="dashboard">
          <div>控制台正文</div>
        </AppShell>
      </ThemeProvider>
    )

    const groups = Array.from(document.querySelectorAll(".nav-group")).map(
      (el) => el.textContent
    )
    expect(groups).toEqual(["工作台", "单据", "接入", "治理"])
    expect(screen.queryByRole("link", { name: "AI 对话" })).toBeNull()
    expect(screen.getByRole("link", { name: "我的待办" })).toBeTruthy()

    const aiTrigger = await screen.findByRole("button", { name: "打开 AI 助手入口" })
    expect(aiTrigger.textContent).toContain("规则模式（AI 已关闭）")

    await user.click(aiTrigger)
    const menu = await screen.findByRole("menu", { name: "AI 助手菜单" })
    expect(within(menu).getByRole("menuitem", { name: /智能对话/ })).toBeTruthy()
    expect(within(menu).getByRole("menuitem", { name: /AI 分析/ })).toBeTruthy()
  })

  it("builds exact MonitoringPage order deep link containing both partner and query", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/metrics")) return jsonOk({ workerQueue: 0 })
        if (url.includes("/order850/jobs")) {
          return jsonOk({
            items: [
              {
                id: "j-1",
                orderId: "PO-00/998",
                partnerCode: "ACME CO",
                status: "UNCONFIRMED",
                detail: "HTTP timeout",
                timestamp: "2026-12-20T01:00:00Z",
              },
            ],
            total: 1,
            counts: { UNCONFIRMED: 1 },
          })
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(<MonitoringPage dashboard />)
    const link = await screen.findByRole("link", { name: "PO-00/998" })
    expect(link.getAttribute("href")).toBe(
      "#/order-sync?partner=ACME%20CO&query=PO-00%2F998"
    )
  })

  it("renders 7 independent layers distinctly (OMS_DELIVERY VERIFIED vs OMS_PERSISTENCE MISSING) and filters unsafe hrefs", async () => {
    const user = userEvent.setup()
    const item = makeItem()
    const detail = makeDetail(item)

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/api/admin/ops/work-items/wi_001")) return jsonOk(detail)
        if (url.includes("/api/admin/ops/work-items?")) {
          const page: WorkItemPage = {
            items: [item],
            nextCursor: null,
            hasMore: false,
            asOfMs: 1766187000000,
            counts: { open: 1, inProgress: 0, mine: 1, unclaimed: 0, expiring: 0 },
          }
          return jsonOk(page)
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(<WorkItemsPage />)
    const row = await screen.findByRole("button", { name: /PO-000123/ })
    await user.click(row)

    await screen.findByText("无法确认采购订单已在 OMS 正式落单")
    const timeline = screen.getByLabelText("7 层独立事实时间轴")
    const rows = timeline.querySelectorAll("li[data-layer]")
    expect(rows.length).toBe(7)

    const omsDelivery = timeline.querySelector('li[data-layer="OMS_DELIVERY"]')!
    const omsPersistence = timeline.querySelector('li[data-layer="OMS_PERSISTENCE"]')!
    expect(omsDelivery.getAttribute("data-state")).toBe("VERIFIED")
    expect(omsDelivery.querySelector(".wi-state-verified")?.textContent).toContain("已核实")

    expect(omsPersistence.getAttribute("data-state")).toBe("MISSING")
    expect(omsPersistence.querySelector(".wi-state-verified")).toBeNull()
    expect(omsPersistence.querySelector(".wi-state-missing")?.textContent).toContain("缺证")

    expect(screen.getByRole("link", { name: "查看订单追踪" })).toBeTruthy()
    expect(screen.queryByRole("link", { name: "危险外链" })).toBeNull()
  })

  it("deduplicates workItemId across cursor pages and supports keyboard + back-button focus restore", async () => {
    const user = userEvent.setup()
    const item1 = makeItem({ workItemId: "wi_1", businessRef: "PO-001" })
    const item2 = makeItem({ workItemId: "wi_2", businessRef: "PO-002" })
    const item3 = makeItem({ workItemId: "wi_3", businessRef: "PO-003" })

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/api/admin/ops/work-items/wi_2")) return jsonOk(makeDetail(item2))
        if (url.includes("cursor=c2")) {
          return jsonOk({
            items: [item2, item3],
            nextCursor: null,
            hasMore: false,
            asOfMs: 1766187000000,
            counts: { open: 3, inProgress: 0, mine: 1, unclaimed: 1, expiring: 0 },
          })
        }
        if (url.includes("/api/admin/ops/work-items?")) {
          return jsonOk({
            items: [item1, item2],
            nextCursor: "c2",
            hasMore: true,
            asOfMs: 1766187000000,
            counts: { open: 3, inProgress: 0, mine: 1, unclaimed: 1, expiring: 0 },
          })
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(<WorkItemsPage />)
    await screen.findByRole("button", { name: /PO-001/ })
    await user.click(screen.getByRole("button", { name: "加载更多" }))

    await screen.findByRole("button", { name: /PO-003/ })
    expect(screen.getAllByRole("button", { name: /PO-002/ }).length).toBe(1)

    const row1 = screen.getByRole("button", { name: /PO-001/ })
    row1.focus()
    await user.keyboard("{ArrowDown}")
    const row2 = screen.getByRole("button", { name: /PO-002/ })
    expect(document.activeElement).toBe(row2)

    await user.click(row2)
    await screen.findByRole("heading", { name: "PO-002" })
    await user.click(screen.getByRole("button", { name: "← 返回队列" }))
    await waitFor(() => expect(document.activeElement).toBe(row2))
  })

  it("clears detail immediately on partner switch and on 403/404 response", async () => {
    const user = userEvent.setup()
    const itemA = makeItem({ workItemId: "wi_a", partnerCode: "ACME", businessRef: "PO-A" })

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) {
          return jsonOk([
            { partnerCode: "ACME", partnerName: "Acme Corp", status: "ENABLED" },
            { partnerCode: "BETA", partnerName: "Beta LLC", status: "ENABLED" },
          ])
        }
        if (url.includes("/api/admin/ops/work-items/wi_a")) return jsonOk(makeDetail(itemA))
        if (url.includes("/api/admin/ops/work-items/wi_forbidden")) {
          return new Response(JSON.stringify({ code: "4003", info: "无权限" }), {
            status: 403,
            headers: { "Content-Type": "application/json" },
          })
        }
        if (url.includes("partner=BETA")) {
          return jsonOk({
            items: [],
            nextCursor: null,
            hasMore: false,
            asOfMs: 1766187000000,
            counts: { open: 0, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
          })
        }
        return jsonOk({
          items: [itemA],
          nextCursor: null,
          hasMore: false,
          asOfMs: 1766187000000,
          counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    const { rerender } = render(<WorkItemsPage initialId="wi_a" />)
    await screen.findByRole("heading", { name: "PO-A" })

    await user.selectOptions(screen.getByLabelText("交易伙伴筛选"), "BETA")
    expect(screen.queryByRole("heading", { name: "PO-A" })).toBeNull()
    expect(await screen.findByText("当前筛选条件下没有待办")).toBeTruthy()
    await user.click(screen.getByRole("button", { name: "清除筛选" }))
    await screen.findByRole("button", { name: /PO-A/ })

    rerender(<WorkItemsPage initialId="wi_forbidden" />)
    expect(await screen.findByText("无法访问该待办")).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "PO-A" })).toBeNull()
  })

  it("aborts in-flight loadMore on partner switch so stale rows never leak into the new list", async () => {
    const user = userEvent.setup()
    const itemA1 = makeItem({ workItemId: "wi_a1", partnerCode: "ACME", businessRef: "PO-A1" })
    const itemA2 = makeItem({ workItemId: "wi_a2", partnerCode: "ACME", businessRef: "PO-A2-STALE" })
    const itemB1 = makeItem({ workItemId: "wi_b1", partnerCode: "BETA", businessRef: "PO-B1" })

    let resolveStalePage2: ((res: Response) => void) | null = null
    let loadMoreAborted = false

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) {
          return jsonOk([
            { partnerCode: "ACME", partnerName: "Acme Corp", status: "ENABLED" },
            { partnerCode: "BETA", partnerName: "Beta LLC", status: "ENABLED" },
          ])
        }
        if (url.includes("cursor=c_stale")) {
          init?.signal?.addEventListener("abort", () => {
            loadMoreAborted = true
          })
          return new Promise<Response>((resolve) => {
            resolveStalePage2 = resolve
          })
        }
        if (url.includes("partner=BETA")) {
          return jsonOk({
            items: [itemB1],
            nextCursor: null,
            hasMore: false,
            asOfMs: 1766187000000,
            counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
          })
        }
        return jsonOk({
          items: [itemA1],
          nextCursor: "c_stale",
          hasMore: true,
          asOfMs: 1766187000000,
          counts: { open: 2, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    render(<WorkItemsPage />)
    await screen.findByRole("button", { name: /PO-A1/ })
    await user.click(screen.getByRole("button", { name: "加载更多" }))
    await waitFor(() => expect(resolveStalePage2).not.toBeNull())

    await user.selectOptions(screen.getByLabelText("交易伙伴筛选"), "BETA")
    await screen.findByRole("button", { name: /PO-B1/ })
    expect(loadMoreAborted).toBe(true)

    // 即使旧响应在切换后才 resolve，也不得污染新伙伴 BETA 的队列列表。
    resolveStalePage2!(
      jsonOk({
        items: [itemA2],
        nextCursor: null,
        hasMore: false,
        asOfMs: 1766187000000,
        counts: { open: 2, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
      })
    )
    await Promise.resolve()
    await waitFor(() => {
      expect(screen.getByRole("button", { name: /PO-B1/ })).toBeTruthy()
      expect(screen.queryByRole("button", { name: /PO-A2-STALE/ })).toBeNull()
    })
  })

  it("shows quiet retry state on API failure and recovers on retry", async () => {
    const user = userEvent.setup()
    let fail = true
    const item = makeItem({ workItemId: "wi_r", businessRef: "PO-RETRY" })

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/api/admin/ops/work-items?")) {
          if (fail) {
            return new Response(JSON.stringify({ code: "5000", info: "后端暂不可用" }), {
              status: 500,
              headers: { "Content-Type": "application/json" },
            })
          }
          return jsonOk({
            items: [item],
            nextCursor: null,
            hasMore: false,
            asOfMs: 1766187000000,
            counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
          })
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(<WorkItemsPage />)
    expect(await screen.findByText("暂时无法核对")).toBeTruthy()
    fail = false
    await user.click(screen.getByRole("button", { name: "重试" }))
    expect(await screen.findByRole("button", { name: /PO-RETRY/ })).toBeTruthy()
  })

  it("requires two-step inline confirmation before POST and resets cleanly on cancel", async () => {
    const user = userEvent.setup()
    const item = makeItem({ workItemId: "wi_cmd_1", businessRef: "PO-CMD-1", sourceVersion: 7 })
    const detail = makeDetail(item, {
      allowedCommands: [
        {
          outcome: "DELIVERED",
          label: "确认 OMS 已接收",
          danger: false,
          requiresNote: true,
          externalSend: false,
          enabled: true,
        },
        {
          outcome: "NOT_DELIVERED",
          label: "确认 OMS 未接收",
          danger: true,
          requiresNote: true,
          externalSend: false,
          enabled: true,
        },
      ],
    })
    const postCalls: unknown[] = []

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/resolutions") && method === "POST") {
          postCalls.push({ url, init })
          return jsonOk({
            commandId: "cmd_1",
            workItemId: "wi_cmd_1",
            outcome: "DELIVERED",
            idempotentReplay: false,
            previousStatus: "OPEN",
            newStatus: "RESOLVED",
            sourceVersion: 8,
            externalSend: false,
            message: "已确认收单",
            executedAt: 1766187100000,
          })
        }
        if (url.includes("/api/admin/ops/work-items/wi_cmd_1")) return jsonOk(detail)
        return jsonOk({
          items: [item],
          nextCursor: null,
          hasMore: false,
          asOfMs: 1766187000000,
          counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    render(<WorkItemsPage initialId="wi_cmd_1" />)
    const triggerBtn = await screen.findByRole("button", { name: "确认 OMS 已接收" })
    await user.click(triggerBtn)

    // 第一步打开内联确认面板，不得直接发 POST，并明示不触发外发。
    expect(postCalls.length).toBe(0)
    const panel = screen.getByRole("region", { name: "两步内联确认" })
    expect(within(panel).getByText("仅更新本地核对状态，不触发外发。")).toBeTruthy()
    expect(
      (within(panel).getByRole("button", { name: "确认执行" }) as HTMLButtonElement).disabled
    ).toBe(true)

    await user.click(within(panel).getByRole("button", { name: "取消" }))
    expect(screen.queryByRole("region", { name: "两步内联确认" })).toBeNull()
    expect(postCalls.length).toBe(0)
  })

  it("sends Idempotency-Key & If-Match, reuses the exact same key on transient retry, and displays replay notice", async () => {
    const user = userEvent.setup()
    const item = makeItem({ workItemId: "wi_cmd_2", businessRef: "PO-CMD-2", sourceVersion: 4 })
    const detail = makeDetail(item, {
      allowedCommands: [
        {
          outcome: "DELIVERED",
          label: "确认已接收",
          danger: false,
          requiresNote: true,
          externalSend: false,
          enabled: true,
        },
      ],
    })
    const recorded: { idempotencyKey: string; ifMatch: string; body: Record<string, unknown> }[] = []

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/resolutions") && method === "POST") {
          const headers = init?.headers as Record<string, string>
          recorded.push({
            idempotencyKey: headers["Idempotency-Key"] || "",
            ifMatch: headers["If-Match"] || "",
            body: JSON.parse(String(init?.body || "{}")),
          })
          if (recorded.length === 1) {
            return new Response(JSON.stringify({ code: "5000", info: "网关超时" }), {
              status: 500,
              headers: { "Content-Type": "application/json" },
            })
          }
          return jsonOk({
            commandId: "cmd_2",
            workItemId: "wi_cmd_2",
            outcome: "DELIVERED",
            idempotentReplay: true,
            previousStatus: "OPEN",
            newStatus: "RESOLVED",
            sourceVersion: 5,
            externalSend: false,
            message: "OMS 已入库",
            executedAt: 1766187200000,
          })
        }
        if (url.includes("/api/admin/ops/work-items/wi_cmd_2")) return jsonOk(detail)
        return jsonOk({
          items: [item],
          nextCursor: null,
          hasMore: false,
          asOfMs: 1766187000000,
          counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    render(<WorkItemsPage initialId="wi_cmd_2" />)
    await user.click(await screen.findByRole("button", { name: "确认已接收" }))
    await user.type(screen.getByLabelText(/核对依据/), "OMS 流水 #8821 已核实")
    await user.click(screen.getByRole("button", { name: "确认执行" }))

    expect(await screen.findByText(/重试将沿用同一幂等键/)).toBeTruthy()
    expect(recorded.length).toBe(1)
    expect(recorded[0]!.ifMatch).toBe("4")
    expect(recorded[0]!.idempotencyKey).toMatch(/^[A-Za-z0-9._:-]{1,128}$/)
    expect(recorded[0]!.body).toEqual({
      outcome: "DELIVERED",
      note: "OMS 流水 #8821 已核实",
      attemptId: "att_1",
    })

    await user.click(screen.getByRole("button", { name: "确认执行" }))
    expect(await screen.findByText(/已按幂等结果返回：OMS 已入库/)).toBeTruthy()
    expect(recorded.length).toBe(2)
    expect(recorded[1]!.idempotencyKey).toBe(recorded[0]!.idempotencyKey)
    expect(screen.queryByRole("region", { name: "两步内联确认" })).toBeNull()
  })

  it("handles 412 stale conflict without erasing note and refreshes latest version on demand", async () => {
    const user = userEvent.setup()
    let currentVersion = 3
    const makeVerItem = () =>
      makeItem({ workItemId: "wi_412", businessRef: "PO-412", sourceVersion: currentVersion })

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/resolutions") && method === "POST") {
          currentVersion = 4
          return new Response(JSON.stringify({ code: "4012", info: "版本已过期" }), {
            status: 412,
            headers: { "Content-Type": "application/json" },
          })
        }
        if (url.includes("/api/admin/ops/work-items/wi_412")) {
          return jsonOk(
            makeDetail(makeVerItem(), {
              allowedCommands: [
                {
                  outcome: "RESOLVE_EXCEPTION",
                  label: "标记已解决",
                  danger: false,
                  requiresNote: true,
                  externalSend: false,
                  enabled: true,
                },
              ],
            })
          )
        }
        return jsonOk({
          items: [makeVerItem()],
          nextCursor: null,
          hasMore: false,
          asOfMs: 1766187000000,
          counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    render(<WorkItemsPage initialId="wi_412" />)
    await user.click(await screen.findByRole("button", { name: "标记已解决" }))
    const noteBox = screen.getByLabelText(/核对依据/) as HTMLTextAreaElement
    await user.type(noteBox, "保留这份人工核对备注")
    await user.click(screen.getByRole("button", { name: "确认执行" }))

    expect(await screen.findByText("该待办已被他人更新，请刷新后重新核对。")).toBeTruthy()
    expect(noteBox.value).toBe("保留这份人工核对备注")

    await user.click(screen.getByRole("button", { name: "刷新最新证据" }))
    await waitFor(() => expect(screen.getByText("v4")).toBeTruthy())
    expect((screen.getByLabelText(/核对依据/) as HTMLTextAreaElement).value).toBe(
      "保留这份人工核对备注"
    )
  })

  it("clears detail pane cleanly on 404 during resolution", async () => {
    const user = userEvent.setup()
    const item = makeItem({ workItemId: "wi_404", businessRef: "PO-404", sourceVersion: 2 })
    const detail = makeDetail(item, {
      allowedCommands: [
        {
          outcome: "IGNORE_EXCEPTION",
          label: "忽略此异常",
          danger: true,
          requiresNote: true,
          externalSend: false,
          enabled: true,
        },
      ],
    })

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/resolutions") && method === "POST") {
          return new Response(JSON.stringify({ code: "4004", info: "不存在" }), {
            status: 404,
            headers: { "Content-Type": "application/json" },
          })
        }
        if (url.includes("/api/admin/ops/work-items/wi_404")) return jsonOk(detail)
        return jsonOk({
          items: [item],
          nextCursor: null,
          hasMore: false,
          asOfMs: 1766187000000,
          counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    render(<WorkItemsPage initialId="wi_404" />)
    await user.click(await screen.findByRole("button", { name: "忽略此异常" }))
    await user.type(screen.getByLabelText(/核对依据/), "确认重复工单")
    await user.click(screen.getByRole("button", { name: "确认执行" }))

    expect(await screen.findByText("无法访问该待办")).toBeTruthy()
    expect(screen.queryByRole("heading", { name: "PO-404" })).toBeNull()
  })

  it("ignores late resolution responses after switching partner", async () => {
    const user = userEvent.setup()
    const itemA = makeItem({ workItemId: "wi_sw_a", partnerCode: "ACME", businessRef: "PO-SW-A" })
    const itemB = makeItem({ workItemId: "wi_sw_b", partnerCode: "BETA", businessRef: "PO-SW-B" })
    let resolveInFlight: ((res: Response) => void) | null = null
    let aborted = false

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) {
          return jsonOk([
            { partnerCode: "ACME", partnerName: "Acme Corp", status: "ENABLED" },
            { partnerCode: "BETA", partnerName: "Beta LLC", status: "ENABLED" },
          ])
        }
        if (url.includes("/resolutions") && method === "POST") {
          init?.signal?.addEventListener("abort", () => {
            aborted = true
          })
          return new Promise<Response>((resolve) => {
            resolveInFlight = resolve
          })
        }
        if (url.includes("/api/admin/ops/work-items/wi_sw_a")) {
          return jsonOk(
            makeDetail(itemA, {
              allowedCommands: [
                {
                  outcome: "DELIVERED",
                  label: "确认已接收",
                  danger: false,
                  requiresNote: true,
                  externalSend: false,
                  enabled: true,
                },
              ],
            })
          )
        }
        if (url.includes("partner=BETA")) {
          return jsonOk({
            items: [itemB],
            nextCursor: null,
            hasMore: false,
            asOfMs: 1766187000000,
            counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
          })
        }
        return jsonOk({
          items: [itemA],
          nextCursor: null,
          hasMore: false,
          asOfMs: 1766187000000,
          counts: { open: 1, inProgress: 0, mine: 0, unclaimed: 0, expiring: 0 },
        })
      })
    )

    render(<WorkItemsPage initialId="wi_sw_a" />)
    await user.click(await screen.findByRole("button", { name: "确认已接收" }))
    await user.type(screen.getByLabelText(/核对依据/), "在途核对测试")
    await user.click(screen.getByRole("button", { name: "确认执行" }))
    await waitFor(() => expect(resolveInFlight).not.toBeNull())

    await user.selectOptions(screen.getByLabelText("交易伙伴筛选"), "BETA")
    await screen.findByRole("button", { name: /PO-SW-B/ })
    expect(aborted).toBe(true)

    resolveInFlight!(
      jsonOk({
        commandId: "cmd_late",
        workItemId: "wi_sw_a",
        outcome: "DELIVERED",
        idempotentReplay: false,
        previousStatus: "OPEN",
        newStatus: "RESOLVED",
        sourceVersion: 4,
        externalSend: false,
        message: "ACME-STALE-MSG",
        executedAt: 1766187300000,
      })
    )
    await Promise.resolve()
    await waitFor(() => {
      expect(screen.getByRole("button", { name: /PO-SW-B/ })).toBeTruthy()
      expect(screen.queryByText(/ACME-STALE-MSG/)).toBeNull()
    })
  })
})
