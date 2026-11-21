import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { MappingPanel } from "../src/pages/Workflow/MappingPanel"
import type { MappingConfig } from "../src/types/mapping"
const { source, preview, save } = vi.hoisted(() => ({
  source: vi.fn(),
  preview: vi.fn(),
  save: vi.fn(),
}))
vi.mock("../src/services/mapping", () => ({
  mappingApi: { source, preview, save },
}))
vi.mock("../src/services/edi", () => ({
  ordersApi: { mappingAiStatus: async () => ({ configured: false }) },
}))
const xml =
  "<Transactions><Transaction><PO1Loop><PO1><PO102>2</PO102></PO1></PO1Loop></Transaction></Transactions>"
beforeEach(() => {
  vi.clearAllMocks()
  vi.stubGlobal(
    "ResizeObserver",
    class {
      observe() {}
      disconnect() {}
    }
  )
})
it("uploads both850 templates, saves field connections and restores the saved editor", async () => {
  const initial: MappingConfig = { revision: 0, rules: [] }
  let saved: MappingConfig = initial
  source.mockResolvedValue({ sourceXml: xml })
  preview.mockResolvedValue({
    sourceXml: xml,
    targetXml: "<order/>",
    orders: [],
    outputFormat: "JSON",
    output: '{"order":{"items":[{"qty":2}]}}',
  })
  save.mockImplementation(async (_partner, _workflow, config) => {
    saved = JSON.parse(JSON.stringify({ ...config, revision: 1 }))
    return saved
  })
  const view = render(
    <MappingPanel
      partner="P"
      workflow="850"
      initial={initial}
      onSaved={() => {}}
    />
  )
  fireEvent.change(screen.getByLabelText("上传来源模板"), {
    target: { files: [new File(["ST*850*1~"], "partner850.x12")] },
  })
  await screen.findByRole("button", { name: "选择来源 PO1/PO102" })
  expect(source.mock.calls[0].slice(0, 2)).toEqual(["P", "850"])
  const target = new File(['{"order":{"items":[{"qty":0}]}}'], "oms.json")
  Object.defineProperty(target, "text", {
    value: async () => '{"order":{"items":[{"qty":0}]}}',
  })
  fireEvent.change(screen.getByLabelText("上传目标模板"), {
    target: { files: [target] },
  })
  await screen.findByRole("button", { name: "映射目标 qty" })
  fireEvent.click(screen.getByRole("button", { name: "选择来源 PO1/PO102" }))
  fireEvent.click(screen.getByRole("button", { name: "映射目标 qty" }))
  fireEvent.click(screen.getByRole("button", { name: "测试转换" }))
  await waitFor(() => expect(preview).toHaveBeenCalled())
  expect(preview.mock.calls[0].slice(0, 2)).toEqual(["P", "850"])
  fireEvent.click(screen.getByRole("button", { name: "保存映射规则" }))
  await waitFor(() => expect(saved.revision).toBe(1))
  expect(saved).toMatchObject({
    sourceTemplate: xml,
    sourceName: "partner850.x12",
    targetName: "oms.json",
    detailPath: "order.items",
    rules: [
      expect.objectContaining({
        source: "PO1/PO102",
        target: "qty",
        scope: "DETAIL",
      }),
    ],
  })
  view.unmount()
  render(
    <MappingPanel
      partner="P"
      workflow="850"
      initial={saved}
      onSaved={() => {}}
    />
  )
  expect(screen.getAllByText("partner850.x12")[0]).toBeTruthy()
  expect(screen.getAllByText("oms.json")[0]).toBeTruthy()
  expect(
    screen.getByRole("button", { name: "选择来源 PO1/PO102" })
  ).toBeTruthy()
  expect(
    screen.getByRole("button", { name: "映射目标 qty" }).textContent
  ).toContain("PO1/PO102")
})
