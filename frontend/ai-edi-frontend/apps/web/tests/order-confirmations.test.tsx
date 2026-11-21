import { afterEach, it, expect, vi } from "vitest"
import { cleanup, render, screen } from "@testing-library/react"
import { OrderSyncPage } from "../src/pages/OrderSync/OrderSyncPage"
import { ConfirmationsPage } from "../src/pages/Confirmations/ConfirmationsPage"
import { navigation } from "../src/components/layout/AppShell"
vi.mock("../src/services/edi", () => ({
  partnersApi: {
    list: async () => [{ partnerCode: "P", partnerName: "伙伴" }],
  },
  ordersApi: {
    jobs: async () => ({ items: [], total: 0, counts: {} }),
    sources: async () => ({ items: [], total: 0 }),
    config: async () => null,
  },
  as2Api: {},
}))
vi.mock("../src/pages/Partners/Order855Panel", () => ({
  Order855Panel: ({
    code,
    standalone,
  }: {
    code: string
    standalone: boolean
  }) => (
    <p>
      {code || "全部伙伴"} 的确认记录 {standalone ? "独立页面" : "配置"}
    </p>
  ),
}))
afterEach(cleanup)
it("order sync retains order tabs without duplicate confirmation or shipment registers", async () => {
  render(<OrderSyncPage partner="P" view="orders" onView={() => {}} />)
  expect(await screen.findByRole("tab", { name: /订单列表/ })).toBeTruthy()
  expect(screen.queryByRole("tab", { name: /855/ })).toBeNull()
  expect(screen.queryByRole("tab", { name: /856/ })).toBeNull()
})
it("sidebar confirmation page defaults to all partners", async () => {
  render(<ConfirmationsPage partner="" />)
  expect(await screen.findByText("全部伙伴 的确认记录 独立页面")).toBeTruthy()
  expect(navigation.some(([path]) => path === "confirmations")).toBe(true)
  expect(screen.getByRole("heading", { name: "订单确认" })).toBeTruthy()
})
