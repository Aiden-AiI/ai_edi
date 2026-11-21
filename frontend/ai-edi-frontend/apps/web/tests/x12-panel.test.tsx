import { it, expect, vi } from "vitest"
import { render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { X12Panel } from "../src/pages/Partners/X12Panel"
import type { X12Configuration } from "../src/types/edi"
vi.mock("../src/pages/Partners/Order855Panel", () => ({
  Order855Panel: () => null,
}))
const { save } = vi.hoisted(() => ({
  save: vi.fn(async (_c: string, v: X12Configuration) => v),
}))
vi.mock("../src/services/edi", () => ({
  partnersApi: {
    get: async () => ({
      partnerCode: "P",
      partnerName: "Partner",
      x12Version: "00401",
      gsVersion: "004010",
      usageIndicator: "T",
      elementSeparator: "*",
      segmentTerminator: "~",
      componentSeparator: ">",
    }),
    certificates: async () => [],
    rules: async () => [],
  },
  x12Api: {
    config: async () => ({
      autoReply997: false,
      require997: false,
      ackTimeoutMinutes: 1440,
    }),
    records: async () => [],
    save,
  },
}))
it("saves independent ACK switches without changing the other", async () => {
  const user = userEvent.setup()
  render(<X12Panel code="P" />)
  const box = await screen.findByRole("checkbox", { name: /自动回复/ })
  await user.click(box)
  await user.click(screen.getByRole("button", { name: "保存 X12 配置" }))
  expect(save).toHaveBeenCalledWith("P", {
    autoReply997: true,
    require997: false,
    ackTimeoutMinutes: 1440,
  })
})
