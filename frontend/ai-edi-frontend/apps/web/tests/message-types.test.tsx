import { it, expect, vi, beforeEach } from "vitest"
import { render, screen } from "@testing-library/react"
import { DatabaseTransactionType, EventTransactionType } from "../src/pages/Messages/TransactionTypeCell"
const mockRun = vi.hoisted(() => vi.fn())
const mockDetail = vi.hoisted(() => vi.fn())
vi.mock("../src/services/edi", () => ({ ordersApi: { run: mockRun } }))
vi.mock("../src/services/monitoring", () => ({ monitoringApi: { detail: mockDetail } }))
beforeEach(() => mockRun.mockReset())
it("shows all actual ST01 types from the source log", async () => {
  mockRun.mockResolvedValue({
    steps: [{ detail: "ST01=850,860，未进入混合报文处理" }],
  })
  render(
    <EventTransactionType
      partner="P"
      sourceId={"a".repeat(64)}
      direction="IN"
    />
  )
  expect(await screen.findByText("850")).toBeTruthy()
  expect(await screen.findByText("860")).toBeTruthy()
})
it("does not guess outbound type from MDN success", async () => {
  render(
    <EventTransactionType
      partner="P"
      sourceId={"b".repeat(64)}
      direction="OUT"
    />
  )
  expect(await screen.findByText("未识别")).toBeTruthy()
  expect(mockRun).not.toHaveBeenCalled()
})
it("reuses successful historical message types instead of refetching every row", async () => {
  mockDetail.mockResolvedValue({ interchanges: [{ docType: "855" }] })
  const first = render(<DatabaseTransactionType messageNo="M / cache-test" />)
  expect(await screen.findByText("855")).toBeTruthy()
  first.unmount()
  render(<DatabaseTransactionType messageNo="M / cache-test" />)
  expect(await screen.findByText("855")).toBeTruthy()
  expect(mockDetail).toHaveBeenCalledTimes(1)
})
