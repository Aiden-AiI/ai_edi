import { beforeEach, it, expect, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { Order855Panel } from "../src/pages/Partners/Order855Panel"
const { save, preview, send, get } = vi.hoisted(() => ({
  save: vi.fn(),
  preview: vi.fn(),
  send: vi.fn(),
  get: vi.fn(),
}))
vi.mock("../src/services/order855", () => ({
  order855Example: '{"OrderConfirmation":{"ConfirmationStatus":"AC"}}',
  order855Api: {
    config: async () => ({
      enabled: true,
      autoSend: false,
      tokenConfigured: true,
      webhookPath: "/api/webhooks/partners/P/order855",
    }),
    page: async () => ({
      items: [
        {
          id: "j",
          partnerCode: "P",
          orderId: "SO1",
          purchaseOrder: "PO1",
          status: "UNCONFIRMED",
          updatedAt: 1,
        },
      ],
      total: 1,
      page: 1,
      pageSize: 20,
    }),
    attempts: async () => [
      {
        id: "a",
        status: "UNCONFIRMED",
        detail: "timeout",
        reviewNote: "人工确认发送",
        startedAt: 1,
      },
    ],
    get,
    save,
    preview,
    send,
  },
}))
beforeEach(() => {
  vi.clearAllMocks()
  save.mockResolvedValue({
    enabled: true,
    autoSend: false,
    tokenConfigured: true,
    webhookPath: "/api/webhooks/partners/P/order855",
  })
  preview.mockResolvedValue({
    x12: "ST*855*1~BAK*00*AC*PO1~",
    profile: "WEBHOOK_855_V1",
  })
  get.mockResolvedValue({
    id: "j",
    partnerCode: "P",
    purchaseOrder: "PO1",
    orderId: "SO1",
    status: "UNCONFIRMED",
    detail: "timeout",
    json: "{}",
    x12: "ST*855*1~",
    updatedAt: 1,
  })
  send.mockResolvedValue({ id: "j", status: "QUEUED" })
})
it("saves webhook credentials and clears secret input after saving", async () => {
  const user = userEvent.setup()
  render(<Order855Panel code="P" />)
  const input = await screen.findByLabelText(/Webhook Bearer/)
  await user.type(input, "0123456789abcdef0123456789abcdef")
  await user.click(screen.getByRole("button", { name: "保存 855 配置" }))
  await waitFor(() =>
    expect(save).toHaveBeenCalledWith("P", {
      enabled: true,
      autoSend: false,
      webhookToken: "0123456789abcdef0123456789abcdef",
    })
  )
  expect((input as HTMLInputElement).value).toBe("")
})
it("preview generates no send action and retains JSON on errors", async () => {
  const user = userEvent.setup()
  render(<Order855Panel code="P" />)
  await screen.findByText("JSON → 855 业务段及完整 X12 预览")
  await user.click(screen.getByText("JSON → 855 业务段及完整 X12 预览"))
  await user.click(screen.getByRole("button", { name: "载入提供的样例" }))
  await user.click(screen.getByRole("button", { name: "校验并预览" }))
  await waitFor(() => expect(preview).toHaveBeenCalledTimes(1))
  expect(send).not.toHaveBeenCalled()
  preview.mockRejectedValueOnce(new Error("金额不一致"))
  await user.click(screen.getByRole("button", { name: "校验并预览" }))
  await screen.findByText("金额不一致")
  expect(
    (screen.getByLabelText("OrderConfirmation JSON") as HTMLTextAreaElement)
      .value
  ).toContain("OrderConfirmation")
})
it("uncertain delivery requires confirmation and review note", async () => {
  const user = userEvent.setup()
  render(<Order855Panel code="P" />)
  await user.click(await screen.findByRole("button", { name: "查看确认" }))
  const button = await screen.findByRole("button", { name: "确认发送 855" })
  expect((button as HTMLButtonElement).disabled).toBe(true)
  await user.click(screen.getByRole("checkbox", { name: /我已核对/ }))
  expect((button as HTMLButtonElement).disabled).toBe(true)
  await user.type(
    screen.getByLabelText("对方未收到855的核对说明"),
    "买方已确认未收到"
  )
  expect((button as HTMLButtonElement).disabled).toBe(false)
  await user.click(button)
  await waitFor(() =>
    expect(send).toHaveBeenCalledWith("P", "j", "买方已确认未收到")
  )
})
