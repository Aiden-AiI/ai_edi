import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import { InventoryMappingPanel } from "../src/pages/Workflow/InventoryMappingPanel"
import { inventorySourceColumns } from "../src/pages/Workflow/InventoryVisualMappingEditor"
const { config, save } = vi.hoisted(() => ({ config: vi.fn(), save: vi.fn() }))
vi.mock("../src/services/inventory846", () => ({
  inventoryApi: { config, save },
}))
const initial = {
  installed: true,
  enabled: true,
  revision: 7,
  webhookEnabled: false,
  autoSend: false,
  profile: {
    sku: "sku",
    description: "description",
    quantity: "stock_qty",
    price: "price",
    retailPrice: "Retail Price",
    vendor: "VENDOR",
    warehouses: { Atlanta: "ATL" },
  },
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
  config.mockResolvedValue(structuredClone(initial))
  save.mockImplementation(async (_partner, value) => ({
    ...value,
    revision: 8,
  }))
})
it("shows real source and target fields with copy, constant and warehouse conditions", async () => {
  render(<InventoryMappingPanel partner="P" port="MAP" onSaved={() => {}} />)
  await screen.findByLabelText("846来源字段树")
  expect(screen.getByLabelText("846目标字段树")).toBeTruthy()
  expect(screen.getByLabelText("846字段映射连线")).toBeTruthy()
  expect(screen.getByText("stock_qty → QTY.QTY02 · COPY")).toBeTruthy()
  expect(screen.getByText(/列值=1 → REF\*WS\*ATL；0不输出/)).toBeTruthy()
  expect(screen.getByText(/LIN.LIN09 ← 固定值 VENDOR/)).toBeTruthy()
  expect(save).not.toHaveBeenCalled()
})
it("updates the actual profile through a field connection and preserves revision and send flags", async () => {
  render(<InventoryMappingPanel partner="P" port="MAP" onSaved={() => {}} />)
  fireEvent.click(
    await screen.findByRole("button", { name: "选择846来源 price" })
  )
  fireEvent.click(
    screen.getByRole("button", { name: "映射846目标 库存数量 · QTY01=33" })
  )
  expect(screen.getByText("price → QTY.QTY02 · COPY")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "保存846映射" }))
  await waitFor(() =>
    expect(save).toHaveBeenCalledWith("P", {
      ...initial,
      profile: { ...initial.profile, quantity: "price" },
    })
  )
})
it("preserves warehouse edits when another field is connected and displays them immediately", async () => {
  render(<InventoryMappingPanel partner="P" port="MAP" onSaved={() => {}} />)
  await screen.findByLabelText("846来源字段树")
  fireEvent.change(
    screen.getByRole("textbox", {
      name: "仓库可用标志映射（CSV列名 → REF*WS仓库代码）",
    }),
    { target: { value: '{"California":"CA"}' } }
  )
  expect(screen.getByText(/列值=1 → REF\*WS\*CA；0不输出/)).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "选择846来源 price" }))
  fireEvent.click(
    screen.getByRole("button", { name: "映射846目标 库存数量 · QTY01=33" })
  )
  fireEvent.click(screen.getByRole("button", { name: "保存846映射" }))
  await waitFor(() =>
    expect(save.mock.calls[0][1].profile.warehouses).toEqual({
      California: "CA",
    })
  )
})
it("retains edits when saving fails and keeps CSV configuration separate", async () => {
  save.mockRejectedValue(new Error("版本冲突"))
  const view = render(
    <InventoryMappingPanel partner="P" port="MAP" onSaved={() => {}} />
  )
  fireEvent.click(
    await screen.findByRole("button", { name: "选择846来源 price" })
  )
  fireEvent.click(
    screen.getByRole("button", { name: "映射846目标 库存数量 · QTY01=33" })
  )
  fireEvent.click(screen.getByRole("button", { name: "保存846映射" }))
  await screen.findByText("版本冲突")
  expect(screen.getByText("price → QTY.QTY02 · COPY")).toBeTruthy()
  view.unmount()
  render(<InventoryMappingPanel partner="P" port="CSV" onSaved={() => {}} />)
  await screen.findByText("CSV → XML")
  expect(screen.queryByLabelText("846可视化字段映射")).toBeNull()
})
it("parses original column names and rejects invalid or unsafe templates", () => {
  expect(
    inventorySourceColumns(
      '<Items xmlns:flatfile="http://arc.cdata.com/ns/flatfileconnector"><data><Retail_Price flatfile:column="Retail Price">12</Retail_Price></data></Items>'
    )
  ).toEqual([{ name: "Retail Price", value: "12" }])
  for (const text of [
    "<!DOCTYPE Items><Items/>",
    "<Wrong/>",
    "<Items><data><a/><a/></data></Items>",
    "<Items><data><a><b/></a></data></Items>",
  ])
    expect(() => inventorySourceColumns(text)).toThrow()
})
