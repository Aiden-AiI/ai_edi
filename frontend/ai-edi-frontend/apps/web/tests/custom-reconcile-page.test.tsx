import { cleanup, render, screen, waitFor, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { AppShell } from "../src/components/layout/AppShell"
import { ThemeProvider } from "../src/components/theme-provider"
import { useRoute } from "../src/hooks/useRoute"
import { CustomReconcilePage } from "../src/pages/CustomReconcile/CustomReconcilePage"
import type {
  ReconcileDiffItem,
  ReconcileRunSummary,
  SchemeSummary,
  SchemeVersion,
} from "../src/services/customReconcile"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

const makeScheme = (overrides: Partial<SchemeSummary> = {}): SchemeSummary => ({
  id: "sch_1",
  partnerCode: "ACME",
  environment: "PROD",
  name: "ACME 850-OMS 日对账",
  datasetType: "EDI_850_VS_OMS",
  enabled: true,
  activeVersion: 2,
  latestVersion: 2,
  updatedAt: 1766186000000,
  ...overrides,
})

const makeVersion = (overrides: Partial<SchemeVersion> = {}): SchemeVersion => ({
  id: "ver_2",
  schemeId: "sch_1",
  version: 2,
  status: "PUBLISHED",
  contentHash: "sha256:abc",
  timeField: "RECEIVED_AT",
  overlapMinutes: 15,
  paginationTrustTier: "SNAPSHOT_CURSOR",
  externalUrl: "https://oms.example.com/diff",
  accountCode: "SHOP_US_01",
  keyFields: ["orderId"],
  compareFields: ["qty", "amount"],
  createdAt: 1766185000000,
  publishedAt: 1766185500000,
  ...overrides,
})

const makeRun = (
  overrides: Partial<ReconcileRunSummary> = {}
): ReconcileRunSummary => ({
  id: "run_1",
  schemeId: "sch_1",
  schemeVersion: 2,
  partnerCode: "ACME",
  environment: "PROD",
  accountCode: "SHOP_US_01",
  windowStart: 1766016000000,
  windowEnd: 1766102400000,
  timeField: "RECEIVED_AT",
  revision: 1,
  status: "FINISHED",
  completenessStatus: "COMPLETE",
  localCount: 100,
  externalCount: 100,
  matchedCount: 98,
  diffCount: 2,
  legacyGapCount: 0,
  missingOrderAllowed: true,
  errorSummary: null,
  startedAt: 1766186000000,
  finishedAt: 1766186100000,
  ...overrides,
})

const makeDiff = (
  overrides: Partial<ReconcileDiffItem> = {}
): ReconcileDiffItem => ({
  id: "diff_1",
  runId: "run_1",
  partnerCode: "ACME",
  environment: "PROD",
  accountCode: "SHOP_US_01",
  bizKey: "PO-88001",
  diffType: "MULTI_CANDIDATE",
  severity: "WARN",
  status: "OPEN",
  version: 3,
  localSnapshot: { orderId: "PO-88001", qty: 10 },
  externalSnapshot: [{ orderId: "PO-88001", qty: 10 }, { orderId: "PO-88001", qty: 12 }],
  fieldDiffs: { qty: { local: 10, external: [10, 12] } },
  exceptionCaseId: null,
  note: null,
  resolvedBy: null,
  resolvedAt: null,
  updatedAt: 1766186100000,
  ...overrides,
})

function RouteProbe() {
  const r = useRoute()
  return <div data-testid="route-probe">{r.path}</div>
}

beforeEach(() => {
  window.localStorage.clear()
  window.location.hash = ""
})

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

describe("M-B4b CustomReconcilePage", () => {
  it("mounts #/custom-reconcile in 工作台 while keeping default route as dashboard", () => {
    window.location.hash = ""
    const { rerender } = render(<RouteProbe />)
    expect(screen.getByTestId("route-probe").textContent).toBe("dashboard")

    window.location.hash = "#/custom-reconcile"
    window.dispatchEvent(new HashChangeEvent("hashchange"))
    rerender(<RouteProbe />)
    expect(screen.getByTestId("route-probe").textContent).toBe("custom-reconcile")

    render(
      <ThemeProvider defaultTheme="light" storageKey="edi-ui-theme">
        <AppShell path="custom-reconcile">
          <div>内容</div>
        </AppShell>
      </ThemeProvider>
    )
    const link = screen.getByRole("link", { name: "业务对账" })
    expect(link.getAttribute("href")).toBe("#/custom-reconcile")
    expect(link.getAttribute("aria-current")).toBe("page")
    // 原全链路对账入口仍保留在异常中心子菜单
    expect(screen.getByRole("link", { name: "异常中心" })).toBeTruthy()
  })

  it("renders amber warning (never green) for INCOMPLETE_EXTERNAL, UNPROVEN_TRUST_TIER, and legacyGapCount > 0; green only for COMPLETE", async () => {
    const user = userEvent.setup()
    const runComplete = makeRun({ id: "run_ok", completenessStatus: "COMPLETE", legacyGapCount: 0, missingOrderAllowed: true })
    const runIncomplete = makeRun({ id: "run_inc", completenessStatus: "INCOMPLETE_EXTERNAL", missingOrderAllowed: false, errorSummary: "第 2 页超时" })
    const runTier = makeRun({ id: "run_tier", completenessStatus: "UNPROVEN_TRUST_TIER", missingOrderAllowed: false })
    const runGap = makeRun({ id: "run_gap", completenessStatus: "COMPLETE", legacyGapCount: 5, missingOrderAllowed: true })

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/schemes/sch_1")) {
          return jsonOk({ scheme: makeScheme(), versions: [makeVersion()] })
        }
        if (url.includes("/schemes")) return jsonOk([makeScheme()])
        if (url.includes("/diffs")) return jsonOk([])
        if (url.includes("/runs")) {
          return jsonOk([runIncomplete, runTier, runGap, runComplete])
        }
        return new Response("{}", { status: 404 })
      })
    )

    render(<CustomReconcilePage />)
    await screen.findByText(/第 2 页超时/)

    const headingChipInc = screen.getByRole("heading", { name: /run_inc/ }).querySelector(".wi-state-chip")!
    expect(headingChipInc.classList.contains("wi-state-verified")).toBe(false)
    expect(headingChipInc.classList.contains("wi-state-pending")).toBe(true)

    await user.click(screen.getByRole("button", { name: /run_tier/ }))
    const headingChipTier = (await screen.findByRole("heading", { name: /run_tier/ })).querySelector(".wi-state-chip")!
    expect(headingChipTier.classList.contains("wi-state-verified")).toBe(false)
    expect(headingChipTier.classList.contains("wi-state-pending")).toBe(true)

    await user.click(screen.getByRole("button", { name: /run_gap/ }))
    await screen.findByText(/5 条历史时间或账号缺口/)
    const headingChipGap = screen.getByRole("heading", { name: /run_gap/ }).querySelector(".wi-state-chip")!
    expect(headingChipGap.classList.contains("wi-state-verified")).toBe(false)
    expect(headingChipGap.classList.contains("wi-state-pending")).toBe(true)

    await user.click(screen.getByRole("button", { name: /run_ok/ }))
    const headingChipOk = (await screen.findByRole("heading", { name: /run_ok/ })).querySelector(".wi-state-chip")!
    expect(headingChipOk.classList.contains("wi-state-verified")).toBe(true)
    expect(screen.queryByText(/完整性告警：/)).toBeNull()
  })

  it("renders side-by-side diff, MULTI_CANDIDATE badge, and non-mutation notice", async () => {
    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL) => {
        const url = String(input)
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/schemes/sch_1")) return jsonOk({ scheme: makeScheme(), versions: [makeVersion()] })
        if (url.includes("/schemes")) return jsonOk([makeScheme()])
        if (url.includes("/runs/run_1/diffs")) return jsonOk([makeDiff()])
        if (url.includes("/runs")) return jsonOk([makeRun()])
        return new Response("{}", { status: 404 })
      })
    )

    render(<CustomReconcilePage />)
    expect(await screen.findByText("本地 EDI 记录")).toBeTruthy()
    expect(
      within(screen.getByLabelText("差异条目列表")).getByText("重复候选冲突")
    ).toBeTruthy()
    expect(screen.getByText("仅核对证据，不修改订单交付状态")).toBeTruthy()
    expect(screen.getByText("外部系统记录")).toBeTruthy()
    expect(screen.getByText("字段级差异")).toBeTruthy()
    expect(screen.getByText(/"external": \[/)).toBeTruthy()
  })

  it("handles two-step inline CONFIRM_DIFF with Idempotency-Key reuse, 412 note preservation, and 404 clear", async () => {
    const user = userEvent.setup()
    let mode: "transient" | "replay" | "stale" | "missing" = "transient"
    let diffVersion = 3
    const posts: { key: string; ifMatch: string; body: Record<string, unknown> }[] = []

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/schemes/sch_1")) return jsonOk({ scheme: makeScheme(), versions: [makeVersion()] })
        if (url.includes("/schemes")) return jsonOk([makeScheme()])
        if (url.includes("/resolutions") && method === "POST") {
          const headers = init?.headers as Record<string, string>
          posts.push({
            key: headers["Idempotency-Key"] || "",
            ifMatch: headers["If-Match"] || "",
            body: JSON.parse(String(init?.body || "{}")),
          })
          if (mode === "transient") {
            mode = "replay"
            return new Response(JSON.stringify({ code: "5000", info: "瞬态故障" }), {
              status: 500,
              headers: { "Content-Type": "application/json" },
            })
          }
          if (mode === "replay") {
            return jsonOk({
              commandId: "cmd_1",
              diffId: "diff_1",
              runId: "run_1",
              outcome: "CONFIRM_DIFF",
              idempotentReplay: true,
              newStatus: "CONFIRMED",
              version: 4,
              externalSend: false,
              message: "差异已确认",
              executedAt: 1766187000000,
            })
          }
          if (mode === "stale") {
            diffVersion = 5
            return new Response(JSON.stringify({ code: "4012", info: "版本过期" }), {
              status: 412,
              headers: { "Content-Type": "application/json" },
            })
          }
          return new Response(JSON.stringify({ code: "4004", info: "不存在" }), {
            status: 404,
            headers: { "Content-Type": "application/json" },
          })
        }
        if (url.includes("/runs/run_1/diffs")) return jsonOk([makeDiff({ version: diffVersion })])
        if (url.includes("/runs")) return jsonOk([makeRun()])
        return new Response("{}", { status: 404 })
      })
    )

    render(<CustomReconcilePage />)
    await user.click(await screen.findByRole("button", { name: "确认差异" }))
    expect(posts.length).toBe(0)

    const panel = screen.getByRole("region", { name: "差异核销两步确认" })
    await user.click(within(panel).getByRole("checkbox", { name: /同时创建异常单/ }))
    await user.type(within(panel).getByLabelText(/核销依据/), "OMS 重复建单已核实")
    await user.click(within(panel).getByRole("button", { name: "确认执行" }))

    expect(await screen.findByText(/重试将沿用同一幂等键/)).toBeTruthy()
    expect(posts[0]!.ifMatch).toBe("3")
    expect(posts[0]!.body).toEqual({
      outcome: "CONFIRM_DIFF",
      note: "OMS 重复建单已核实",
      createException: true,
    })

    await user.click(within(panel).getByRole("button", { name: "确认执行" }))
    expect(await screen.findByText(/已按幂等结果返回：差异已确认/)).toBeTruthy()
    expect(posts[1]!.key).toBe(posts[0]!.key)

    // 412 preserves user note and refreshes version
    mode = "stale"
    await user.click(screen.getByRole("button", { name: "忽略差异" }))
    const noteBox = screen.getByLabelText(/核销依据/) as HTMLTextAreaElement
    await user.type(noteBox, "保留的忽略备注")
    await user.click(screen.getByRole("button", { name: "确认执行" }))
    expect(await screen.findByText("该差异已被他人更新，请刷新后重新核对。")).toBeTruthy()
    expect(noteBox.value).toBe("保留的忽略备注")
    await user.click(screen.getByRole("button", { name: "刷新最新差异" }))
    await waitFor(() =>
      expect(
        within(screen.getByRole("region", { name: "差异核销两步确认" })).getByText(
          "v5"
        )
      ).toBeTruthy()
    )
    expect((screen.getByLabelText(/核销依据/) as HTMLTextAreaElement).value).toBe("保留的忽略备注")

    // 404 clears detail cleanly
    mode = "missing"
    await user.click(screen.getByRole("button", { name: "确认执行" }))
    expect(await screen.findByText("无法访问该运行差异")).toBeTruthy()
    expect(screen.queryByRole("heading", { name: /PO-88001/ })).toBeNull()
  })

  it("aborts/ignores stale run & diff responses when switching partner", async () => {
    const user = userEvent.setup()
    let resolveStaleDiffs: ((res: Response) => void) | null = null
    let aborted = false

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
        if (url.includes("/schemes/sch_1")) return jsonOk({ scheme: makeScheme(), versions: [makeVersion()] })
        if (url.includes("/schemes")) {
          return jsonOk([
            makeScheme({ id: "sch_1", partnerCode: "ACME", name: "ACME 方案" }),
            makeScheme({ id: "sch_2", partnerCode: "BETA", name: "BETA 方案" }),
          ])
        }
        if (url.includes("/runs/run_1/diffs")) {
          init?.signal?.addEventListener("abort", () => {
            aborted = true
          })
          return new Promise<Response>((resolve) => {
            resolveStaleDiffs = resolve
          })
        }
        if (url.includes("partner=BETA")) {
          return jsonOk([makeRun({ id: "run_beta", schemeId: "sch_2", partnerCode: "BETA", accountCode: "B01" })])
        }
        if (url.includes("/runs/run_beta/diffs")) {
          return jsonOk([makeDiff({ id: "diff_beta", runId: "run_beta", partnerCode: "BETA", bizKey: "PO-BETA" })])
        }
        if (url.includes("/runs")) return jsonOk([makeRun({ id: "run_1", partnerCode: "ACME" })])
        return new Response("{}", { status: 404 })
      })
    )

    render(<CustomReconcilePage />)
    await waitFor(() => expect(resolveStaleDiffs).not.toBeNull())

    await user.selectOptions(screen.getByLabelText("交易伙伴筛选"), "BETA")
    expect(await screen.findByRole("button", { name: /PO-BETA/ })).toBeTruthy()
    expect(aborted).toBe(true)

    resolveStaleDiffs!(jsonOk([makeDiff({ id: "diff_stale", partnerCode: "ACME", bizKey: "PO-ACME-STALE" })]))
    await Promise.resolve()
    await waitFor(() => {
      expect(screen.getByRole("button", { name: /PO-BETA/ })).toBeTruthy()
      expect(screen.queryByRole("button", { name: /PO-ACME-STALE/ })).toBeNull()
    })
  })

  it("supports offline dry-run preview without external calls", async () => {
    const user = userEvent.setup()
    let capturedKey = ""
    let capturedBody: Record<string, unknown> | null = null

    vi.stubGlobal(
      "fetch",
      vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
        const url = String(input)
        const method = (init?.method || "GET").toUpperCase()
        if (url.includes("/api/admin/partners")) return jsonOk([])
        if (url.includes("/schemes/sch_1/runs") && method === "POST") {
          capturedKey = (init?.headers as Record<string, string>)["Idempotency-Key"] || ""
          capturedBody = JSON.parse(String(init?.body || "{}"))
          return jsonOk(makeRun({ id: "run_dry_1", diffCount: 1 }))
        }
        if (url.includes("/schemes/sch_1")) return jsonOk({ scheme: makeScheme(), versions: [makeVersion()] })
        if (url.includes("/schemes")) return jsonOk([makeScheme()])
        if (url.includes("/diffs")) return jsonOk([])
        if (url.includes("/runs")) return jsonOk([])
        return new Response("{}", { status: 404 })
      })
    )

    render(<CustomReconcilePage />)
    await user.click(await screen.findByText(/离线试算（Dry-Run/))
    await user.click(screen.getByRole("button", { name: "执行离线试算" }))

    expect(await screen.findByText(/离线试算完成（运行 run_dry_1/)).toBeTruthy()
    expect(capturedKey).toMatch(/^[A-Za-z0-9._:-]{1,128}$/)
    expect(capturedBody).toMatchObject({
      accountCode: "SHOP_US_01",
      dryRun: true,
      sampleLocal: [],
      sampleExternal: [],
    })
  })
})
