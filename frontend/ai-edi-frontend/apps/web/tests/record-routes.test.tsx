import { afterEach, expect, it } from "vitest"
import { cleanup, render, screen, waitFor } from "@testing-library/react"
import { useRoute } from "../src/hooks/useRoute"
function Route() {
  const route = useRoute()
  return (
    <p>
      {route.path}|{route.partner}|{route.purchaseOrder}
    </p>
  )
}
afterEach(() => {
  cleanup()
  window.location.hash = ""
  localStorage.clear()
})
it.each(["confirmations", "shipments"])(
  "legacy %s tab redirects and preserves filters",
  async (view) => {
    window.location.hash = `#/order-sync?partner=OTHER&view=${view}&purchaseOrder=PO1`
    render(<Route />)
    expect(screen.getByText(`${view}|OTHER|PO1`)).toBeTruthy()
    await waitFor(() =>
      expect(window.location.hash).toBe(
        `#/${view}?partner=OTHER&purchaseOrder=PO1`
      )
    )
  }
)
it("independent records default to all partners despite partner memory", () => {
  localStorage.setItem("edi.selected-partner", "OTHER")
  window.location.hash = "#/confirmations"
  render(<Route />)
  expect(screen.getByText("confirmations||")).toBeTruthy()
})
