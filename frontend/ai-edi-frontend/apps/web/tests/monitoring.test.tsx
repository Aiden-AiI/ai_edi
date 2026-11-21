import { it, expect, vi, beforeEach } from "vitest"
import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { MessagesPage } from "../src/pages/Messages/MessagesPage"
import { MonitoringPage } from "../src/pages/Monitoring/MonitoringPage"
import { monitoringApi } from "../src/services/monitoring"
import { api } from "../src/services/api"
vi.mock("../src/components/charts/OrderDistribution", () => ({
  OrderDistribution: () => <div>真实订单状态图</div>,
}))
const message = {
  id: 1,
  messageNo: "M / 1",
  partnerCode: "P",
  direction: "INBOUND",
  status: "FAILED",
  mdnStatus: "SENT",
  errorMessage: "解析失败",
  createTime: "2026-10-03T10:00:00",
  updateTime: "2026-10-03T10:01:00",
}
const fetchMock = vi.fn()
beforeEach(() => {
  fetchMock.mockReset()
  vi.stubGlobal("fetch", fetchMock)
  fetchMock.mockImplementation(async (url: string) => {
    const data = url.includes("/messages/")
      ? {
          message,
          interchanges: [
            {
              id: 1,
              docType: "850",
              poNumber: "PO1",
              isaControl: "1",
              gsControl: "2",
              stControl: "3",
            },
          ],
          logs: [
            {
              id: 1,
              step: "X12",
              result: "FAILED",
              detail: "ST02不匹配",
              createTime: "2026-10-03T10:00:00",
            },
          ],
        }
      : url.includes("/messages?")
        ? [message]
        : url.includes("/metrics")
          ? {
              workerActive: 1,
              workerQueue: 2,
              heapUsedBytes: 1048576,
              "as2.receiveCount": 4,
            }
          : url.includes("/jobs?")
            ? { items: [], total: 7, counts: { SYNCED: 5, ERROR: 2 } }
            : []
    return new Response(JSON.stringify({ code: "0000", data }), {
      headers: { "content-type": "application/json" },
    })
  })
})
it("uses bounded real message query and escaped detail path", async () => {
  await monitoringApi.messages("A / B")
  expect(fetchMock.mock.calls[0][0]).toBe(
    "/api/admin/messages?limit=200&partnerCode=A+%2F+B"
  )
  await monitoringApi.detail("M / 1")
  expect(fetchMock.mock.calls[1][0]).toBe("/api/admin/messages/M%20%2F%201")
})
it("shows real database failure details and logs without invented raw or AI tabs", async () => {
  const user = userEvent.setup()
  render(<MessagesPage />)
  await user.click(screen.getByRole("tab", { name: "报文处理记录" }))
  await user.click(await screen.findByRole("button", { name: "详情与日志" }))
  await screen.findByRole("tab", { name: "处理日志" })
  await user.click(screen.getByRole("tab", { name: "处理日志" }))
  expect(await screen.findByText("ST02不匹配")).toBeTruthy()
  expect(screen.queryByRole("tab", { name: "AI Analysis" })).toBeNull()
  expect(screen.queryByRole("tab", { name: "Raw EDI" })).toBeNull()
  expect(
    fetchMock.mock.calls.every(([url]) => String(url).startsWith("/api/admin/"))
  ).toBe(true)
})
it("labels totals and process counters honestly; missing fields remain unknown", async () => {
  render(<MonitoringPage />)
  await screen.findByText("7")
  expect(await screen.findByText("5")).toBeTruthy()
  expect(screen.queryByText("今日消息数")).toBeNull()
  expect(screen.getAllByText("—").length).toBeGreaterThan(0)
  expect(screen.getByText("AS2 接收计数")).toBeTruthy()
})
it("never retries a timed-out write and reports uncertain server outcome", async () => {
  vi.useFakeTimers()
  fetchMock.mockImplementation(
    (_url, options: RequestInit) =>
      new Promise((_resolve, reject) =>
        options.signal?.addEventListener("abort", () =>
          reject(new DOMException("aborted", "AbortError"))
        )
      )
  )
  const pending = api("/test", { method: "POST" }),
    assertion = expect(pending).rejects.toThrow("服务端可能仍在执行")
  await vi.advanceTimersByTimeAsync(180000)
  await assertion
  expect(fetchMock).toHaveBeenCalledTimes(1)
  vi.useRealTimers()
})
it("reports backend business errors returned with HTTP200", async () => {
  fetchMock.mockResolvedValueOnce(
    new Response(JSON.stringify({ code: "3001", info: "X12 invalid" }), {
      headers: { "content-type": "application/json" },
    })
  )
  await expect(monitoringApi.messages("")).rejects.toThrow("X12 invalid")
})

it("filters actual AS2 IN/OUT directions, not database enum values", async () => {
  fetchMock.mockImplementation(
    async (url: string) =>
      new Response(
        JSON.stringify({
          code: "0000",
          data: url.includes("/events")
            ? {
                items: [
                  {
                    id: "i",
                    partnerCode: "P",
                    direction: "IN",
                    messageId: "in-id",
                    status: "RECEIVED",
                    detail: "received",
                    bytes: 1,
                    timestamp: "2026-10-03T10:00:00Z",
                  },
                  {
                    id: "o",
                    partnerCode: "P",
                    direction: "OUT",
                    messageId: "out-id",
                    status: "MDN_VERIFIED",
                    detail: "sent",
                    bytes: 1,
                    timestamp: "2026-10-03T11:00:00Z",
                  },
                ]
                  .filter(
                    (e) =>
                      !new URL(url, "http://localhost").searchParams.get(
                        "direction"
                      ) ||
                      e.direction ===
                        new URL(url, "http://localhost").searchParams.get(
                          "direction"
                        )
                  )
                  .map((event) => ({
                    event,
                    metadata: { docTypes: ["850"], orderNumbers: [] },
                  })),
                total: 2,
                page: 1,
                size: 20,
              }
            : [],
        }),
        { headers: { "content-type": "application/json" } }
      )
  )
  const user = userEvent.setup()
  render(<MessagesPage partner="P" />)
  await screen.findByRole("button", { name: "out-id", exact: true })
  screen.getByRole("combobox", { name: "方向" }).focus()
  await user.keyboard("{ArrowDown}")
  await user.click(
    await screen.findByRole("option", { name: "接收", exact: true })
  )
  expect(
    await screen.findByRole("button", { name: "in-id", exact: true })
  ).toBeTruthy()
  expect(
    screen.queryByRole("button", { name: "out-id", exact: true })
  ).toBeNull()
})
