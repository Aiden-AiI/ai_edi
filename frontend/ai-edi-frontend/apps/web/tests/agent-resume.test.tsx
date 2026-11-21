import { afterEach, expect, it, vi } from "vitest"
import { act, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { AgentResumeControl } from "../src/pages/AI/AgentResumeControl"

afterEach(() => vi.unstubAllGlobals())
const eligible = {
  canResume: true,
  reason: "READ_ONLY_CHECKPOINT",
  completedGoals: 1,
  pendingGoals: 1,
  resumeDepth: 0,
  resumedMessageId: "",
}
function fakeServer(state = eligible, fail = false) {
  let created = false
  const fetchMock = vi.fn(async (_url: string, init?: RequestInit) => {
    if (init?.method === "POST") {
      if (fail) throw new Error("模拟网络故障")
      created = true
      return new Response(
        JSON.stringify({
          code: "0000",
          data: { id: "child", status: "QUEUED" },
        }),
        { headers: { "Content-Type": "application/json" } }
      )
    }
    return new Response(
      JSON.stringify({
        code: "0000",
        data: created
          ? {
              ...state,
              canResume: false,
              reason: "ALREADY_RESUMED",
              resumedMessageId: "child",
            }
          : state,
      }),
      { headers: { "Content-Type": "application/json" } }
    )
  })
  vi.stubGlobal("fetch", fetchMock)
  return fetchMock
}
it("checks availability without automatically starting a task and posts only on click", async () => {
  const fetchMock = fakeServer(),
    onStarted = vi.fn()
  render(
    <AgentResumeControl
      conversation="c/1"
      messageId="source"
      revision="1"
      disabled={false}
      onStarted={onStarted}
    />
  )
  const button = await screen.findByRole("button", { name: "继续只读任务" })
  expect(fetchMock.mock.calls.some(([, init]) => init?.method === "POST")).toBe(
    false
  )
  expect(
    screen.getByText(/保留 1 个已完成目标.*继续 1 个剩余目标/)
  ).toBeTruthy()
  fireEvent.click(button)
  await waitFor(() => expect(onStarted).toHaveBeenCalledTimes(1))
  expect(
    fetchMock.mock.calls.filter(([, init]) => init?.method === "POST")
  ).toHaveLength(1)
  expect(fetchMock.mock.calls[0]![0]).toContain(
    "/conversations/c%2F1/messages/source/resume"
  )
  expect(await screen.findByText(/本任务已有续跑记录/)).toBeTruthy()
})
it("does not permit resume while another task is active", async () => {
  const fetchMock = fakeServer()
  render(
    <AgentResumeControl
      conversation="c"
      messageId="source"
      revision="1"
      disabled={true}
      onStarted={vi.fn()}
    />
  )
  const button = await screen.findByRole("button", { name: "继续只读任务" })
  expect(button.hasAttribute("disabled")).toBe(true)
  fireEvent.click(button)
  expect(fetchMock.mock.calls.some(([, init]) => init?.method === "POST")).toBe(
    false
  )
})
it("explains expired checkpoints without offering continuation", async () => {
  fakeServer({ ...eligible, canResume: false, reason: "CHECKPOINT_EXPIRED" })
  render(
    <AgentResumeControl
      conversation="c"
      messageId="source"
      revision="1"
      disabled={false}
      onStarted={vi.fn()}
    />
  )
  expect(await screen.findByText(/续跑时限已过/)).toBeTruthy()
  expect(screen.queryByRole("button", { name: "继续只读任务" })).toBeNull()
})
it("offers answer recovery when all queries were already completed", async () => {
  fakeServer({ ...eligible, completedGoals: 2, pendingGoals: 0 })
  render(
    <AgentResumeControl
      conversation="c"
      messageId="source"
      revision="1"
      disabled={false}
      onStarted={vi.fn()}
    />
  )
  expect(
    await screen.findByRole("button", { name: "继续整理答复" })
  ).toBeTruthy()
})
it("retains an error and refreshes task discovery after a failed request", async () => {
  const fetchMock = fakeServer(eligible, true),
    onStarted = vi.fn()
  render(
    <AgentResumeControl
      conversation="c"
      messageId="source"
      revision="1"
      disabled={false}
      onStarted={onStarted}
    />
  )
  const button = await screen.findByRole("button", { name: "继续只读任务" })
  await act(async () => {
    fireEvent.click(button)
  })
  expect(await screen.findByText(/模拟网络故障/)).toBeTruthy()
  expect(onStarted).toHaveBeenCalledTimes(1)
  expect(
    fetchMock.mock.calls.filter(([, init]) => init?.method === "POST")
  ).toHaveLength(1)
})
it("asks for an order ID instead of offering resume for an ambiguous bound query", async () => {
  const fetchMock = fakeServer({
    ...eligible,
    canResume: false,
    reason: "INPUT_BINDING_UNAVAILABLE",
  })
  render(
    <AgentResumeControl
      conversation="c"
      messageId="source"
      revision="1"
      disabled={false}
      onStarted={vi.fn()}
    />
  )
  expect(await screen.findByText(/原查询无法确定唯一订单/)).toBeTruthy()
  expect(screen.queryByRole("button", { name: "继续只读任务" })).toBeNull()
  expect(fetchMock.mock.calls.some(([, init]) => init?.method === "POST")).toBe(
    false
  )
})
