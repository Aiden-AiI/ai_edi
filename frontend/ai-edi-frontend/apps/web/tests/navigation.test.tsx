import { it, expect, vi } from "vitest"
import { render, screen, fireEvent } from "@testing-library/react"
import { App } from "../src/App"
vi.mock("../src/pages/Partners/PartnersPage", () => ({
  PartnersPage: () => <div>伙伴页面</div>,
}))
it("opens navigation idempotently and closes with explicit action or Escape", async () => {
  render(<App />)
  // 管理台启动时先做一次异步登录态检查，需等待外壳渲染完成
  const open = await screen.findByRole("button", { name: "切换导航" })
  fireEvent.click(open)
  fireEvent.click(open)
  expect(document.querySelector(".sidebar")?.classList.contains("open")).toBe(
    true
  )
  fireEvent.click(screen.getByRole("button", { name: "关闭导航", exact: true }))
  expect(document.querySelector(".sidebar")?.classList.contains("open")).toBe(
    false
  )
  fireEvent.click(open)
  fireEvent.keyDown(window, { key: "Escape" })
  expect(document.querySelector(".sidebar")?.classList.contains("open")).toBe(
    false
  )
})
it("shows settings sections as sidebar sub-items and marks the open one", async () => {
  location.hash = "#/ai-settings?tab=providers"
  render(<App />)
  const sub = await screen.findByLabelText("AI 配置子菜单")
  const links = Array.from(sub.querySelectorAll("a")).map((a) => a.textContent)
  expect(links).toEqual([
    "模型与角色",
    "Agent 运行",
    "MCP 工具",
    "日志连接",
    "自动分析",
  ])
  expect(
    screen
      .getByRole("link", { name: "模型与角色" })
      .getAttribute("aria-current")
  ).toBe("page")
  expect(screen.queryByLabelText("EDI 设置子菜单")).toBeNull()
  location.hash = ""
})
