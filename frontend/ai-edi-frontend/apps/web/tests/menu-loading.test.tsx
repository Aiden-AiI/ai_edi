import { afterEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen } from "@testing-library/react"
const preload = vi.hoisted(() => vi.fn())
vi.mock("../src/services/pageModules", () => ({ preloadPage: preload }))
import { AppShell } from "../src/components/layout/AppShell"
afterEach(() => preload.mockClear())
it("preloads code on menu intent without loading every page on startup", () => {
  render(
    <AppShell path="partners">
      <div>页面内容</div>
    </AppShell>
  )
  expect(preload).not.toHaveBeenCalled()
  const link = screen.getByRole("link", { name: "EDI 设置", exact: true })
  fireEvent.pointerEnter(link)
  expect(preload).toHaveBeenLastCalledWith("edi-settings")
  fireEvent.focus(screen.getByRole("link", { name: "订单同步", exact: true }))
  expect(preload).toHaveBeenLastCalledWith("order-sync")
  fireEvent.pointerDown(
    screen.getByRole("link", { name: "工作流", exact: true })
  )
  expect(preload).toHaveBeenLastCalledWith("flows")
})
