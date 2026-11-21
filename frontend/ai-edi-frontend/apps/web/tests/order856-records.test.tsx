import { afterEach, expect, it, vi } from "vitest"
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
} from "@testing-library/react"
import { Order856Panel } from "../src/pages/Partners/Order856Panel"
import type { ShipmentJob, ShipmentProgress } from "../src/services/order856"
const { page, get, browse } = vi.hoisted(() => ({
  page: vi.fn(),
  get: vi.fn(),
  browse: vi.fn(),
}))
vi.mock("../src/services/workflows", () => ({
  workflowsApi: {
    list: async () => [{ code: "856", installed: true, enabled: true }],
  },
}))
vi.mock("../src/services/order856", () => ({
  order856Example: "",
  order856Api: {
    config: async () => ({
      enabled: true,
      autoSend: false,
      tokenConfigured: true,
      webhookPath: "/webhook",
    }),
    page,
    browse,
    get,
    attempts: async () => [],
  },
}))
const progress: ShipmentProgress = {
  status: "PARTIAL",
  label: "部分发货",
  notices: 2,
  issues: [],
  lines: [
    {
      sku: "SKU1",
      part: "PART1",
      unit: "EA",
      ordered: 3,
      shipped: 2,
      remaining: 1,
      overShipped: 0,
    },
  ],
}
const job: ShipmentJob = {
  id: "J1",
  partnerCode: "TEST",
  asnNumber: "ASN1",
  purchaseOrder: "PO1",
  status: "SENT",
  detail: "ok",
  createdAt: 1,
  updatedAt: 1,
  progress,
  shipment: {
    asnNumber: "ASN1",
    purchaseOrder: "PO1",
    asnDate: "20261006",
    usageIndicator: "P",
    error: "",
    packages: [
      {
        number: 1,
        carrier: "USPS",
        trackingNumber: "9235990407538200948438",
        shipDate: "20261006",
        items: [{ sku: "SKU1", part: "PART1", unit: "EA", quantity: 1 }],
      },
    ],
  },
}
afterEach(() => {
  cleanup()
  vi.clearAllMocks()
  window.location.hash = ""
})
it("shows ASN rows, package details and remaining order quantities separately from MDN", async () => {
  page.mockResolvedValue({
    items: [job, { ...job, id: "J2", asnNumber: "ASN2", status: "ERROR" }],
    total: 2,
    page: 1,
    pageSize: 20,
  })
  get.mockResolvedValue(job)
  render(<Order856Panel code="TEST" mode="records" />)
  await screen.findByText("ASN1")
  expect(screen.getAllByText(/部分发货/)).toHaveLength(2)
  expect(screen.getAllByText(/MDN已验证/)).toHaveLength(1)
  expect(screen.getAllByText(/发送失败/)).toHaveLength(1)
  fireEvent.click(screen.getAllByText("查看发货")[0]!)
  await screen.findByText("本次发货明细")
  expect(screen.getByText("剩余待发")).toBeTruthy()
  expect(screen.getByText("订购数量")).toBeTruthy()
  expect(screen.getAllByText("9235990407538200948438").length).toBeGreaterThan(
    0
  )
  expect(get).toHaveBeenCalledWith("TEST", "J1")
})
it("filters all ASN batches of an order through the server and preserves linked order filter", async () => {
  window.location.hash =
    "#/order-sync?partner=TEST&view=shipments&purchaseOrder=PO1"
  page.mockResolvedValue({ items: [], total: 0, page: 1, pageSize: 20 })
  render(<Order856Panel code="TEST" mode="records" />)
  await waitFor(() => expect(page).toHaveBeenCalledWith("TEST", 1, "PO1", ""))
  fireEvent.change(screen.getByPlaceholderText("按采购订单号查看各次发货"), {
    target: { value: "PO2" },
  })
  fireEvent.click(screen.getByRole("button", { name: "查询" }))
  await waitFor(() => expect(page).toHaveBeenCalledWith("TEST", 1, "PO2", ""))
})

it("standalone register shows unmatched shipments and loads details using each row partner", async () => {
  const unmatched = {
    ...job,
    partnerCode: "OTHER",
    progress: {
      status: "UNKNOWN",
      label: "无法核对",
      notices: 1,
      lines: [],
      issues: ["未找到同伙伴、同测试/生产环境的850订单"],
    },
  }
  browse.mockResolvedValue({
    items: [unmatched],
    total: 1,
    page: 1,
    pageSize: 20,
  })
  get.mockResolvedValue(unmatched)
  render(<Order856Panel code="" mode="records" standalone />)
  await screen.findByText("ASN1")
  expect(browse).toHaveBeenCalledWith("", 1, "", "")
  expect(screen.getByText(/⚠.*未关联订单/)).toBeTruthy()
  expect(screen.getByText("OTHER")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "查看发货" }))
  await screen.findByText("本次发货明细")
  expect(get).toHaveBeenCalledWith("OTHER", "J1")
  expect(page).not.toHaveBeenCalled()
})
