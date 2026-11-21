import { afterEach, expect, it, vi } from "vitest"
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react"
import { Order855Panel } from "../src/pages/Partners/Order855Panel"
const { browse, get, config, workflows, send } = vi.hoisted(() => ({
  browse: vi.fn(),
  get: vi.fn(),
  config: vi.fn(),
  workflows: vi.fn(),
  send: vi.fn(),
}))
vi.mock("../src/services/workflows", () => ({
  workflowsApi: { list: workflows },
}))
vi.mock("../src/services/order855", () => ({
  order855Example: "",
  order855Api: { browse, get, config, send, attempts: async () => [] },
}))
vi.mock("../src/components/edi/As2TracePanel", () => ({
  As2TracePanel: () => <div>收发原文日志</div>,
}))
const job = {
  id: "J1",
  partnerCode: "OTHER",
  orderId: "SO1",
  purchaseOrder: "PO1",
  status: "SENT",
  eventId: "E1",
  detail: "已核对MDN",
  createdAt: 1,
  updatedAt: 1,
  json: "{}",
  x12: "ST*855*1~",
}
afterEach(() => {
  cleanup()
  vi.clearAllMocks()
  vi.unstubAllGlobals()
  window.location.hash = ""
})
function receipts() {
  vi.stubGlobal(
    "fetch",
    vi.fn().mockImplementation(
      async () =>
        new Response(
          JSON.stringify({
            code: "0000",
            data: {
              E1: { status: "ACK_REJECTED", required: true, groups: [] },
            },
          }),
          { headers: { "Content-Type": "application/json" } }
        )
    )
  )
}
it("global register uses row partner and separates rejected 997 from verified MDN", async () => {
  receipts()
  browse.mockResolvedValue({ items: [job], total: 1, page: 1, pageSize: 20 })
  get.mockResolvedValue(job)
  workflows.mockResolvedValue([{ code: "855", installed: true, enabled: true }])
  config.mockResolvedValue({ enabled: true })
  render(<Order855Panel code="" mode="records" standalone />)
  await screen.findByText("SO1")
  expect(browse).toHaveBeenCalledWith("", 1, "", "")
  expect(workflows).not.toHaveBeenCalled()
  expect(config).not.toHaveBeenCalled()
  expect(await screen.findByText(/997已拒绝/)).toBeTruthy()
  expect(screen.getByText(/MDN已验证/)).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "查看确认" }))
  await screen.findByText("已冻结的 X12 报文")
  expect(get).toHaveBeenCalledWith("OTHER", "J1")
  expect(
    screen.getByRole("link", { name: /查找原850订单/ }).getAttribute("href")
  ).toBe("#/order-sync?partner=OTHER&query=PO1")
  expect(send).not.toHaveBeenCalled()
})
it("history remains visible when configuration fails", async () => {
  receipts()
  workflows.mockRejectedValue(new Error("配置加载失败"))
  browse.mockResolvedValue({ items: [job], total: 1, page: 1, pageSize: 20 })
  render(<Order855Panel code="OTHER" mode="records" standalone />)
  await screen.findByText("SO1")
  expect(screen.getByText(/配置加载失败/)).toBeTruthy()
})
it("preserves purchaseOrder from order link and filters on server", async () => {
  window.location.hash = "#/confirmations?purchaseOrder=PO1"
  browse.mockResolvedValue({ items: [], total: 0, page: 1, pageSize: 20 })
  render(<Order855Panel code="" mode="records" standalone />)
  await waitFor(() => expect(browse).toHaveBeenCalledWith("", 1, "PO1", ""))
  fireEvent.change(screen.getByPlaceholderText("按采购订单号查找确认"), {
    target: { value: "PO2" },
  })
  fireEvent.click(screen.getByRole("button", { name: "查询" }))
  await waitFor(() => expect(browse).toHaveBeenCalledWith("", 1, "PO2", ""))
})
