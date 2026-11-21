import { beforeEach, it, expect, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { WorkflowPage } from "../src/pages/Workflow/WorkflowPage"
import type { WorkflowGraph } from "../src/services/workflows"
const { list, update, designGet, save, validate, publish, mappingGet } =
  vi.hoisted(() => ({
    list: vi.fn(),
    update: vi.fn(),
    designGet: vi.fn(),
    save: vi.fn(),
    validate: vi.fn(),
    publish: vi.fn(),
    mappingGet: vi.fn(),
  }))
vi.mock("../src/services/workflows", () => ({
  workflowsApi: { list, update855: update },
  workflowDesignApi: { get: designGet, save, validate, publish },
}))
vi.mock("../src/services/edi", () => ({
  partnersApi: {
    list: async () => [{ partnerCode: "P", partnerName: "Partner" }],
  },
  ordersApi: {},
}))
vi.mock("@xyflow/react", () => ({
  ReactFlow: ({
    nodes,
  }: {
    nodes: {
      id: string
      data: { port: string; label: string; choose: () => void }
    }[]
  }) => (
    <div>
      {nodes.map((node) => (
        <button key={node.id} onClick={node.data.choose}>
          {node.data.port} · {node.data.label}
        </button>
      ))}
    </div>
  ),
  applyNodeChanges: (_changes: unknown, nodes: unknown) => nodes,
  Background: () => null,
  Controls: () => null,
  Handle: () => null,
  Position: { Left: "left", Right: "right" },
  MarkerType: { ArrowClosed: "arrow" },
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
  As2Panel: () => <p>AS2端口</p>,
}))
vi.mock("../src/pages/Partners/X12Panel", () => ({
  X12Panel: () => <p>X12端口</p>,
}))
vi.mock("../src/pages/Workflow/MappingPanel", () => ({
  MappingPanel: ({ workflow }: { workflow: string }) => (
    <p>{workflow}草稿映射编辑器</p>
  ),
}))
vi.mock("../src/services/mapping", () => ({ mappingApi: { get: mappingGet } }))
const definitions = (installed: boolean) => [
  {
    code: "850",
    name: "850 订单接收",
    installed: true,
    enabled: true,
    revision: 1,
    nodes: ["AS2", "X12", "MAP", "REST"],
  },
  {
    code: "855",
    name: "855 订单确认",
    installed,
    enabled: true,
    revision: 1,
    nodes: ["WEBHOOK", "MAP", "X12", "AS2"],
  },
]
beforeEach(() => {
  vi.clearAllMocks()
  list.mockResolvedValue(definitions(true))
  update.mockResolvedValue({})
  designGet.mockResolvedValue(null)
  mappingGet.mockResolvedValue({ revision: 0, rules: [] })
  save.mockImplementation(
    async (
      _partner: string,
      code: string,
      revision: number,
      graph: WorkflowGraph
    ) => ({ code, revision: revision + 1, draft: graph, published: null })
  )
  validate.mockResolvedValue({ executable: true, detail: "校验通过" })
  publish.mockResolvedValue({
    code: "855",
    revision: 2,
    draft: { name: "855", documentType: "855", nodes: [], edges: [] },
    published: { name: "855", documentType: "855", nodes: [], edges: [] },
  })
})
it("opens webhook configuration and keeps855 records exclusively in the order module", async () => {
  const user = userEvent.setup()
  render(<WorkflowPage partner="P" initialWorkflow="855" />)
  expect(await screen.findByText("运行版本")).toBeTruthy()
  expect(
    screen.getByText("1", { selector: ".workflow-revisions dd" })
  ).toBeTruthy()
  expect(screen.queryByText("设计版本 0")).toBeNull()
  expect(
    await screen.findByRole("link", { name: "查看订单确认 →" })
  ).toHaveProperty("href", expect.stringContaining("#/confirmations?partner="))
  expect(screen.queryByText("855面板：records")).toBeNull()
  await user.click(
    await screen.findByRole("button", { name: "WEBHOOK · 接收订单确认" })
  )
  await screen.findByText("Webhook配置：855:WEBHOOK")
  expect(screen.queryByRole("tab", { name: "REST 节点配置" })).toBeNull()
})
it("edits nodes and saves an incomplete draft without publishing or enabling ports", async () => {
  const user = userEvent.setup()
  render(<WorkflowPage partner="P" initialWorkflow="855" />)
  await user.click(await screen.findByRole("button", { name: "编辑工作流" }))
  await user.click(screen.getByRole("button", { name: "添加 MAP" }))
  await user.clear(screen.getByLabelText("节点名称"))
  await user.type(screen.getByLabelText("节点名称"), "自定义映射")
  await user.click(screen.getByRole("button", { name: "保存草稿" }))
  await waitFor(() => expect(save).toHaveBeenCalled())
  const graph = save.mock.calls[0][3]
  expect(graph.nodes).toHaveLength(5)
  expect(graph.nodes[4].label).toBe("自定义映射")
  expect(publish).not.toHaveBeenCalled()
})
it("preserves local inputs on version conflicts and requires validation before publishing", async () => {
  const user = userEvent.setup()
  save.mockRejectedValueOnce(new Error("工作流已被修改"))
  render(<WorkflowPage partner="P" initialWorkflow="855" />)
  await user.click(await screen.findByRole("button", { name: "编辑工作流" }))
  await user.clear(screen.getByLabelText("工作流名称"))
  await user.type(screen.getByLabelText("工作流名称"), "伙伴订单确认")
  expect(
    (screen.getByRole("button", { name: "发布工作流" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  await user.click(screen.getByRole("button", { name: "保存草稿" }))
  await screen.findByText("工作流已被修改")
  expect((screen.getByLabelText("工作流名称") as HTMLInputElement).value).toBe(
    "伙伴订单确认"
  )
})
it("lets future invoice workflows assemble and save without pretending they can execute", async () => {
  const user = userEvent.setup()
  validate.mockResolvedValue({
    executable: false,
    detail: "该单据尚无执行适配器",
  })
  render(<WorkflowPage partner="P" initialWorkflow="810" />)
  await user.click(await screen.findByRole("button", { name: "添加 Webhook" }))
  await user.click(screen.getByRole("button", { name: "添加 X12" }))
  await user.click(screen.getByRole("button", { name: "校验链路" }))
  await screen.findByText("该单据尚无执行适配器")
  expect(
    (screen.getByRole("button", { name: "发布工作流" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  await user.click(screen.getByRole("button", { name: "保存草稿" }))
  await waitFor(() =>
    expect(save).toHaveBeenCalledWith(
      "P",
      "810",
      0,
      expect.objectContaining({ documentType: "810" })
    )
  )
})
it("pauses only855 with its current runtime revision", async () => {
  const user = userEvent.setup()
  render(<WorkflowPage partner="P" initialWorkflow="855" />)
  await user.click(await screen.findByRole("button", { name: "暂停工作流" }))
  await waitFor(() => expect(update).toHaveBeenCalledWith("P", false, 1))
})

const mapButtonDisabled = () =>
  (screen.getByRole("button", { name: "配置MAP端口" }) as HTMLButtonElement)
    .disabled
it("opens810 draft MAP after saving without requiring publication", async () => {
  const user = userEvent.setup()
  render(<WorkflowPage partner="P" initialWorkflow="810" />)
  await user.click(await screen.findByRole("button", { name: "添加 MAP" }))
  expect(mapButtonDisabled()).toBe(true)
  await user.click(screen.getByRole("button", { name: "保存草稿" }))
  await waitFor(() => expect(mapButtonDisabled()).toBe(false))
  await user.click(screen.getByRole("button", { name: "配置MAP端口" }))
  await screen.findByText("810草稿映射编辑器")
  expect(mappingGet).toHaveBeenCalledWith("P", "810")
  expect(publish).not.toHaveBeenCalled()
})
it("keeps810 MAP disabled for unsaved changes and multiple MAP nodes", async () => {
  const user = userEvent.setup()
  render(<WorkflowPage partner="P" initialWorkflow="810" />)
  await user.click(await screen.findByRole("button", { name: "添加 MAP" }))
  await user.click(screen.getByRole("button", { name: "保存草稿" }))
  await waitFor(() => expect(mapButtonDisabled()).toBe(false))
  await user.type(screen.getByLabelText("节点名称"), "修改")
  expect(mapButtonDisabled()).toBe(true)
  await user.click(screen.getByRole("button", { name: "添加 MAP" }))
  await user.click(screen.getByRole("button", { name: "保存草稿" }))
  await waitFor(() => expect(save).toHaveBeenCalledTimes(2))
  expect(mapButtonDisabled()).toBe(true)
  expect(mappingGet).not.toHaveBeenCalled()
})

vi.mock("../src/pages/Partners/Order855MappingPanel", () => ({
  Order855MappingPanel: () => <p>855MAP业务映射</p>,
}))
