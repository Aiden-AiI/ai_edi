import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { PartnerConfigurationTabs } from "../src/pages/Partners/PartnerConfiguration"
import { WorkflowNodeConfigurationDialog } from "../src/pages/Workflow/WorkflowNodeConfiguration"
vi.mock("../src/services/mapping", () => ({
  mappingApi: { get: async () => ({ revision: 0, rules: [] }) },
}))
const mocks = vi.hoisted(() => ({
  workflow: vi.fn(),
  httpNode: vi.fn(),
  saveHttpNode: vi.fn(),
  list: vi.fn(),
  save: vi.fn(),
}))
vi.mock("../src/services/workflows", () => ({
  workflowsApi: {
    list: async () => {
      const data = await mocks.workflow()
      return Array.isArray(data)
        ? data
        : [{ code: "850", installed: true, ...data }]
    },
  },
}))
vi.mock("../src/services/edi", () => ({
  ordersApi: {
    workflow: mocks.workflow,
    httpNode: mocks.httpNode,
    saveHttpNode: mocks.saveHttpNode,
  },
  httpPresetsApi: { list: mocks.list, save: mocks.save },
}))
vi.mock("../src/pages/Workflow/WebhookPortPanel", () => ({
  WebhookPortPanel: ({
    workflow,
    node,
  }: {
    workflow: string
    node: string
  }) => (
    <p>
      Webhook配置：{workflow}:{node}
    </p>
  ),
}))
vi.mock("../src/pages/Partners/As2Panel", () => ({
  As2Panel: () => <p>AS2配置</p>,
}))
vi.mock("../src/pages/Partners/X12Panel", () => ({
  X12Panel: () => <p>X12配置</p>,
}))
vi.mock("../src/pages/Workflow/MappingPanel", () => ({
  MappingPanel: ({ workflow }: { workflow?: string }) => (
    <p>MAP配置：{workflow}</p>
  ),
}))
const config = {
  enabled: true,
  autoPush: false,
  url: "https://example.com/old",
  method: "POST",
  bodyMode: "OBJECT",
  authType: "HEADER",
  authHeader: "token",
  username: "",
  secretConfigured: true,
  headers: {},
  timeoutMs: 60000,
  successMode: "JSON_FIELDS",
  legacy: false,
}
const batch = {
  id: "batch-order",
  name: "批量订单同步",
  url: "https://example.com/batch",
  method: "POST",
  bodyMode: "ARRAY",
  authType: "HEADER",
  authHeader: "token",
  timeoutMs: 60000,
  successMode: "JSON_FIELDS",
  builtin: true,
}
beforeEach(() => {
  vi.clearAllMocks()
  mocks.workflow.mockResolvedValue({ nodes: ["AS2", "REST"] })
  mocks.httpNode.mockResolvedValue(config)
  mocks.list.mockResolvedValue([batch])
  mocks.save.mockResolvedValue({ ...batch, id: "custom", builtin: false })
  mocks.saveHttpNode.mockResolvedValue(config)
})
it("shows only shared communication ports alongside the partner profile", async () => {
  render(
    <PartnerConfigurationTabs
      code="P"
      profile={<p>基本档案</p>}
      onSaved={() => {}}
    />
  )
  await screen.findByRole("tab", { name: "AS2 通信联调" })
  expect(screen.queryByRole("tab", { name: "X12 端口配置" })).toBeNull()
  expect(screen.queryByRole("tab", { name: "MAP 映射配置" })).toBeNull()
  expect(mocks.httpNode).not.toHaveBeenCalled()
  expect(screen.getByText("基本档案")).toBeTruthy()
})
it("opens the workflow dialog directly on REST and applies shortcuts without saving", async () => {
  render(
    <WorkflowNodeConfigurationDialog
      code="P"
      workflow="850"
      node="REST"
      onClose={() => {}}
      onSaved={() => {}}
    />
  )
  await screen.findByRole("button", { name: "保存 REST 配置" })
  expect(
    screen.getByRole("heading", { name: "850工作流 · REST端口" })
  ).toBeTruthy()
  await waitFor(() =>
    expect(
      screen.getByRole("option", { name: "批量订单同步（内置）" })
    ).toBeTruthy()
  )
  fireEvent.change(screen.getByLabelText("接口快捷选项"), {
    target: { value: "batch-order" },
  })
  expect(
    (screen.getByLabelText("接口完整 URL") as HTMLInputElement).value
  ).toBe(batch.url)
  expect(
    new FormData(
      screen.getByRole("button", { name: "保存 REST 配置" }).closest("form")!
    ).get("bodyMode")
  ).toBe("ARRAY")
  expect(mocks.saveHttpNode).not.toHaveBeenCalled()
  fireEvent.submit(
    screen.getByRole("button", { name: "保存 REST 配置" }).closest("form")!
  )
  await waitFor(() =>
    expect(mocks.saveHttpNode).toHaveBeenCalledWith(
      "P",
      expect.objectContaining({
        url: batch.url,
        bodyMode: "ARRAY",
        autoPush: false,
      })
    )
  )
})
it("saves live URL and protocol values as a reusable preset without secrets or switches", async () => {
  render(
    <WorkflowNodeConfigurationDialog
      code="P"
      workflow="850"
      node="REST"
      onClose={() => {}}
      onSaved={() => {}}
    />
  )
  await screen.findByRole("button", { name: "保存 REST 配置" })
  fireEvent.change(screen.getByLabelText("接口完整 URL"), {
    target: { value: "https://example.com/new" },
  })
  fireEvent.change(screen.getByLabelText("凭证"), {
    target: { value: "private-secret" },
  })
  fireEvent.change(screen.getByLabelText("常用接口名称"), {
    target: { value: "OMS常用" },
  })
  fireEvent.click(screen.getByRole("button", { name: "保存为快捷选项" }))
  await waitFor(() => expect(mocks.save).toHaveBeenCalled())
  const saved = mocks.save.mock.calls[0][0]
  expect(saved.url).toBe("https://example.com/new")
  expect(saved.authType).toBe("HEADER")
  expect(saved).not.toHaveProperty("secret")
  expect(saved).not.toHaveProperty("enabled")
  expect(saved).not.toHaveProperty("autoPush")
  expect(mocks.saveHttpNode).not.toHaveBeenCalled()
})

