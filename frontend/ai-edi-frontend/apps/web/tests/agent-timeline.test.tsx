import { afterEach, expect, it, vi } from "vitest"
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { AgentTaskTimeline } from "../src/pages/AI/AgentTaskTimeline"
import type { AgentTaskEvent, AgentTaskEventPage } from "../src/services/ai"

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
})
const event = (
  sequence: number,
  type = "TASK_SUBMITTED",
  overrides: Partial<AgentTaskEvent> = {}
): AgentTaskEvent => ({
  version: 1,
  sequence,
  taskId: "task",
  conversationId: "c",
  type,
  timestamp: "2026-10-13T09:00:00Z",
  stepSequence: 0,
  iteration: 0,
  goalId: "",
  tool: "",
  attempt: 0,
  previousStatus: "",
  status: "QUEUED",
  observationId: "",
  sourceTaskId: "",
  outcomeStatus: "",
  retryable: false,
  ...overrides,
})
const response = (data: AgentTaskEventPage) =>
  new Response(JSON.stringify({ code: "0000", data }), {
    headers: { "Content-Type": "application/json" },
  })
function open() {
  const details = screen.getByText("任务事件时间线").closest("details")!
  fireEvent(details, new Event("toggle"))
  details.open = true
  fireEvent(details, new Event("toggle"))
  return details
}

it("loads only when expanded and uses encoded task ownership paths with GET", async () => {
  const fetchMock = vi.fn(async (url: string, init?: RequestInit) => {
    void url
    void init
    return response({ events: [event(1)], nextSequence: 1, hasMore: false })
  })
  vi.stubGlobal("fetch", fetchMock)
  render(
    <AgentTaskTimeline
      conversation="c/1"
      messageId="task?1"
      status="COMPLETED"
    />
  )
  expect(fetchMock).not.toHaveBeenCalled()
  open()
  expect(await screen.findByText("任务已提交")).toBeTruthy()
  expect(fetchMock.mock.calls[0]?.[0]).toContain(
    "/conversations/c%2F1/messages/task%3F1/events?afterSequence=0&limit=50"
  )
  expect(
    fetchMock.mock.calls.every(
      (call) => !call[1]?.method || call[1]?.method === "GET"
    )
  ).toBe(true)
})

it("pages with server cursors and never displays the previous page under the next cursor", async () => {
  let resolveSecond: (value: Response) => void = () => {}
  const fetchMock = vi.fn((url: string) =>
    url.includes("afterSequence=50")
      ? new Promise<Response>((resolve) => {
          resolveSecond = resolve
        })
      : Promise.resolve(
          response({
            events: [event(1), event(50)],
            nextSequence: 50,
            hasMore: true,
          })
        )
  )
  vi.stubGlobal("fetch", fetchMock)
  render(
    <AgentTaskTimeline conversation="c" messageId="task" status="COMPLETED" />
  )
  open()
  await screen.findByText("#50")
  fireEvent.click(screen.getByRole("button", { name: "下一页" }))
  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(2))
  expect(screen.queryByText("#50")).toBeNull()
  await act(async () =>
    resolveSecond(
      response({
        events: [event(51, "TASK_FINISHED", { status: "COMPLETED" })],
        nextSequence: 51,
        hasMore: false,
      })
    )
  )
  expect(await screen.findByText("#51")).toBeTruthy()
  expect(
    screen.getByRole<HTMLButtonElement>("button", { name: "下一页" }).disabled
  ).toBe(true)
  fireEvent.click(screen.getByRole("button", { name: "上一页" }))
  expect(await screen.findByText("#50")).toBeTruthy()
})

it("labels reuse and retry permission without presenting them as new tool calls", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () =>
      response({
        events: [
          event(1, "TOOL_EVIDENCE_REUSED", {
            status: "REUSED",
            tool: "search_orders",
            goalId: "g1",
            observationId: "obs-1",
          }),
          event(2, "TASK_RESUME_BOUND", {
            status: "",
            sourceTaskId: "source-task",
          }),
          event(3, "TOOL_ATTEMPT_FINISHED", {
            status: "ERROR",
            outcomeStatus: "TIMEOUT",
            retryable: true,
            tool: "list_partners",
            attempt: 1,
          }),
        ],
        nextSequence: 3,
        hasMore: false,
      })
    )
  )
  render(
    <AgentTaskTimeline conversation="c" messageId="task" status="COMPLETED" />
  )
  open()
  expect(await screen.findByText(/本步骤没有再次调用工具/)).toBeTruthy()
  expect(screen.getByText(/此事件不表示已经重试/)).toBeTruthy()
  expect(screen.getByText("source-task")).toBeTruthy()
  expect(screen.getByText("obs-1")).toBeTruthy()
  expect(screen.getAllByText(/尝试 1 次/)).toHaveLength(1)
})

