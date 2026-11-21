import { afterEach, expect, it, vi } from "vitest"
import { act, fireEvent, render, screen } from "@testing-library/react"
import { AgentTaskStatePanel } from "../src/pages/AI/AgentTaskStatePanel"
import type { ConversationTaskState } from "../src/services/ai"

const state: ConversationTaskState = {
  sourceMessageId: "saved-turn",
  expiresAt: Date.now() + 60000,
  goal: {
    goalId: "g1",
    type: "ORDER_DIAGNOSE",
    dependsOn: [],
    slots: {},
    slotEvidence: [],
    missingSlots: ["orderId"],
    ambiguities: [],
    status: "CLARIFY",
  },
  query: null,
  activeDraftId: "",
}
afterEach(() => vi.useRealTimers())
it("removes continuation controls when the server expiry elapses", async () => {
  vi.useFakeTimers()
  const now = Date.now()
  render(
    <AgentTaskStatePanel
      state={{ ...state, expiresAt: now + 1000 }}
      disabled={false}
      onPrompt={vi.fn()}
    />
  )
  expect(screen.getByLabelText("当前任务状态")).toBeTruthy()
  await act(async () => {
    await vi.advanceTimersByTimeAsync(1001)
  })
  expect(screen.queryByLabelText("当前任务状态")).toBeNull()
})
it("offers the missing slot without sending or applying anything", () => {
  const prompt = vi.fn()
  render(
    <AgentTaskStatePanel state={state} disabled={false} onPrompt={prompt} />
  )
  expect(screen.getByText("待补充：完整订单号")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "补充信息" }))
  expect(prompt).toHaveBeenCalledWith("订单号是 ")
  fireEvent.click(screen.getByRole("button", { name: "结束当前任务" }))
  expect(prompt).toHaveBeenCalledWith("取消待补任务")
})
it("offers next page only for a valid query with more results", () => {
  const prompt = vi.fn()
  const query = {
    ...state,
    goal: null,
    query: { hasMore: true, window: { page: 1 } },
  }
  const view = render(
    <AgentTaskStatePanel state={query} disabled={false} onPrompt={prompt} />
  )
  fireEvent.click(screen.getByRole("button", { name: "下一页" }))
  expect(prompt).toHaveBeenCalledWith("下一页")
  view.rerender(
    <AgentTaskStatePanel
      state={{ ...query, query: { hasMore: false, window: { page: 2 } } }}
      disabled={false}
      onPrompt={prompt}
    />
  )
  expect(screen.queryByRole("button", { name: "下一页" })).toBeNull()
  view.rerender(
    <AgentTaskStatePanel
      state={{ ...query, expiresAt: 0 }}
      disabled={false}
      onPrompt={prompt}
    />
  )
  expect(screen.queryByLabelText("当前任务状态")).toBeNull()
})
it("hides stale controls while a task runs and never offers draft application", () => {
  const view = render(
    <AgentTaskStatePanel state={state} disabled={true} onPrompt={vi.fn()} />
  )
  expect(screen.queryByLabelText("当前任务状态")).toBeNull()
  view.rerender(
    <AgentTaskStatePanel
      state={{ ...state, goal: null, activeDraftId: "draft" }}
      disabled={false}
      onPrompt={vi.fn()}
    />
  )
  expect(screen.getByText(/可继续补充伙伴草稿字段/)).toBeTruthy()
  expect(screen.queryByRole("button", { name: /保存|应用/ })).toBeNull()
})
