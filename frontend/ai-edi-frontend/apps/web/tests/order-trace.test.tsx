import { it, expect, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { OrderTracePanel } from "../src/pages/OrderSync/OrderTracePanel"
import type { OrderJob } from "../src/types/edi"
const job: OrderJob = {
  id: "J",
  sourceId: "source",
  partnerCode: "P",
  orderId: "O",
  usageIndicator: "T",
  body: { yt_order: { order_id: "O", order_date: "", distributor_id: "P" } },
  status: "SYNCED",
  detail: "",
  timestamp: "",
}
vi.mock("../src/services/edi", () => ({
  ordersApi: {
    trace: vi.fn(async () => ({
      job: { body: { yt_order: { order_id: "O" } } },
      source: { messageId: "M1", xml: "<saved-xml />" },
      event: {
        messageId: "M1",
        status: "RECEIVED",
        timestamp: "2026-10-03T00:00:00Z",
        bytes: 123,
        detail: "saved inbound event",
      },
      rawX12: "saved original X12",
      run: {
        id: "source",
        partnerCode: "P",
        messageId: "M1",
        revision: 1,
        timestamp: "2026-10-03T00:00:00Z",
        steps: [{ node: "X12", status: "SUCCESS", detail: "saved parse log" }],
      },
      attempts: [
        {
          id: "A1",
          status: "UNCONFIRMED",
          detail: "HTTP failure",
          startedAt: "2026-10-03T00:00:00Z",
          finishedAt: "2026-10-03T00:00:01Z",
          requestHash: "",
          idempotencyKey: "",
        },
      ],
      responses: {
        A1: {
          partnerCode: "P",
          httpStatus: 500,
          body: '{"errCode":"DB_ERROR","errMessage":"ship_no_later required"}',
          truncated: false,
          error: null,
          timestamp: "2026-10-03T00:00:01Z",
        },
      },
      requests: {},
    })),
  },
}))
it("shows saved original, XML and source logs in separate tabs", async () => {
  const user = userEvent.setup()
  render(<OrderTracePanel job={job} />)
  expect(await screen.findByText("saved inbound event")).toBeTruthy()
  expect(screen.getByText("saved original X12")).toBeTruthy()
  await user.click(screen.getByRole("tab", { name: "解析 XML" }))
  expect(await screen.findByText("<saved-xml />")).toBeTruthy()
  await user.click(screen.getAllByRole("tab").at(-1)!)
  expect(await screen.findByText("saved parse log")).toBeTruthy()
})

it("shows the stored HTTP status and response body for a failed push", async () => {
  const user = userEvent.setup()
  render(<OrderTracePanel job={job} />)
  await screen.findByText("saved inbound event")
  await user.click(screen.getByRole("tab", { name: "推送记录" }))
  expect(await screen.findByText(/HTTP 500/)).toBeTruthy()
  expect(screen.getByText(/ship_no_later required/)).toBeTruthy()
  expect(screen.getByRole("button", { name: "复制响应正文" })).toBeTruthy()
})
