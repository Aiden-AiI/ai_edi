import { afterEach, expect, it, vi } from "vitest"
import { act, fireEvent, render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { AiChatPage } from "../src/pages/AI/AiChatPage"
afterEach(() => vi.useRealTimers())
it.each(["COMPLETED", "CANCELLED", "ERROR"])("stops message updates after %s stream event", async (terminal) => {
  vi.useFakeTimers()
  let messageReads = 0
  const fetchMock = vi.fn(async (url: string) => {
    if (url.endsWith("/messages/answer/stream")) {
      const body = new ReadableStream<Uint8Array>({
        start(controller) {
          setTimeout(() => {
            const message = { id: "answer", conversationId: "demo", role: "assistant", text: "任务结束", status: terminal, planId: "", references: [], timestamp: "2026-10-06T03:00:00Z" }
            controller.enqueue(new TextEncoder().encode(`event:message\ndata:${JSON.stringify(message)}\n\n`))
            controller.close()
          }, 1000)
        },
      })
      return new Response(body, { headers: { "Content-Type": "text/event-stream" } })
    }
    let data: unknown = []
    if (url.includes("/conversations?")) data = [{ id: "demo", title: "模拟任务", partner: "", timestamp: "2026-10-06T03:00:00Z" }]
    if (url.endsWith("/messages")) {
      messageReads++
      data = [{ id: "answer", conversationId: "demo", role: "assistant", text: messageReads === 1 ? "处理中" : "任务结束", status: messageReads === 1 ? "RUNNING" : terminal, planId: "", references: [], timestamp: "2026-10-06T03:00:00Z" }]
    }
    return new Response(JSON.stringify({ code: "0000", data }), { headers: { "Content-Type": "application/json" } })
  })
  vi.stubGlobal("fetch", fetchMock)
  await act(async () => { render(<AiChatPage partner="" />) })
  await act(async () => { fireEvent.click(screen.getByRole("button", { name: /模拟任务/ })) })
  expect(messageReads).toBe(1)
  expect(screen.getByRole("button", { name: "停止执行", exact: true })).toBeTruthy()
  await act(async () => { await vi.advanceTimersByTimeAsync(1000) })
  expect(screen.queryByRole("button", { name: "停止执行", exact: true })).toBeNull()
  expect(messageReads).toBe(2)
  await act(async () => { await vi.advanceTimersByTimeAsync(5000) })
  expect(messageReads).toBe(2)
})

it("allows sending another turn while the previous task is running", async () => {
  const fetchMock = vi.fn(async (url: string, options?: RequestInit) => {
    if (url.endsWith("/messages/answer/stream"))
      return new Response("", { status: 503, headers: { "Content-Type": "application/json" } })
    let data: unknown = []
    if (url.includes("/conversations?")) data = [{ id: "demo", title: "模拟任务", partner: "", timestamp: "2026-10-06T03:00:00Z" }]
    if (url.endsWith("/messages")) data = options?.method === "POST"
      ? { id: "next", conversationId: "demo", role: "assistant", text: "思考中…", status: "QUEUED", planId: "", references: [], timestamp: "2026-10-06T03:00:01Z" }
      : [{ id: "answer", conversationId: "demo", role: "assistant", text: "思考中…", status: "RUNNING", planId: "", references: [], timestamp: "2026-10-06T03:00:00Z" }]
    return new Response(JSON.stringify({ code: "0000", data }), { headers: { "Content-Type": "application/json" } })
  })
  vi.stubGlobal("fetch", fetchMock)
  await act(async () => { render(<AiChatPage partner="" />) })
  await act(async () => { fireEvent.click(screen.getByRole("button", { name: /模拟任务/ })) })
  fireEvent.change(screen.getByRole("textbox", { name: "AI对话输入" }), { target: { value: "第二个问题" } })
  fireEvent.click(screen.getByRole("button", { name: /网页搜索/ }))
  expect(screen.getByRole("button", { name: /^发送/ }).hasAttribute("disabled")).toBe(false)
  await act(async () => { fireEvent.click(screen.getByRole("button", { name: /^发送/ })) })
  expect(fetchMock.mock.calls.filter(([url, options]) => String(url).endsWith("/messages") && options?.method === "POST")).toHaveLength(1)
  const request = fetchMock.mock.calls.find(([url, options]) => String(url).endsWith("/messages") && options?.method === "POST")
  expect(JSON.parse(request?.[1]?.body as string).webSearch).toBe(true)
  expect(screen.getByRole("button", { name: /网页搜索/ }).getAttribute("aria-pressed")).toBe("true")
  fireEvent.change(screen.getByRole("textbox", { name: "AI对话输入" }), { target: { value: "第三个问题" } })
  await act(async () => { fireEvent.click(screen.getByRole("button", { name: /^发送/ })) })
  const requests = fetchMock.mock.calls.filter(([url, options]) => String(url).endsWith("/messages") && options?.method === "POST")
  expect(requests).toHaveLength(2)
  expect(JSON.parse(requests[1][1]?.body as string).webSearch).toBe(true)
  fireEvent.click(screen.getByRole("button", { name: /网页搜索/ }))
  expect(screen.getByRole("button", { name: /网页搜索/ }).getAttribute("aria-pressed")).toBe("false")
})

it("sends the selected configured model with the message", async () => {
  const user = userEvent.setup()
  const fetchMock = vi.fn(async (url: string, options?: RequestInit) => {
    let data: unknown = []
    if (url.endsWith("/ai/model/providers")) data = { revision: 1, items: [{ id: "workbuddy", name: "WorkBuddy", model: "workbuddy-ai/deepseek-v4.1-flash", models: [{ id: "workbuddy-ai/deepseek-v4.1-flash", name: "DeepSeek Flash", contextTokens: 1000000, maxOutputTokens: 128000 }] }] }
    if (url.endsWith("/ai/agent/model-policy")) data = { revision: 1, profiles: {}, prices: [] }
    if (url.includes("/conversations?")) data = [{ id: "demo", title: "模型测试", partner: "", timestamp: "2026-10-06T03:00:00Z" }]
    if (url.endsWith("/messages")) data = options?.method === "POST"
      ? { id: "next", conversationId: "demo", role: "assistant", text: "思考中…", status: "QUEUED", planId: "", references: [], timestamp: "2026-10-06T03:00:01Z" }
      : []
    return new Response(JSON.stringify({ code: "0000", data }), { headers: { "Content-Type": "application/json" } })
  })
  vi.stubGlobal("fetch", fetchMock)
  await act(async () => { render(<AiChatPage partner="" />) })
  await user.click(await screen.findByRole("button", { name: /模型测试/ }))
  await user.click(await screen.findByRole("combobox", { name: "选择对话模型" }))
  await user.click(await screen.findByRole("option", { name: "WorkBuddy · DeepSeek Flash" }))
  fireEvent.change(screen.getByRole("textbox", { name: "AI对话输入" }), { target: { value: "查询配置" } })
  await act(async () => { fireEvent.click(screen.getByRole("button", { name: /^发送/ })) })
  const request = fetchMock.mock.calls.find(([url, options]) => String(url).endsWith("/messages") && options?.method === "POST")
  expect(JSON.parse(request?.[1]?.body as string)).toMatchObject({ providerId: "workbuddy", model: "workbuddy-ai/deepseek-v4.1-flash" })
})

it("shows thinking before the send request returns", async () => {
  let release: () => void = () => {}
  const gate = new Promise<void>((resolve) => { release = resolve })
  const fetchMock = vi.fn(async (url: string, options?: RequestInit) => {
    if (String(url).endsWith("/messages") && options?.method === "POST") await gate
    let data: unknown = []
    if (url.includes("/conversations?")) data = [{ id: "demo", title: "即时反馈", partner: "", timestamp: "2026-10-06T03:00:00Z" }]
    if (url.endsWith("/messages")) data = [{ id: "done", conversationId: "demo", role: "assistant", text: "上一轮已结束", status: "COMPLETED", planId: "", references: [], timestamp: "2026-10-06T03:00:00Z" }]
    return new Response(JSON.stringify({ code: "0000", data }), { headers: { "Content-Type": "application/json" } })
  })
  vi.stubGlobal("fetch", fetchMock)
  await act(async () => { render(<AiChatPage partner="" />) })
  await act(async () => { fireEvent.click(screen.getByRole("button", { name: /即时反馈/ })) })
  fireEvent.change(screen.getByRole("textbox", { name: "AI对话输入" }), { target: { value: "查一下订单" } })
  fireEvent.click(screen.getByRole("button", { name: /^发送/ }))
  expect(screen.getByText("查一下订单")).toBeTruthy()
  expect(document.querySelector(".chat-thinking")?.textContent).toBe("思考中…")
  release()
  await act(async () => { await gate })
})
