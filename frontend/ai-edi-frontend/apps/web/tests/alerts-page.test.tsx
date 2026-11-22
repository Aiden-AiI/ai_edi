import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { AlertsPage } from "../src/pages/Alerts/AlertsPage"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it("manages certificate expiry dashboard, masked DingTalk channel CRUD/test, dedup rules and delivery history", async () => {
  const user = userEvent.setup()

  let channels: Array<{
    id: string
    name: string
    channelType: string
    enabled: boolean
    webhookMasked: string
    webhookConfigured: boolean
    secretConfigured: boolean
    updatedBy: string
    updatedAt: number
  }> = []
  let rules: Array<{
    id: string
    orgId: string
    name: string
    partnerCode: string
    docType: string
    eventCategory: string
    minSeverity: string
    channelId: string
    dedupWindowSeconds: number
    enabled: boolean
    updatedAt: number
  }> = []
  let testTriggered = false
  let scanTriggered = false

  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url === "/api/admin/ops/certificates/expiry" && method === "GET") {
      return jsonOk({
        scannedAt: 1730000000000,
        totalCertificates: 2,
        expiredCount: 1,
        within1dCount: 0,
        within7dCount: 1,
        within30dCount: 0,
        alertsTriggered: 0,
        items: [
          {
            subjectId: "PARTNER:P1:1",
            ownerType: "PARTNER",
            partnerCode: "P1",
            subjectName: "CN=p1-expired",
            fingerprintSha256: "abc",
            certStatus: "ACTIVE",
            expiresAt: "2026-11-18T00:00:00Z",
            daysRemaining: -3,
            alertBucket: "EXPIRED",
          },
          {
            subjectId: "SELF:MY_AS2",
            ownerType: "SELF",
            partnerCode: "SELF",
            subjectName: "MY_AS2",
            fingerprintSha256: "def",
            certStatus: "ACTIVE",
            expiresAt: "2026-11-26T00:00:00Z",
            daysRemaining: 5,
            alertBucket: "7D",
          },
        ],
      })
    }
    if (url === "/api/admin/ops/certificates/scan" && method === "POST") {
      scanTriggered = true
      return jsonOk({
        scannedAt: 1730000001000,
        totalCertificates: 2,
        expiredCount: 1,
        within1dCount: 0,
        within7dCount: 1,
        within30dCount: 0,
        alertsTriggered: 2,
        items: [],
      })
    }
    if (url === "/api/admin/ops/alert-channels" && method === "GET") {
      return jsonOk(channels)
    }
    if (url === "/api/admin/ops/alert-channels" && method === "POST") {
      const body = JSON.parse(String(init?.body || "{}"))
      const saved = {
        id: "ch-1",
        name: body.name,
        channelType: "DINGTALK_ROBOT",
        enabled: body.enabled,
        webhookMasked: "https://oapi.dingtalk.com/robot/send?****1234",
        webhookConfigured: true,
        secretConfigured: Boolean(body.secret),
        updatedBy: "E1001",
        updatedAt: 1730000002000,
      }
      channels = [saved]
      return jsonOk(saved)
    }
    if (url === "/api/admin/ops/alert-channels/ch-1/test" && method === "POST") {
      testTriggered = true
      return jsonOk({ success: true, detail: "已发送钉钉告警" })
    }
    if (url === "/api/admin/ops/alert-rules" && method === "GET") {
      return jsonOk(rules)
    }
    if (url === "/api/admin/ops/alert-rules" && method === "POST") {
      const body = JSON.parse(String(init?.body || "{}"))
      const saved = {
        id: "rule-1",
        orgId: "default",
        name: body.name,
        partnerCode: body.partnerCode,
        docType: body.docType,
        eventCategory: body.eventCategory,
        minSeverity: body.minSeverity,
        channelId: body.channelId,
        dedupWindowSeconds: body.dedupWindowSeconds,
        enabled: body.enabled,
        updatedAt: 1730000003000,
      }
      rules = [saved]
      return jsonOk(saved)
    }
    if (url.startsWith("/api/admin/ops/alert-deliveries")) {
      return jsonOk({
        items: [
          {
            id: 1,
            orgId: "default",
            ruleId: "rule-1",
            channelId: "ch-1",
            dedupKey: "EXC:P1:HTTP_5XX_UPSTREAM",
            severity: "CRITICAL",
            title: "P1 850 异常",
            body: "HTTP 503",
            suppressedCount: 2,
            status: "SENT",
            errorDetail: "已发送钉钉告警",
            createdAt: 1730000004000,
          },
        ],
        total: 1,
        page: 1,
        size: 20,
      })
    }
    return new Response("{}", {
      status: 404,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  render(<AlertsPage />)

  await waitFor(() => expect(screen.getByText("CN=p1-expired")).toBeTruthy())
  expect(screen.getByText("已合并 2 次")).toBeTruthy()

  await user.type(screen.getByLabelText("通道名称"), "运维钉钉群")
  const webhookInput = screen.getByLabelText("钉钉 Webhook 地址")
  await user.click(webhookInput)
  await user.paste("https://oapi.dingtalk.com/robot/send?access_token=secret_1234")
  await user.type(screen.getByLabelText("加签密钥"), "SEC_MY_KEY")
  await user.click(screen.getByRole("button", { name: "保存告警通道" }))

  await waitFor(() =>
    expect(
      screen.getAllByText(/https:\/\/oapi\.dingtalk\.com\/robot\/send\?\*\*\*\*1234/).length
    ).toBeGreaterThanOrEqual(1)
  )

  await user.click(screen.getByRole("button", { name: "发送测试" }))
  await waitFor(() => expect(testTriggered).toBe(true))

  await user.type(screen.getByLabelText("规则名称"), "全部异常规则")
  await user.click(screen.getByRole("button", { name: "保存告警规则" }))
  await waitFor(() => expect(screen.getByText("全部异常规则")).toBeTruthy())

  await user.click(screen.getByRole("button", { name: "立即扫描并触发预警" }))
  await waitFor(() => expect(scanTriggered).toBe(true))
}, 15000)
