import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { InventoryPage } from "../src/pages/Inventory/InventoryPage"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it("displays 846 blocked status, gate violations comparison, approves with reason, and updates gate policy", async () => {
  const user = userEvent.setup()

  let jobStatus = "BLOCKED"
  let gateStatus: "BLOCKED" | "APPROVED" = "BLOCKED"
  let decidedBy = ""
  let decisionNote = ""
  let policyMode: "BLOCK" | "WARN_ONLY" = "BLOCK"
  const approveReasons: string[] = []
  let savedPolicyBody: Record<string, unknown> | null = null

  const baseJob = {
    id: "batch-trunc-1",
    partner: "TARGET",
    filename: "inv-trunc.csv",
    requestKey: "req-12345678",
    sha256: "a".repeat(64),
    bytes: 4096,
    items: 40,
    detail: "846质量闸门已阻断发送：SKU 总数由 100 降至 40",
    eventId: null,
    createdAt: 1730000000000,
    updatedAt: 1730000005000,
    functionalAck: null,
  }

  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url.startsWith("/api/admin/partners") && method === "GET") {
      return jsonOk([{ partnerCode: "TARGET", partnerName: "Target Corp", status: "ACTIVE" }])
    }
    if (url.startsWith("/api/admin/inventory846?") && method === "GET") {
      return jsonOk({
        items: [{ ...baseJob, status: jobStatus }],
        total: 1,
        page: 1,
        size: 20,
      })
    }
    if (url.endsWith("/api/admin/inventory846/batches/batch-trunc-1/gate") && method === "GET") {
      return jsonOk({
        record: {
          id: "gate-1",
          orgId: "default",
          partnerCode: "TARGET",
          batchId: "batch-trunc-1",
          mode: policyMode,
          status: gateStatus,
          skuCount: 40,
          prevSkuCount: 100,
          totalQty: 300,
          prevTotalQty: 1000,
          zeroSkuCount: 2,
          zeroSkuRatio: 0.05,
          violations: [
            {
              errorCode: "GATE846_SKU_DROP",
              metric: "SKU_COUNT",
              actualValue: "40",
              baselineValue: "100",
              thresholdPct: 30,
              observedPct: 60,
              message: "SKU 总数由 100 降至 40，降幅 60.0% 达到阻断阈值 30.0%",
            },
          ],
          decidedBy,
          decisionNote,
          createdAt: 1730000000000,
          decidedAt: decidedBy ? 1730000009000 : null,
        },
        policy: {
          orgId: "default",
          partnerCode: "TARGET",
          mode: policyMode,
          skuDropPct: 30,
          qtyChangePct: 50,
          zeroRatioPct: 80,
          updatedBy: "admin",
          updatedAt: 1730000000000,
        },
      })
    }
    if (url.endsWith("/api/admin/inventory846/partners/TARGET/gate-policy")) {
      if (method === "PUT") {
        const body = JSON.parse(String(init?.body || "{}"))
        savedPolicyBody = body
        policyMode = body.mode
        return jsonOk({
          orgId: "default",
          partnerCode: "TARGET",
          mode: body.mode,
          skuDropPct: body.skuDropPct,
          qtyChangePct: body.qtyChangePct,
          zeroRatioPct: body.zeroRatioPct,
          updatedBy: "admin",
          updatedAt: 1730000010000,
        })
      }
      return jsonOk({
        orgId: "default",
        partnerCode: "TARGET",
        mode: policyMode,
        skuDropPct: 30,
        qtyChangePct: 50,
        zeroRatioPct: 80,
        updatedBy: "system",
        updatedAt: 0,
      })
    }
    if (url.endsWith("/api/admin/inventory846/batches/batch-trunc-1/gate/approve") && method === "POST") {
      const body = JSON.parse(String(init?.body || "{}"))
      approveReasons.push(body.reason)
      jobStatus = "QUEUED"
      gateStatus = "APPROVED"
      decidedBy = "op1"
      decisionNote = body.reason
      return jsonOk({
        job: { ...baseJob, status: "QUEUED", detail: `人工审批放行：${body.reason}` },
        gate: {
          id: "gate-1",
          orgId: "default",
          partnerCode: "TARGET",
          batchId: "batch-trunc-1",
          mode: policyMode,
          status: "APPROVED",
          skuCount: 40,
          prevSkuCount: 100,
          totalQty: 300,
          prevTotalQty: 1000,
          zeroSkuCount: 2,
          zeroSkuRatio: 0.05,
          violations: [],
          decidedBy: "op1",
          decisionNote: body.reason,
          createdAt: 1730000000000,
          decidedAt: 1730000009000,
        },
      })
    }
    return new Response("{}", {
      status: 404,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  render(<InventoryPage partner="TARGET" />)

  await waitFor(() => expect(screen.getByText("⛔ 闸门拦截（待审批）")).toBeTruthy())
  await user.click(screen.getByRole("button", { name: "详情与原文件" }))

  await waitFor(() => expect(screen.getByText("846 发送前质量闸门")).toBeTruthy())
  expect(screen.getByText("40 / 100")).toBeTruthy()
  expect(screen.getByText("300 / 1000")).toBeTruthy()
  expect(screen.getByText("GATE846_SKU_DROP")).toBeTruthy()

  // Blank reason validation
  await user.click(screen.getByRole("button", { name: "审批放行并入队发送" }))
  await waitFor(() => expect(screen.getByText(/请填写人工核实与审批理由/)).toBeTruthy())

  // Valid approval
  const reasonInput = screen.getByPlaceholderText(/季节性清仓下架/)
  await user.type(reasonInput, "已确认季节清仓下架")
  await user.click(screen.getByRole("button", { name: "审批放行并入队发送" }))

  await waitFor(() => expect(approveReasons).toEqual(["已确认季节清仓下架"]))
  await waitFor(() => expect(screen.getByText("已审批放行并提交至 846 发送队列")).toBeTruthy())

  // Update partner gate policy
  await user.click(screen.getByRole("button", { name: "调整 TARGET 闸门阈值" }))
  await user.selectOptions(screen.getByLabelText("动作模式"), "WARN_ONLY")
  await user.click(screen.getByRole("button", { name: "保存阈值策略" }))

  await waitFor(() => expect(savedPolicyBody).toMatchObject({ mode: "WARN_ONLY" }))
})
