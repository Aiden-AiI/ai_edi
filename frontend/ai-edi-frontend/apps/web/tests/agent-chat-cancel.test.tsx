import { expect, it, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { AiChatPage } from "../src/pages/AI/AiChatPage"
it("stops the selected task and keeps the next message being edited", async () => {
  const fetchMock = vi.fn()
  vi.stubGlobal("fetch", fetchMock)
  let stopped = false
  fetchMock.mockImplementation(async (url: string) => {
    let data: unknown = []
    if (url.endsWith("/cancel")) {
      stopped = true
      data = {}
    } else if (url.includes("/conversations?"))
      data = [
        {
          id: "conversation",
          title: "模拟执行",
          partner: "",
          timestamp: "2026-10-06T03:00:00Z",
        },
      ]
    else if (url.endsWith("/messages"))
      data = [
        {
          id: "task",
          conversationId: "conversation",
          role: "assistant",
          text: stopped ? "已停止执行" : "处理中",
          status: stopped ? "CANCELLED" : "RUNNING",
          planId: "",
          references: [],
          timestamp: "2026-10-06T03:00:00Z",
        },
      ]
    return new Response(JSON.stringify({ code: "0000", data }), {
      headers: { "Content-Type": "application/json" },
    })
  })
  const user = userEvent.setup()
  render(<AiChatPage partner="" />)
  await user.click(await screen.findByRole("button", { name: /模拟执行/ }))
  await user.type(
    screen.getByRole("textbox", { name: "AI对话输入" }),
    "下一条问题"
  )
  await user.click(
    await screen.findByRole("button", { name: "停止执行", exact: true })
  )
  await waitFor(() =>
    expect(
      screen.queryByRole("button", { name: "停止执行", exact: true })
    ).toBeNull()
  )
  expect(
    fetchMock.mock.calls.some(
      ([url, o]) =>
        url.endsWith("/conversations/conversation/messages/task/cancel") &&
        o?.method === "POST"
    )
  ).toBe(true)
  expect(
    (screen.getByRole("textbox", { name: "AI对话输入" }) as HTMLTextAreaElement)
      .value
  ).toBe("下一条问题")
})
