import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { AppShell } from "../src/components/layout/AppShell"
import { AiGatewayPanel } from "../src/pages/AiSettings/AiGatewayPanel"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

const degradedSnapshot = {
  state: "DEGRADED",
  reason: "连续失败触发自动降级，60秒后尝试探测",
  dailyTokensUsed: 1200,
  dailyTokenBudget: 2000000,
  nextProbeAt: "2026-11-22T02:00:00Z",
  consecutiveFailures: 3,
  capabilities: [
    {
      id: "ai.incident.analysis",
      name: "异常摘要分析",
      featureFlag: "incidentAnalysis",
      enabled: false,
      deterministicFallback: "规则分类与本地错误码处置手册",
      verificationGate: "白名单脱敏模板，只读输出",
      readOnly: true,
    },
  ],
}

it("renders global AI degraded banner in AppShell and never throws when endpoints fail", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.endsWith("/api/admin/ai/health")) {
        return jsonOk(degradedSnapshot)
      }
      throw new Error("unmocked")
    })
  )

  render(
    <AppShell path="dashboard">
      <div>核心 EDI 正常工作</div>
    </AppShell>
  )

  const banner = await screen.findByRole("status")
  expect(banner.textContent).toContain("AI 服务已降级")
  expect(banner.textContent).toContain("确定性规则链路不受影响")
  expect(screen.getByText("核心 EDI 正常工作")).toBeTruthy()
})

it("displays capability fallback matrix and triggers manual circuit reset in AiGatewayPanel", async () => {
  const user = userEvent.setup()
  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url.endsWith("/api/admin/ai/health")) {
      return jsonOk(degradedSnapshot)
    }
    if (url.endsWith("/api/admin/ai/usage/today")) {
      return jsonOk([
        {
          usageDate: "2026-11-22",
          orgId: "default",
          providerId: "ollama",
          capabilityId: "ai.incident.analysis",
          promptTokens: 800,
          completionTokens: 400,
          requestCount: 4,
          updatedAt: 1730000000000,
        },
      ])
    }
    if (url.endsWith("/api/admin/ai/circuit/reset") && method === "POST") {
      return jsonOk({
        ...degradedSnapshot,
        state: "HALF_OPEN",
        consecutiveFailures: 0,
      })
    }
    return new Response("{}", {
      status: 404,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  render(<AiGatewayPanel />)

  await waitFor(() => expect(screen.getByText("异常摘要分析")).toBeTruthy())
  expect(screen.getByText("规则分类与本地错误码处置手册")).toBeTruthy()
  expect(screen.getByText(/1,200 \/ 2,000,000/)).toBeTruthy()

  await user.click(screen.getByRole("button", { name: "手工复位熔断器" }))
  await waitFor(() =>
    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining("/api/admin/ai/circuit/reset"),
      expect.objectContaining({ method: "POST" })
    )
  )
})