it("hides webhook until an installed workflow uses it", async () => {
  mocks.workflow.mockResolvedValue([
    { code: "850", installed: true, nodes: ["AS2", "X12", "MAP", "REST"] },
    { code: "855", installed: false, nodes: ["WEBHOOK", "MAP", "X12", "AS2"] },
  ])
  render(
    <PartnerConfigurationTabs
      code="P"
      initialNode="WEBHOOK"
      profile={<p>基本档案</p>}
      onSaved={() => {}}
    />
  )
  await screen.findByRole("tab", { name: "X12 端口配置" })
  expect(screen.queryByRole("tab", { name: "Webhook 端口配置" })).toBeNull()
  expect(screen.queryByText("Webhook配置：855:WEBHOOK")).toBeNull()
})
it("opens installed855 directly on webhook and scopes ports to that workflow", async () => {
  mocks.workflow.mockResolvedValue([
    { code: "850", installed: true, nodes: ["AS2", "X12", "MAP", "REST"] },
    { code: "855", installed: true, nodes: ["WEBHOOK", "MAP", "X12", "AS2"] },
  ])
  render(
    <WorkflowNodeConfigurationDialog
      code="P"
      workflow="855"
      node="WEBHOOK"
      onClose={() => {}}
      onSaved={() => {}}
    />
  )
  await screen.findByText("Webhook配置：855:WEBHOOK")
  expect(screen.queryByRole("tab", { name: "REST 节点配置" })).toBeNull()
  expect(screen.queryByRole("tab", { name: "MAP 映射配置" })).toBeNull()
})

it("keeps855 business mapping out of the shared X12 configuration", async () => {
  mocks.workflow.mockResolvedValue([
    { code: "855", installed: true, nodes: ["WEBHOOK", "MAP", "X12", "AS2"] },
  ])
  const view = render(
    <PartnerConfigurationTabs
      code="P"
      initialNode="X12"
      profile={<p>基本档案</p>}
      onSaved={() => {}}
    />
  )
  await screen.findByText("X12配置")
  expect(screen.queryByRole("tab", { name: "MAP 映射配置" })).toBeNull()
  expect(screen.queryByText("855配置：conversion")).toBeNull()
  expect(screen.queryByText("MAP配置：855")).toBeNull()
  view.unmount()
  render(
    <WorkflowNodeConfigurationDialog
      code="P"
      workflow="855"
      node="MAP"
      onClose={() => {}}
      onSaved={() => {}}
    />
  )
  await screen.findByText("MAP配置：855")
})
