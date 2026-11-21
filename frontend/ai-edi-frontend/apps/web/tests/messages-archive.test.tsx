import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { MessagesPage } from "../src/pages/Messages/MessagesPage"
const { cursor } = vi.hoisted(() => ({ cursor: vi.fn() }))
vi.mock("../src/services/edi", () => ({
  partnersApi: {
    list: async () => [{ partnerCode: "P", partnerName: "本地验证伙伴" }],
  },
  as2Api: { eventsCursor: cursor },
}))
vi.mock("../src/services/monitoring", () => ({
  monitoringApi: { messages: async () => [] },
}))
const event = (id: string) => ({
  event: {
    id,
    partnerCode: "P",
    direction: "IN",
    messageId: "MSG-" + id,
    status: "RECEIVED",
    timestamp: "2026-06-15T00:00:00Z",
    detail: "本地验证",
    payloadHash: "hash",
    bytes: 1,
  },
  metadata: { docTypes: ["850"], orderNumbers: ["ORDER-" + id] },
})
beforeEach(() => {
  cursor
    .mockReset()
    .mockImplementation((_partner, params: URLSearchParams) =>
      Promise.resolve({
        items: [event(params.get("tier") === "HISTORY" ? "history" : "active")],
        hasMore: true,
        nextCursor: "next-position",
        since: new Date("2026-06-01T00:00:00").getTime(),
        until: new Date("2026-06-30T23:59:59.999").getTime(),
      })
    )
})
it("switches to independent history query and resets paging with server-provided dates", async () => {
  const user = userEvent.setup()
  render(<MessagesPage partner="P" />)
  await screen.findByRole("button", { name: "MSG-active" })
  await user.click(screen.getByRole("button", { name: "下一页" }))
  await screen.findByText("第 2 页")
  await user.click(screen.getByRole("combobox", { name: "记录范围" }))
  await user.click(await screen.findByRole("option", { name: "历史归档" }))
  await screen.findByRole("button", { name: "MSG-history" })
  expect(screen.getByText("第 1 页")).toBeTruthy()
  const query = cursor.mock.calls.at(-1)?.[1] as URLSearchParams
  expect(query.get("tier")).toBe("HISTORY")
  expect(query.get("cursor")).toBe("")
  expect(query.has("since")).toBe(false)
  expect((screen.getByLabelText("开始日期") as HTMLInputElement).value).toBe(
    "2026-06-01"
  )
  fireEvent.change(screen.getByLabelText("开始日期"), {
    target: { value: "2026-06-02" },
  })
  await waitFor(() =>
    expect(
      (cursor.mock.calls.at(-1)?.[1] as URLSearchParams).has("until")
    ).toBe(true)
  )
})
