import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { WebhookPortPanel } from "../src/pages/Workflow/WebhookPortPanel"
import type { WebhookConfig } from "../src/services/webhook"
const { get, save, writeText } = vi.hoisted(() => ({
  get: vi.fn(),
  save: vi.fn(),
  writeText: vi.fn(),
}))
vi.mock("../src/services/webhook", () => ({ webhookApi: { get, save } }))
const config: WebhookConfig = {
  nodeId: "entry-1",
  workflow: "856",
  enabled: true,
  autoSend: false,
  workflowEnabled: true,
  authenticationRequired: true,
  ipRestricted: false,
  allowedIps: [],
  tokenConfigured: true,
  publicBaseUrl: "https://edi.example.com",
  webhookPath: "/api/webhooks/partners/P/workflows/856/nodes/entry-1",
  legacyPath: "/api/webhooks/partners/P/order856",
  method: "POST",
  contentType: "application/json",
  authorizationHeader: "Authorization: Bearer <WEBHOOK_TOKEN>",
  maxBodyBytes: 262144,
}
beforeEach(() => {
  vi.clearAllMocks()
  get.mockResolvedValue(config)
  save.mockResolvedValue(config)
  Object.defineProperty(navigator, "clipboard", {
    configurable: true,
    value: { writeText },
  })
  writeText.mockResolvedValue(undefined)
})
it("generates a node-specific URL and POST/Bearer example without exposing stored credentials", async () => {
  render(
    <WebhookPortPanel
      partner="P"
      workflow="856"
      node="entry-1"
      onSaved={() => {}}
    />
  )
  await screen.findByText("内部系统调用方式")
  expect(get).toHaveBeenCalledWith("P", "856", "entry-1")
  fireEvent.click(screen.getByRole("button", { name: "复制URL" }))
  await waitFor(() =>
    expect(writeText).toHaveBeenCalledWith(
      "https://edi.example.com" + config.webhookPath
    )
  )
  fireEvent.click(screen.getByRole("button", { name: "复制调用示例" }))
  await waitFor(() =>
    expect(writeText).toHaveBeenLastCalledWith(
      expect.stringContaining("Authorization: Bearer <WEBHOOK_TOKEN>")
    )
  )
})
it("generates token in memory, persists switches/IP rules, and clears plaintext on save", async () => {
  const onSaved = vi.fn()
  render(
    <WebhookPortPanel
      partner="P"
      workflow="856"
      node="entry-1"
      onSaved={onSaved}
    />
  )
  await screen.findByText("内部系统调用方式")
  fireEvent.click(screen.getByRole("button", { name: "生成令牌" }))
  const tokenField = screen.getByLabelText(/Webhook令牌/) as HTMLInputElement
  const token = tokenField.value
  expect(token).toMatch(/^[a-f0-9]{64}$/)
  expect(save).not.toHaveBeenCalled()
  fireEvent.click(screen.getByLabelText("限制来源IP"))
  fireEvent.change(screen.getByRole("textbox", { name: /允许的IP/ }), {
    target: { value: "192.168.1.20\n192.168.2.0/24" },
  })
  fireEvent.click(screen.getByRole("button", { name: "保存Webhook配置" }))
  await waitFor(() =>
    expect(save).toHaveBeenCalledWith(
      "P",
      "856",
      "entry-1",
      expect.objectContaining({
        authenticationRequired: true,
        ipRestricted: true,
        allowedIps: ["192.168.1.20", "192.168.2.0/24"],
        webhookToken: token,
      })
    )
  )
  await waitFor(() => expect(tokenField.value).toBe(""))
  expect(onSaved).toHaveBeenCalled()
})
it("omits Authorization when authentication is turned off", async () => {
  render(
    <WebhookPortPanel
      partner="P"
      workflow="856"
      node="entry-1"
      onSaved={() => {}}
    />
  )
  await screen.findByText("内部系统调用方式")
  fireEvent.click(screen.getByLabelText(/请求必须携带Bearer令牌/))
  fireEvent.click(screen.getByRole("button", { name: "复制调用示例" }))
  await waitFor(() => expect(writeText).toHaveBeenCalled())
  expect(writeText.mock.calls[0]![0]).not.toContain("Authorization")
})
