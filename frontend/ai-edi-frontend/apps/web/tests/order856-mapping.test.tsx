import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { MappingPanel } from "../src/pages/Workflow/MappingPanel"
import {
  buildRule,
  flattenTree,
  sourceTree,
  targetTree,
} from "../src/pages/Workflow/mappingTree"
import type { MappingConfig } from "../src/types/mapping"
const { save, preview } = vi.hoisted(() => ({
  save: vi.fn(),
  preview: vi.fn(),
}))
vi.mock("../src/services/mapping", () => ({ mappingApi: { save, preview } }))
vi.mock("../src/services/edi", () => ({ ordersApi: {} }))
const config: MappingConfig = {
  revision: 0,
  sourceName: "ASN.json",
  targetName: "856-SOPI.json",
  outputFormat: "JSON",
  sourceTemplate:
    "<Source><ASN><AsnNumber>ASN1</AsnNumber><Packages><Tracking><ShipVia>USPS</ShipVia></Tracking><Items><ACESPartName>PART1</ACESPartName></Items></Packages></ASN></Source>",
  template: {
    BSN: { BSN02: "" },
    PackageLoop: [{ TD5: { TD505: "" }, ItemLoop: [{ LIN: { LIN03: "" } }] }],
  },
  loops: [
    {
      id: "PACKAGE",
      parent: null,
      source: "ASN/Packages",
      target: "PackageLoop",
    },
    { id: "ITEM", parent: "PACKAGE", source: "Items", target: "ItemLoop" },
  ],
  rules: [
    {
      scope: "ITEM",
      source: "ACESPartName",
      target: "LIN.LIN03",
      transform: "COPY",
      value: "",
      required: true,
    },
  ],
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
it("identifies nested item fields separately from package and root scopes", () => {
  const source = flattenTree(
      sourceTree(config.sourceTemplate!, undefined, config.loops)
    ),
    target = flattenTree(targetTree(config.template, undefined, config.loops))
  const item = source.find(
    (n) => n.scope === "ITEM" && n.path === "ACESPartName"
  )!
  const sku = target.find((n) => n.scope === "ITEM" && n.path === "LIN.LIN03")!
  expect(buildRule(item, sku)).toMatchObject({
    scope: "ITEM",
    source: "ACESPartName",
    target: "LIN.LIN03",
    sourceScope: "LOOP",
  })
  expect(source.find((n) => n.path === "Tracking/ShipVia")?.scope).toBe(
    "PACKAGE"
  )
  const root = source.find((n) => n.path === "ASN/AsnNumber")!
  expect(buildRule(root, sku)).toMatchObject({
    sourceScope: "ROOT",
    source: "ASN/AsnNumber",
  })
})
it("edits856 nested mapping and persists loops in the856 workflow", async () => {
  save.mockImplementation(async (_p, _w, draft) => ({ ...draft, revision: 1 }))
  preview.mockResolvedValue({
    sourceXml: config.sourceTemplate,
    targetXml: "<Orders/>",
    orders: [],
    outputFormat: "X12",
    output: "HL*4*3*I~LIN*1*VP*PART1~",
  })
  render(
    <MappingPanel
      partner="P"
      workflow="856"
      initial={config}
      onSaved={() => {}}
    />
  )
  fireEvent.click(screen.getByRole("button", { name: "映射目标 LIN.LIN03" }))
  fireEvent.change(screen.getByLabelText("映射默认值"), {
    target: { value: "DEFAULT-PART" },
  })
  fireEvent.click(screen.getByRole("button", { name: "测试转换" }))
  await screen.findByText("HL*4*3*I~LIN*1*VP*PART1~")
  fireEvent.click(screen.getByRole("button", { name: "保存映射规则" }))
  await waitFor(() =>
    expect(save).toHaveBeenCalledWith(
      "P",
      "856",
      expect.objectContaining({
        loops: config.loops,
        rules: [
          expect.objectContaining({ scope: "ITEM", value: "DEFAULT-PART" }),
        ],
      })
    )
  )
})