it("keeps errors visible and retries reads without creating or resuming tasks", async () => {
  const fetchMock = vi.fn(async () =>
    response({ events: [], nextSequence: 0, hasMore: false })
  )
  fetchMock.mockRejectedValueOnce(new Error("模拟读取失败"))
  vi.stubGlobal("fetch", fetchMock)
  render(
    <AgentTaskTimeline conversation="c" messageId="task" status="COMPLETED" />
  )
  open()
  expect(await screen.findByText("模拟读取失败")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "重试读取" }))
  expect(await screen.findByText(/历史任务可能没有事件记录/)).toBeTruthy()
  expect(screen.queryByText("模拟读取失败")).toBeNull()
  expect(fetchMock).toHaveBeenCalledTimes(2)
})

it("ignores a late response when the selected task changes", async () => {
  let resolveOld: (value: Response) => void = () => {}
  const fetchMock = vi.fn((url: string) =>
    url.includes("/messages/old/")
      ? new Promise<Response>((resolve) => {
          resolveOld = resolve
        })
      : Promise.resolve(
          response({
            events: [event(9, "TASK_STARTED")],
            nextSequence: 9,
            hasMore: false,
          })
        )
  )
  vi.stubGlobal("fetch", fetchMock)
  const view = render(
    <AgentTaskTimeline conversation="c" messageId="old" status="COMPLETED" />
  )
  open()
  await waitFor(() => expect(fetchMock).toHaveBeenCalledTimes(1))
  view.rerender(
    <AgentTaskTimeline conversation="c" messageId="new" status="COMPLETED" />
  )
  expect(await screen.findByText("#9")).toBeTruthy()
  await act(async () =>
    resolveOld(
      response({ events: [event(1)], nextSequence: 1, hasMore: false })
    )
  )
  expect(screen.queryByText("#1")).toBeNull()
  expect(screen.getByText("#9")).toBeTruthy()
})

it("polls only the active tail, stops when closed and refreshes once on terminal status", async () => {
  vi.useFakeTimers()
  const fetchMock = vi.fn(async () =>
    response({ events: [event(1)], nextSequence: 1, hasMore: false })
  )
  vi.stubGlobal("fetch", fetchMock)
  const view = render(
    <AgentTaskTimeline conversation="c" messageId="task" status="RUNNING" />
  )
  let details: HTMLDetailsElement
  await act(async () => {
    details = open()
    await Promise.resolve()
  })
  expect(fetchMock).toHaveBeenCalledTimes(1)
  await act(async () => {
    await vi.advanceTimersByTimeAsync(1000)
  })
  expect(fetchMock).toHaveBeenCalledTimes(2)
  await act(async () => {
    view.rerender(
      <AgentTaskTimeline conversation="c" messageId="task" status="COMPLETED" />
    )
    await Promise.resolve()
  })
  const terminalCalls = fetchMock.mock.calls.length
  expect(terminalCalls).toBe(3)
  await act(async () => {
    await vi.advanceTimersByTimeAsync(5000)
  })
  expect(fetchMock).toHaveBeenCalledTimes(terminalCalls)
  await act(async () => {
    view.rerender(
      <AgentTaskTimeline conversation="c" messageId="task" status="RUNNING" />
    )
    await Promise.resolve()
  })
  await act(async () => {
    details!.open = false
    fireEvent(details!, new Event("toggle"))
  })
  const closedCalls = fetchMock.mock.calls.length
  await act(async () => {
    await vi.advanceTimersByTimeAsync(3000)
  })
  expect(fetchMock).toHaveBeenCalledTimes(closedCalls)
})

it("does not keep polling history pages with more events", async () => {
  vi.useFakeTimers()
  const fetchMock = vi.fn(async () =>
    response({ events: [event(50)], nextSequence: 50, hasMore: true })
  )
  vi.stubGlobal("fetch", fetchMock)
  render(
    <AgentTaskTimeline conversation="c" messageId="task" status="RUNNING" />
  )
  await act(async () => {
    open()
    await Promise.resolve()
  })
  await act(async () => {
    await vi.advanceTimersByTimeAsync(5000)
  })
  expect(fetchMock).toHaveBeenCalledTimes(1)
  expect(screen.getByText(/翻至末页可查看新进展/)).toBeTruthy()
})

it("shows unknown versions without interpreting their status metadata", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () =>
      response({
        events: [
          event(1, "TOOL_ATTEMPT_FINISHED", {
            version: 2,
            status: "COMPLETED",
            tool: "must-not-interpret",
          }),
        ],
        nextSequence: 1,
        hasMore: false,
      })
    )
  )
  render(
    <AgentTaskTimeline conversation="c" messageId="task" status="COMPLETED" />
  )
  open()
  expect(await screen.findByText("未支持的事件版本")).toBeTruthy()
  expect(screen.queryByText("must-not-interpret")).toBeNull()
})
it("labels saved plan revision events as adjustments rather than completed tasks", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () =>
      response({
        events: [
          event(1, "PLAN_REVISED", {
            status: "REPLANNED",
            goalId: "g2",
            iteration: 2,
          }),
        ],
        nextSequence: 1,
        hasMore: false,
      })
    )
  )
  render(
    <AgentTaskTimeline
      conversation="c"
      messageId="task"
      status="LIMIT_REACHED"
    />
  )
  open()
  expect(await screen.findByText("调整剩余计划")).toBeTruthy()
  expect(screen.getByText("已调整")).toBeTruthy()
  expect(screen.queryByText("任务结束")).toBeNull()
})
