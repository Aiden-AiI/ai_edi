import { beforeEach, expect, it, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { GenericWorkflowDesigner } from "../src/pages/Workflow/GenericWorkflowDesigner"
import type { GenericDefinition } from "../src/services/genericWorkflows"
const { api } = vi.hoisted(() => ({
  api: {
    get: vi.fn(),
    template: vi.fn(),
    sample: vi.fn(),
    history: vi.fn(),
    save: vi.fn(),
    validate: vi.fn(),
    publish: vi.fn(),
    run: vi.fn(),
    artifact: vi.fn(),
    disable: vi.fn(),
    schema: vi.fn(),
    saveSchema: vi.fn(),
  },
}))
vi.mock("../src/services/genericWorkflows", () => ({
  genericWorkflowsApi: api,
}))
vi.mock("@xyflow/react", () => ({
  ReactFlow: ({
    nodes,
  }: {
    nodes: { id: string; data: { label: string; choose: () => void } }[]
  }) => (
    <div>
      {nodes.map((n) => (
        <button key={n.id} onClick={n.data.choose}>
          {n.data.label}
        </button>
      ))}
    </div>
  ),
  Background: () => null,
  Controls: () => null,
  Handle: () => null,
  Position: { Left: "left", Right: "right" },
  applyNodeChanges: (_: unknown, nodes: unknown) => nodes,
}))
const definition: GenericDefinition = {
  code: "generic-invoice",
  name: "Invoice",
  description: "test",
  direction: "OUTBOUND",
  partnerId: "P",
  transactionSet: "810",
  x12Version: "004010",
  usageIndicator: "T",
  nodes: [
    {
      id: "trigger",
      type: "WEBHOOK",
      name: "trigger",
      x: 0,
      y: 0,
      configuration: {},
    },
  ],
  edges: [],
}
beforeEach(() => {
  vi.clearAllMocks()
  api.get.mockResolvedValue(null)
  api.template.mockResolvedValue(definition)
  api.sample.mockResolvedValue({ invoiceNumber: "I1" })
  api.history.mockResolvedValue([])
})
it("saves validates publishes and runs the exact published revision with node evidence", async () => {
  const user = userEvent.setup()
  const draft = {
    revision: 1,
    status: "DRAFT",
    enabled: false,
    publishedRevision: 0,
    definition,
  }
  api.save.mockResolvedValue(draft)
  api.validate.mockResolvedValue({ ...draft, status: "VALIDATED" })
  api.publish.mockResolvedValue({
    ...draft,
    status: "PUBLISHED",
    enabled: true,
    publishedRevision: 1,
  })
  api.run.mockResolvedValue({
    executionId: "run-1",
    revision: 1,
    status: "UNCONFIRMED",
    nodes: {
      send: {
        nodeId: "send",
        type: "CONNECTOR",
        status: "UNCONFIRMED",
        attempt: 1,
        error: "Mock transport UNCONFIRMED",
      },
    },
    startedAt: "2026-10-10T00:00:00Z",
  })
  render(<GenericWorkflowDesigner partner="P" code="generic-invoice" />)
  await screen.findByText("保存草稿")
  await user.click(screen.getByText("保存草稿"))
  await waitFor(() =>
    expect(api.save).toHaveBeenCalledWith("P", "generic-invoice", 0, definition)
  )
  await user.click(screen.getByText("校验工作流"))
  await user.click(await screen.findByText("发布测试版本"))
  await waitFor(() =>
    expect(api.publish).toHaveBeenCalledWith("P", "generic-invoice", 1)
  )
  await user.click(screen.getByText("运行发布版本"))
  await screen.findByText("Mock transport UNCONFIRMED")
  expect(api.run).toHaveBeenCalledWith(
    "P",
    "generic-invoice",
    1,
    expect.any(String),
    { invoiceNumber: "I1" }
  )
})
it("preserves invalid configuration and prevents save until it is applied", async () => {
  const user = userEvent.setup()
  render(<GenericWorkflowDesigner partner="P" code="generic-invoice" />)
  await user.click(await screen.findByRole("button", { name: "trigger" }))
  const editor = screen.getByLabelText("节点配置 JSON")
  await user.clear(editor)
  await user.type(editor, "invalid-json")
  await user.click(screen.getByText("应用配置"))
  expect((editor as HTMLTextAreaElement).value).toBe("invalid-json")
  await user.click(screen.getByText("保存草稿"))
  await screen.findByText("请先应用节点配置")
  expect(api.save).not.toHaveBeenCalled()
})
it("reports disabled backend without pretending to run", async () => {
  api.get.mockRejectedValue(new Error("HTTP 404"))
  render(<GenericWorkflowDesigner partner="P" code="generic-invoice" />)
  await screen.findByText(/通用测试引擎默认关闭/)
  expect(api.run).not.toHaveBeenCalled()
})
