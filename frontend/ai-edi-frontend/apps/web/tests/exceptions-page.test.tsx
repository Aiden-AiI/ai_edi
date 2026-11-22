import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { ExceptionsPage } from "../src/pages/Exceptions/ExceptionsPage"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  window.location.hash = ""
})

it("renders exception hub, deterministic playbook with AI disabled, blocks UNCONFIRMED replay and performs idempotent replay", async () => {
  const user = userEvent.setup()

  const caseReplayable = {
    id: "exc-503",
    orgId: "default",
    partnerCode: "WALMART",
    docType: "850",
    sourceStage: "REST_PUSH",
    sourceRefId: "a".repeat(64),
    orderNumber: "PO-1001",
    errorCode: "HTTP_5XX_UPSTREAM",
    severity: "ERROR",
    summary: "HTTP 503 downstream busy",
    status: "OPEN",
    assignee: "",
    resolutionNote: "",
    createdAt: 1730000000000,
    updatedAt: 1730000001000,
  }

  const caseUnconfirmed = {
    id: "exc-unconf",
    orgId: "default",
    partnerCode: "WALMART",
    docType: "850",
    sourceStage: "REST_PUSH",
    sourceRefId: "b".repeat(64),
    orderNumber: "PO-1002",
    errorCode: "HTTP_TIMEOUT_UNCONFIRMED",
    severity: "CRITICAL",
    summary: "未收到HTTP响应：HttpTimeoutException",
    status: "OPEN",
    assignee: "",
    resolutionNote: "",
    createdAt: 1730000000000,
    updatedAt: 1730000002000,
  }

  const replayRequests: Array<{ idempotencyKey: string; reason: string; confirmed: boolean }> = []
  let resolved = false

  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url.startsWith("/api/admin/ops/exceptions?") && method === "GET") {
      return jsonOk({
        items: [
          resolved ? { ...caseReplayable, status: "RESOLVED" } : caseReplayable,
          caseUnconfirmed,
        ],
        total: 2,
        page: 1,
        size: 20,
      })
    }
    if (url === "/api/admin/ops/exceptions/exc-503" && method === "GET") {
      return jsonOk({
        item: resolved ? { ...caseReplayable, status: "RESOLVED" } : caseReplayable,
        playbook: {
          errorCode: "HTTP_5XX_UPSTREAM",
          category: "HTTP",
          title: "内部接口服务异常（HTTP 5xx）",
          likelyCauses: ["下游 OMS/ERP 正在重启或内部报错"],
          checkSteps: ["确认下游 OMS 服务恢复健康（HTTP 2xx）"],
          replayable: true,
          replayHint: "确认内部服务恢复后可通过安全重放再次推送 850",
        },
        replays: resolved
          ? [
              {
                id: 1,
                orgId: "default",
                idempotencyKey: replayRequests[0]?.idempotencyKey || "k1",
                exceptionId: "exc-503",
                partnerCode: "WALMART",
                sourceStage: "REST_PUSH",
                sourceRefId: "a".repeat(64),
                operatorAccount: "E1001",
                confirmReason: "OMS 已恢复",
                status: "SUCCEEDED",
                resultDetail: "850状态=SYNCED",
                createdAt: 1730000005000,
                completedAt: 1730000006000,
              },
            ]
          : [],
        aiDiagnosisAvailable: false,
      })
    }
    if (url === "/api/admin/ops/exceptions/exc-unconf" && method === "GET") {
      return jsonOk({
        item: caseUnconfirmed,
        playbook: {
          errorCode: "HTTP_TIMEOUT_UNCONFIRMED",
          category: "HTTP",
          title: "调用内部接口超时，结果不确定（UNCONFIRMED）",
          likelyCauses: ["下游 OMS 响应慢于 readTimeoutMs"],
          checkSteps: ["必须先到内部 OMS 按订单号核对是否已经落单！"],
          replayable: false,
          replayHint: "结果不确定（UNCONFIRMED）严禁盲目重放",
        },
        replays: [],
        aiDiagnosisAvailable: false,
      })
    }
    if (url === "/api/admin/ops/exceptions/exc-503/replay" && method === "POST") {
      const body = JSON.parse(String(init?.body || "{}"))
      replayRequests.push(body)
      resolved = true
      return jsonOk({
        audit: {
          id: 1,
          orgId: "default",
          idempotencyKey: body.idempotencyKey,
          exceptionId: "exc-503",
          partnerCode: "WALMART",
          sourceStage: "REST_PUSH",
          sourceRefId: "a".repeat(64),
          operatorAccount: "E1001",
          confirmReason: body.reason,
          status: "SUCCEEDED",
          resultDetail: "850状态=SYNCED",
          createdAt: 1730000005000,
          completedAt: 1730000006000,
        },
        exceptionCase: { ...caseReplayable, status: "RESOLVED" },
        deduplicated: false,
      })
    }
    return new Response("{}", {
      status: 404,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  // 通过 URL 深链接打开 exc-503
  window.location.hash = "#/exceptions?id=exc-503"
  render(<ExceptionsPage />)

  await waitFor(() =>
    expect(screen.getByText(/内部接口服务异常（HTTP 5xx）/)).toBeTruthy()
  )
  expect(screen.getByText("确定性规则手册（不依赖 AI）")).toBeTruthy()
  expect(screen.getByText("AI 辅助诊断：已关闭/未配置")).toBeTruthy()
  expect(screen.getByText("确认下游 OMS 服务恢复健康（HTTP 2xx）")).toBeTruthy()

  // 安全重放需要人工勾选确认与填写原因
  await user.type(screen.getByLabelText("重放原因"), "OMS 已恢复并核实未重复")
  await user.click(
    screen.getByRole("checkbox", {
      name: "我已对照排查步骤核实对端状态，确认执行安全重放",
    })
  )
  await user.click(screen.getByRole("button", { name: "执行安全重放" }))

  await waitFor(() => expect(replayRequests.length).toBe(1))
  expect(replayRequests[0].confirmed).toBe(true)
  expect(replayRequests[0].idempotencyKey).toMatch(/^replay-exc503-/)

  // 切换到 UNCONFIRMED 异常单：禁止安全重放提示可见，无执行重放按钮
  const openButtons = screen.getAllByRole("button", { name: "查看与处置" })
  await user.click(openButtons[1])

  await waitFor(() =>
    expect(screen.getByText(/禁止直接安全重放：/)).toBeTruthy()
  )
  expect(screen.queryByRole("button", { name: "执行安全重放" })).toBeNull()
})
