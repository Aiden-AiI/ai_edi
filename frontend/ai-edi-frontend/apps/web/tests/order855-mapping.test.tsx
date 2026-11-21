import { beforeEach, it, expect, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { MappingPanel } from "../src/pages/Workflow/MappingPanel"
import type { MappingConfig } from "../src/types/mapping"
const { preview, save, source, target } = vi.hoisted(() => ({
  preview: vi.fn(),
  save: vi.fn(),
  source: vi.fn(),
  target: vi.fn(),
}))
vi.mock("../src/services/mapping", () => ({
  mappingApi: { preview, save, source, target },
}))
vi.mock("../src/services/edi", () => ({ ordersApi: {} }))
const initial: MappingConfig = {
  revision: 0,
  rules: [
    {
      scope: "ORDER",
      source: "confirmation/id",
      target: "BAK.BAK03",
      transform: "COPY",
      value: "",
      required: true,
    },
  ],
  sourceTemplate:
    "<Source><confirmation><id>PO-1</id><lines><sku>A</sku></lines></confirmation></Source>",
  sourceName: "confirmation.json",
  targetName: "855.x12",
  outputFormat: "X12",
  template: {
    BAK: { BAK01: "", BAK02: "", BAK03: "" },
    PO1Loop: [{ PO1: { PO107: "" } }],
  },
  detailPath: "PO1Loop",
  sourceLoop: "confirmation/lines",
}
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
it("uses the common visual mapper and saves edited855 rules in its workflow scope", async () => {
  save.mockImplementation(async (_partner, _workflow, draft) => ({
    ...draft,
    revision: 1,
  }))
  preview.mockResolvedValue({
    sourceXml: initial.sourceTemplate,
    targetXml: "<BAK/>",
    orders: [],
    outputFormat: "X12",
    output: "BAK*00*AC*PO-1~",
  })
  const onSaved = vi.fn()
  render(
    <MappingPanel
      partner="P"
      workflow="855"
      initial={initial}
      onSaved={onSaved}
    />
  )
  fireEvent.click(
    screen.getByRole("button", { name: "选择来源 confirmation/id" })
  )
  fireEvent.click(screen.getByRole("button", { name: "映射目标 BAK.BAK03" }))
  fireEvent.change(screen.getByLabelText("映射默认值"), {
    target: { value: "FALLBACK" },
  })
  fireEvent.click(screen.getByRole("button", { name: "测试转换" }))
  await screen.findByText("BAK*00*AC*PO-1~")
  expect(preview.mock.calls[0].slice(0, 2)).toEqual(["P", "855"])
  expect(save).not.toHaveBeenCalled()
  fireEvent.click(screen.getByRole("button", { name: "保存映射规则" }))
  await waitFor(() => expect(onSaved).toHaveBeenCalled())
  expect(save).toHaveBeenCalledWith(
    "P",
    "855",
    expect.objectContaining({
      rules: [
        expect.objectContaining({ target: "BAK.BAK03", value: "FALLBACK" }),
      ],
    })
  )
})
it("replaces left JSON and right X12 templates through the scoped format adapters", async () => {
  source.mockResolvedValue({
    sourceXml: "<Source><alternative><id>NEW</id></alternative></Source>",
  })
  target.mockResolvedValue({
    template: { BAK: { BAK01: "00", BAK02: "AC", BAK03: "" } },
    outputFormat: "X12",
  })
  render(
    <MappingPanel
      partner="P"
      workflow="855"
      initial={initial}
      onSaved={() => {}}
    />
  )
  fireEvent.change(screen.getByLabelText("上传来源模板"), {
    target: {
      files: [
        new File(['{"alternative":{"id":"NEW"}}'], "new.json", {
          type: "application/json",
        }),
      ],
    },
  })
  await screen.findByRole("button", { name: "选择来源 alternative/id" })
  fireEvent.change(screen.getByLabelText("上传目标模板"), {
    target: { files: [new File(["BAK*00*AC*~"], "new.x12")] },
  })
  await waitFor(() => expect(target).toHaveBeenCalled())
  await waitFor(() =>
    expect(screen.queryByRole("button", { name: "映射目标 PO107" })).toBeNull()
  )
  expect(source.mock.calls[0].slice(0, 2)).toEqual(["P", "855"])
  expect(target.mock.calls[0].slice(0, 2)).toEqual(["P", "855"])
  expect(save).not.toHaveBeenCalled()
})
