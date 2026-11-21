import { afterEach, expect, it, vi } from "vitest"
import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import {
  FunctionalAckDetails,
  FunctionalAckLabel,
  useFunctionalAcks,
} from "../src/components/edi/FunctionalAck"
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})
function Receipt() {
  const acks = useFunctionalAcks(["EVENT1", "EVENT1"])
  return (
    <>
      <span>MDN已验证</span>
      <button onClick={acks.refresh}>刷新回执</button>
      <FunctionalAckDetails
        eventId="EVENT1"
        view={acks.data?.EVENT1}
        pending={acks.loading}
        error={acks.error}
      />
    </>
  )
}
it("shows late functional rejection separately from verified MDN and batches queries", async () => {
  const group = {
    partner: "TEST",
    functionalId: "SH",
    groupControl: "0008",
    usage: "T",
    status: "WAITING_997",
    detail: "Awaiting 997",
    dueAt: 123,
    updatedAt: 1,
  }
  const fetch = vi
    .fn()
    .mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          code: "0000",
          data: {
            EVENT1: { status: "WAITING_997", required: true, groups: [group] },
          },
        }),
        { headers: { "Content-Type": "application/json" } }
      )
    )
    .mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          code: "0000",
          data: {
            EVENT1: {
              status: "ACK_REJECTED",
              required: true,
              groups: [
                {
                  ...group,
                  status: "ACK_REJECTED",
                  detail: "AK9=R; source=ACK1",
                },
              ],
            },
          },
        }),
        { headers: { "Content-Type": "application/json" } }
      )
    )
  vi.stubGlobal("fetch", fetch)
  render(<Receipt />)
  await screen.findByText(/Awaiting 997/)
  expect(fetch).toHaveBeenCalledTimes(1)
  const url = new URL(fetch.mock.calls[0]![0], "http://localhost")
  expect(url.pathname).toBe("/api/admin/x12/acks")
  expect(url.searchParams.get("events")).toBe("EVENT1")
  fireEvent.click(screen.getByRole("button", { name: "刷新回执" }))
  await screen.findByText(/AK9=R; source=ACK1/)
  expect(screen.getByText("MDN已验证")).toBeTruthy()
  expect(screen.getAllByText(/997已拒绝/).length).toBeGreaterThan(0)
  expect(fetch.mock.calls.every((call) => !call[1]?.method)).toBe(true)
})
it("does not infer missing tracking or a disabled policy as an accepted ACK", () => {
  const { rerender } = render(
    <FunctionalAckLabel
      eventId="OLD"
      view={{ status: "NOT_TRACKED", required: false, groups: [] }}
    />
  )
  expect(screen.getByText(/未建立997跟踪/)).toBeTruthy()
  rerender(
    <FunctionalAckLabel
      eventId="OLD"
      view={{ status: "NOT_REQUIRED", required: false, groups: [] }}
    />
  )
  expect(screen.getByText(/发送时未要求997/)).toBeTruthy()
})
