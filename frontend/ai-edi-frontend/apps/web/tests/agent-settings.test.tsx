import { beforeEach, expect, it, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { AgentSettingsPanel, ExternalMcpPanel } from "../src/pages/AI/AgentSettingsPanel"
const fetchMock = vi.fn()
beforeEach(() => {
  vi.stubGlobal("fetch", fetchMock)
  let settings = {
    revision: 0,
    maxIterations: 8,
    maxToolCalls: 8,
    timeoutMs: 180000,
  }
  let intentSettings = { revision: 0, mode: "OFF", timeoutMs: 10000 }
  const servers: Record<string, unknown>[] = []
  fetchMock.mockReset()
  fetchMock.mockImplementation(async (url: string, options?: RequestInit) => {
    let data: unknown = []
    if (url.endsWith("/agent/settings")) {
      if (options?.method === "PUT")
        settings = {
          ...JSON.parse(options.body as string),
          revision: settings.revision + 1,
        }
      data = settings
    } else if (url.endsWith("/agent/intent/settings")) {
      if (options?.method === "PUT")
        intentSettings = {
          ...JSON.parse(options.body as string),
          revision: intentSettings.revision + 1,
        }
      data = intentSettings
    } else if (url.endsWith("/mcp/servers")) {
      if (options?.method === "PUT") {
        const body = JSON.parse(options.body as string)
        const value = {
          ...body,
          revision: body.revision + 1,
          secretConfigured: true,
        }
        delete value.secret
        servers.splice(0, servers.length, value)
        data = value
      } else data = servers
    } else if (url.endsWith("/discover"))
      data = {
        serverId: "test",
        discoveredAt: "2026-10-06",
        tools: [
          {
            name: "web_search",
            description: "查询网页",
            inputSchema: { type: "object" },
            readOnly: true,
            allowed: false,
          },
          {
            name: "delete_page",
            description: "删除网页",
            inputSchema: { type: "object" },
            readOnly: false,
            allowed: false,
          },
        ],
      }
    else if (url.endsWith("/tools"))
      data = { serverId: "test", discoveredAt: "", tools: [] }
    return new Response(JSON.stringify({ code: "0000", data }), {
      headers: { "Content-Type": "application/json" },
    })
  })
})
it("saves loop budgets in seconds without changing them before confirmation", async () => {
  const user = userEvent.setup()
  render(<AgentSettingsPanel />)
  const input = await screen.findByRole("spinbutton", { name: "最大循环次数" })
  await user.clear(input)
  await user.type(input, "4")
  expect(fetchMock.mock.calls.some(([, o]) => o?.method === "PUT")).toBe(false)
  await user.click(screen.getByRole("button", { name: "保存 Agent 设置" }))
  await waitFor(() =>
    expect(
      fetchMock.mock.calls.some(
        ([url, o]) =>
          url.endsWith("/agent/settings") &&
          o?.method === "PUT" &&
          JSON.parse(o.body).maxIterations === 4
      )
    ).toBe(true)
  )
})
it("discovers tools and only grants those explicitly selected by the user", async () => {
  const user = userEvent.setup()
  render(<ExternalMcpPanel />)
  await user.click(screen.getByRole("button", { name: "新增 MCP 服务" }))
  await user.type(screen.getByLabelText("服务名称"), "网页查询")
  await user.type(screen.getByLabelText("MCP 完整端点"), "https://mcp.test/mcp")
  await user.type(screen.getByLabelText("服务凭据"), "unit-test-token")
  await user.click(screen.getByRole("button", { name: "保存 MCP 服务" }))
  const discover = await screen.findByRole("button", {
    name: "读取已保存服务的工具",
  })
  await waitFor(() =>
    expect((discover as HTMLButtonElement).disabled).toBe(false)
  )
  await user.click(discover)
  const search = await screen.findByRole("checkbox", { name: /web_search/ })
  expect((search as HTMLInputElement).checked).toBe(false)
  expect(
    (screen.getByRole("checkbox", { name: /delete_page/ }) as HTMLInputElement)
      .disabled
  ).toBe(true)
  await user.click(search)
  await user.click(screen.getByRole("checkbox", { name: "启用已选择的工具" }))
  await user.click(screen.getByRole("button", { name: "保存 MCP 服务" }))
  await waitFor(() =>
    expect(
      fetchMock.mock.calls.some(
        ([url, o]) =>
          url.endsWith("/mcp/servers") &&
          o?.method === "PUT" &&
          JSON.parse(o.body).allowedTools.includes("web_search") &&
          JSON.parse(o.body).enabled
      )
    ).toBe(true)
  )
})

it("fills the Tavily preset and saves the selected search tool", async () => {
  const user = userEvent.setup()
  render(<ExternalMcpPanel />)
  await user.click(screen.getByRole("button", { name: "使用 Tavily 预设" }))
  expect(
    (screen.getByLabelText("MCP 完整端点") as HTMLInputElement).value
  ).toBe("https://mcp.tavily.com/mcp/")
  expect((screen.getByLabelText("服务名称") as HTMLInputElement).value).toBe(
    "网页搜索"
  )
  await user.type(screen.getByLabelText("服务凭据"), "tvly-test")
  await user.click(screen.getByRole("button", { name: "保存 MCP 服务" }))
  const discover = await screen.findByRole("button", {
    name: "读取已保存服务的工具",
  })
  await waitFor(() =>
    expect((discover as HTMLButtonElement).disabled).toBe(false)
  )
  await user.click(discover)
  await waitFor(() =>
    expect(
      (screen.getByRole("checkbox", { name: /web_search/ }) as HTMLInputElement)
        .checked
    ).toBe(true)
  )
  await user.click(screen.getByRole("checkbox", { name: "启用已选择的工具" }))
  await user.click(screen.getByRole("button", { name: "保存 MCP 服务" }))
  await waitFor(() => expect(fetchMock.mock.calls.some(([url, options]) =>
    url.endsWith("/mcp/servers") && options?.method === "PUT" &&
    JSON.parse(options.body as string).allowedTools.includes("web_search") &&
    JSON.parse(options.body as string).enabled
  )).toBe(true))
})

it("saves intent settings only after explicit save and explains current limits", async () => {
  const user = userEvent.setup()
  render(<AgentSettingsPanel />)
  const input = await screen.findByRole("spinbutton", {
    name: "意图识别超时（秒）",
  })
  expect(
    screen.getByText(/待补任务续接、查询分页与筛选修改、伙伴草稿补充/)
  ).toBeTruthy()
  await user.clear(input)
  await user.type(input, "5")
  expect(
    fetchMock.mock.calls.some(([, options]) => options?.method === "PUT")
  ).toBe(false)
  await user.click(screen.getByRole("button", { name: "保存意图识别设置" }))
  await waitFor(() =>
    expect(
      fetchMock.mock.calls.some(
        ([url, options]) =>
          url.endsWith("/agent/intent/settings") &&
          options?.method === "PUT" &&
          JSON.parse(options.body).timeoutMs === 5000 &&
          JSON.parse(options.body).mode === "OFF"
      )
    ).toBe(true)
  )
})

it("does not enable intent recognition until saving the selected mode", async () => {
  const user = userEvent.setup()
  render(<AgentSettingsPanel />)
  await user.click(
    await screen.findByRole("combobox", { name: "意图识别模式" })
  )
  await user.click(
    await screen.findByRole("option", { name: "启用目标识别与工具约束" })
  )
  expect(
    fetchMock.mock.calls.some(([, options]) => options?.method === "PUT")
  ).toBe(false)
  await user.click(screen.getByRole("button", { name: "保存意图识别设置" }))
  await waitFor(() =>
    expect(
      fetchMock.mock.calls.some(
        ([url, options]) =>
          url.endsWith("/agent/intent/settings") &&
          options?.method === "PUT" &&
          JSON.parse(options.body).mode === "ENFORCE"
      )
    ).toBe(true)
  )
})
