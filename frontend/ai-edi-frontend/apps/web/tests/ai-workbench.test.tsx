import { it, expect, vi, beforeEach } from "vitest"
import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { AiAnalysisPage } from "../src/pages/AI/AiAnalysisPage"
import { AiChatPage } from "../src/pages/AI/AiChatPage"
import { AiSettingsPage } from "../src/pages/AiSettings/AiSettingsPage"
const fetchMock = vi.fn()
beforeEach(() => {
  vi.stubGlobal("fetch", fetchMock)
  fetchMock.mockReset()
  fetchMock.mockImplementation(
    async (url: string) =>
      new Response(
        JSON.stringify({
          code: "0000",
          data: url.includes("/activity?")
            ? {
                scope: {
                  partner: "P",
                  start: 0,
                  end: 10000,
                  type: "",
                  order: "",
                  page: 1,
                  size: 20,
                },
                indexComplete: true,
                indexError: "",
                total: 500,
                incoming: 499,
                outgoing: 1,
                duplicateReceipts: 498,
                httpErrors: 0,
                unconfirmed: 1,
                statuses: {},
                duplicates: [
                  {
                    kind: "MESSAGE_ID",
                    partner: "P",
                    reference: "id",
                    receipts: 499,
                    extra: 498,
                    messageIds: 1,
                    first: "2026-10-05T00:00:00Z",
                    last: "2026-10-05T00:00:00Z",
                  },
                ],
                events: [],
                orders: [],
              }
            : url.includes("/ai/model")
              ? {
                  revision: 0,
                  enabled: false,
                  provider: "Agnes",
                  baseUrl: "https://example.com",
                  completionsPath: "/v1/chat/completions",
                  model: "agnes-2.5-flash",
                  contextTokens: 8000,
                  maxOutputTokens: 1000,
                  temperature: 0,
                  topP: 1,
                  timeoutMs: 10000,
                  keyConfigured: false,
                  source: "ENVIRONMENT",
                }
              : url.includes("/connectors/openobserve")
                ? {
                    revision: 0,
                    enabled: false,
                    baseUrl: "https://logs.example.com",
                    organization: "default",
                    stream: "stream",
                    authType: "BASIC",
                    username: "",
                    secretConfigured: false,
                    messageField: "log",
                    serviceField: "service_name",
                    orderField: "",
                  }
                : url.includes("/conversations?")
                  ? [
                      {
                        id: "c",
                        partner: "P",
                        title: "伙伴配置草稿",
                        timestamp: "2026-10-05T00:00:00Z",
                      },
                    ]
                  : url.includes("/c/messages")
                    ? [
                        {
                          id: "m",
                          conversationId: "c",
                          role: "assistant",
                          text: "已生成草稿",
                          status: "COMPLETED",
                          planId: "p",
                          references: [],
                          timestamp: "2026-10-05T00:00:00Z",
                        },
                      ]
                    : url.includes("/plans/p")
                      ? {
                          id: "p",
                          kind: "PARTNER",
                          status: "DRAFT",
                          fields: { partnerCode: "NEW" },
                          missing: ["as2Url"],
                          detail: "草稿未生效",
                          timestamp: "2026-10-05T00:00:00Z",
                        }
                      : [],
        }),
        { headers: { "content-type": "application/json" } }
      )
  )
})
it("uses database totals rather than visible page length and backend pagination", async () => {
  const user = userEvent.setup()
  render(<AiAnalysisPage partner="P" />)
  await screen.findByText("收发记录 · 500")
  expect(screen.getAllByText("498").length).toBe(2)
  await user.click(screen.getByRole("button", { name: "下一页" }))
  expect(
    fetchMock.mock.calls.some(
      ([url]) => url.includes("page=2") && url.includes("partner=P")
    )
  ).toBe(true)
})
it("shows draft without applying and disables incomplete configurations", async () => {
  const user = userEvent.setup()
  render(<AiChatPage partner="P" />)
  await user.click(await screen.findByRole("button", { name: /伙伴配置草稿/ }))
  expect(await screen.findByText("对方接收 URL")).toBeTruthy()
  expect(screen.getByText(/对方的 AS2 接收地址/)).toBeTruthy()
  expect(
    screen
      .getByRole("button", { name: "确认保存（保持停用）" })
      .hasAttribute("disabled")
  ).toBe(true)
  await user.type(
    screen.getByRole("textbox", { name: "对方接收 URL" }),
    "https://partner.example/as2"
  )
  await user.click(screen.getByRole("button", { name: "写入本轮草稿" }))
  expect(
    fetchMock.mock.calls.some(
      ([url, options]) =>
        String(url).includes("/plans/p/fields") && options?.method === "POST"
    )
  ).toBe(true)
  expect(
    fetchMock.mock.calls.some(
      ([url, options]) =>
        String(url).endsWith("/messages") && options?.method === "POST"
    )
  ).toBe(false)
})
it("provides log connection configuration separately and never echoes a saved secret", async () => {
  render(<AiSettingsPage tab="logs" />)
  expect(await screen.findByText("OpenObserve 日志连接")).toBeTruthy()
  expect(screen.getByLabelText("查询凭据").getAttribute("type")).toBe(
    "password"
  )
  expect(
    fetchMock.mock.calls.some(([url]) =>
      url.includes("/connectors/openobserve")
    )
  ).toBe(true)
})

it("renders AI report headings and tables as escaped content, with no executable markup", async () => {
  const { AnalysisReport } = await import("../src/pages/AI/AnalysisReport")
  const { container } = render(
    <AnalysisReport
      text={
        "## 接口核对\n| 项目 | 次数 |\n| --- | --- |\n| **重复** | 2 |\n<script>alert(1)</script>"
      }
    />
  )
  expect(screen.getByRole("heading", { name: "接口核对" })).toBeTruthy()
  expect(screen.getByRole("columnheader", { name: "次数" })).toBeTruthy()
  expect(screen.getByText("重复").tagName).toBe("STRONG")
  expect(container.querySelector("script")).toBeNull()
  expect(screen.getByText("<script>alert(1)</script>")).toBeTruthy()
})

it("uses the provider catalog without a separate legacy connection", async () => {
  render(<AiSettingsPage />)
  expect(await screen.findByText("模型供应商")).toBeTruthy()
  expect(screen.queryByText(/旧版兼容连接/)).toBeNull()
  expect(
    fetchMock.mock.calls.some(([url]) => String(url).endsWith("/ai/model"))
  ).toBe(false)
})

it("sends chat with Enter but keeps Shift Enter and IME confirmation as editing", async () => {
  const user = userEvent.setup()
  render(<AiChatPage partner="P" />)
  const input = screen.getByRole("textbox", { name: "AI对话输入" })
  await user.type(input, "最近1小时的订单")
  await user.keyboard("{Shift>}{Enter}{/Shift}")
  expect((input as HTMLTextAreaElement).value).toContain("\n")
  const { fireEvent } = await import("@testing-library/react")
  fireEvent.keyDown(input, { key: "Enter", isComposing: true, keyCode: 229 })
  expect(
    fetchMock.mock.calls.some(([, options]) => options?.method === "POST")
  ).toBe(false)
  await user.keyboard("{Enter}")
  await new Promise((resolve) => setTimeout(resolve, 50))
  expect(
    fetchMock.mock.calls.some(
      ([url, options]) =>
        url.includes("/conversations") && options?.method === "POST"
    )
  ).toBe(true)
})
