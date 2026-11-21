import { it, expect, vi, afterEach } from "vitest"
import { render, screen, fireEvent, act } from "@testing-library/react"
import { AgentExecutionPanel } from "../src/pages/AI/AgentExecutionPanel"
import type { AgentExecution } from "../src/services/ai"
const execution: AgentExecution = {
  status: "RUNNING",
  iteration: 2,
  maxIterations: 8,
  toolCalls: 1,
  maxToolCalls: 8,
  stopReason: "",
  startedAt: "2026-10-06T03:00:00Z",
  elapsedMs: 3200,
  steps: [
    {
      sequence: 1,
      iteration: 1,
      kind: "DECISION",
      status: "COMPLETED",
      title: "选择工具",
      tool: "",
      summary: "查询最近订单",
      arguments: "",
      result: "",
      startedAt: "2026-10-06T03:00:00Z",
      elapsedMs: 1200,
    },
    {
      sequence: 2,
      iteration: 1,
      kind: "TOOL",
      status: "COMPLETED",
      title: "订单查询",
      tool: "search_orders",
      summary: "按时间查询",
      arguments: '{"lastMinutes":60}',
      result: "**成功**：共 2 条订单",
      startedAt: "2026-10-06T03:00:01Z",
      elapsedMs: 600,
    },
  ],
}
it("shows loop budgets, tool records and Markdown observations", async () => {
  render(<AgentExecutionPanel execution={execution} />)
  expect(screen.getByText("第 2 / 8 轮 · 工具 1 / 8 次")).toBeTruthy()
  expect(screen.getByText("search_orders")).toBeTruthy()
  fireEvent.click(screen.getByText("查看参数与结果"))
  expect(await screen.findByText('{"lastMinutes":60}')).toBeTruthy()
  expect(screen.getByText("成功")).toBeTruthy()
})
it("shows the exact stop reason for an incomplete run", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "LIMIT_REACHED",
        stopReason: "REPEATED_CALL",
      }}
    />
  )
  fireEvent.click(screen.getByText("执行过程"))
  expect(screen.getByText("停止原因：重复调用已拦截")).toBeTruthy()
})

afterEach(() => vi.useRealTimers())
it("shows bounded plan revisions without presenting partial success as task completion", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "LIMIT_REACHED",
        stopReason: "PARTIAL_PLAN",
        telemetry: {
          modelCalls: [],
          plan: [],
          evidence: [],
          replans: [
            {
              revision: 1,
              iteration: 2,
              goalId: "g2",
              reason: "ERROR",
              retainedGoals: ["g1"],
              disabledGoals: ["g2", "g3"],
              eligibleGoals: ["g4"],
            },
          ],
        },
      }}
    />
  )
  fireEvent.click(screen.getByText("执行过程"))
  expect(screen.getByText("本轮计划调整（1 / 2）")).toBeTruthy()
  expect(screen.getByText(/阻断目标：g2、g3/)).toBeTruthy()
  expect(screen.getByText(/调整时可继续的原目标：g4/)).toBeTruthy()
  expect(
    screen.getByText("停止原因：部分目标完成，失败或受阻目标仍需处理")
  ).toBeTruthy()
})
it("explains unavailable query bindings in business terms", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "LIMIT_REACHED",
        stopReason: "INPUT_BINDING_UNAVAILABLE",
      }}
    />
  )
  fireEvent.click(screen.getByText("执行过程"))
  expect(
    screen.getByText("停止原因：查询没有范围一致的唯一订单，请补充完整订单号")
  ).toBeTruthy()
})
it("labels reused evidence and counts only new calls in a resumed task", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "COMPLETED",
        toolCalls: 0,
        steps: [{ ...execution.steps[1]!, status: "REUSED" }],
        telemetry: {
          modelCalls: [],
          plan: [],
          evidence: [],
          resume: {
            sourceTaskId: "source",
            rootTaskId: "root",
            resumeDepth: 1,
            retainedGoals: 1,
          },
        },
      }}
    />
  )
  expect(screen.getByText("复用证据")).toBeTruthy()
  expect(
    screen.getByText(/只读续跑第 1 次.*复用 1 个目标.*仅计本轮新调用/)
  ).toBeTruthy()
  expect(screen.getByText("第 2 / 8 轮 · 工具 0 / 8 次")).toBeTruthy()
})
it("separates an empty tool result from unknown downstream business status", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "COMPLETED",
        steps: [
          {
            ...execution.steps[1]!,
            outcome: {
              status: "EMPTY",
              businessStatus: "UNKNOWN",
              errorCode: "",
              retryable: false,
            },
          },
        ],
      }}
    />
  )
  expect(
    screen.getByText(/查询完成，结果为空.*下游业务结果未确认/)
  ).toBeTruthy()
})
it("exposes partial evidence and unknown operation effects", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "LIMIT_REACHED",
        steps: [
          {
            ...execution.steps[1]!,
            status: "PARTIAL",
            outcome: {
              status: "PARTIAL",
              businessStatus: "UNKNOWN",
              errorCode: "LOG_QUERY_FAILED",
              retryable: false,
            },
          },
        ],
      }}
    />
  )
  expect(
    screen.getByText(/工具结果：证据不完整.*LOG_QUERY_FAILED/)
  ).toBeTruthy()
})
it("freezes elapsed time when the execution completes", async () => {
  vi.useFakeTimers()
  vi.setSystemTime(new Date("2026-10-06T03:00:00Z"))
  const view = render(
    <AgentExecutionPanel execution={{ ...execution, elapsedMs: 0 }} />
  )
  await act(async () => {
    await vi.advanceTimersByTimeAsync(2000)
  })
  expect(screen.getByText("2.0s")).toBeTruthy()
  view.rerender(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "COMPLETED",
        stopReason: "FINAL",
        elapsedMs: 4500,
      }}
    />
  )
  expect(screen.getByText("4.5s")).toBeTruthy()
  await act(async () => {
    await vi.advanceTimersByTimeAsync(30000)
  })
  expect(screen.getByText("4.5s")).toBeTruthy()
  expect(screen.queryByText("32.0s")).toBeNull()
})

it("shows accepted intent and explains clarification without a running timer", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "COMPLETED",
        toolCalls: 0,
        stopReason: "CLARIFICATION_REQUIRED",
      }}
      intent={{
        schemaVersion: 1,
        source: "LLM",
        dialogueAct: "NEW_TASK",
        route: "CLARIFY",
        reasonCode: "CLARIFICATION_REQUIRED",
        policyVersion: "intent-v1-p1",
        modelCalls: 1,
        allowedTools: [],
        goals: [
          {
            goalId: "g1",
            type: "ORDER_DIAGNOSE",
            dependsOn: [],
            slots: {},
            slotEvidence: [],
            missingSlots: ["orderId"],
            ambiguities: [],
            status: "CLARIFY",
          },
        ],
      }}
    />
  )
  expect(
    screen.getByText("识别目标：订单诊断 · 意图识别请求 1 次")
  ).toBeTruthy()
  expect(screen.getByText("停止原因：需要补充任务信息")).toBeTruthy()
})

it("distinguishes provider token usage, context byte bounds and unpriced calls", () => {
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "COMPLETED",
        telemetry: {
          context: {
            configuredWindow: 32768,
            outputReserve: 2048,
            inputByteUpperBound: 12000,
            inputLimit: 29696,
            compressionTrigger: 23756,
            compressionTarget: 17817,
            compactedResults: 1,
            countingMethod: "UTF8_BYTE_UPPER_BOUND_NOT_TOKEN_COUNT",
          },
          plan: [
            {
              goalId: "g1",
              intent: "ORDER_QUERY",
              tool: "search_order",
              dependsOn: [],
              status: "SUCCEEDED",
              attempts: 1,
            },
          ],
          evidence: [],
          modelCalls: [
            {
              requestId: "call-1",
              phase: "EXECUTION_SIMPLE",
              requestedModel: "configured-model",
              status: "COMPLETED",
              elapsedMs: 50,
              inputBytes: 12000,
              outputLimit: 2048,
              usage: {
                inputTokens: 4000,
                outputTokens: 1000,
                source: "PROVIDER_REPORTED",
              },
            },
          ],
        },
      }}
    />
  )
  expect(screen.getByText(/字节上界不是实际 token 用量/)).toBeTruthy()
  expect(
    screen.getByText("费用未计算：缺少用量分项或对应模型价格。")
  ).toBeTruthy()
  expect(
    screen.getByText(/输入 4,000 · 输出 1,000 · 缓存读 未报告 · 缓存写 未报告/)
  ).toBeTruthy()
  expect(screen.getByText("模型 1 次 · 输入 4,000 / 输出 1,000 tokens")).toBeTruthy()
  expect(screen.getByText(/configured-model · 50 ms · 已完成/)).toBeTruthy()
  expect(screen.getByText(/g1 · 订单查询 · 成功 · 尝试 1 次/)).toBeTruthy()
})

it("shows zero model calls for a direct configuration read", () => {
  render(<AgentExecutionPanel execution={{ ...execution, status: "COMPLETED", telemetry: { modelCalls: [], plan: [], evidence: [] } }} />)
  expect(screen.getByText("模型 0 次")).toBeTruthy()
})

it("does not present missing provider usage as zero tokens", () => {
  render(<AgentExecutionPanel execution={{ ...execution, status: "COMPLETED", telemetry: {
    modelCalls: [{ requestId: "missing", phase: "ANSWER", requestedModel: "test-model", status: "COMPLETED", elapsedMs: 100, inputBytes: 30, outputLimit: 1024, usage: { source: "UNREPORTED" } }],
    plan: [], evidence: [],
  } }} />)
  expect(screen.getByText("模型 1 次 · 用量未报告")).toBeTruthy()
})

it("attributes tokens, cache hits and first-token latency to the step that spent them", () => {
  const call = (requestId: string, phase: string, input: number, output: number, cached: number) => ({
    requestId,
    phase,
    requestedModel: "deepseek-chat",
    status: "COMPLETED",
    elapsedMs: 900,
    inputBytes: 1,
    outputLimit: 2048,
    firstTokenMs: 420,
    streamed: true,
    usage: { inputTokens: input, outputTokens: output, cachedInputTokens: cached, source: "PROVIDER_REPORTED" },
  })
  render(
    <AgentExecutionPanel
      execution={{
        ...execution,
        status: "COMPLETED",
        steps: [
          { ...execution.steps[0]!, sequence: 1, kind: "INTENT", title: "识别业务目标", iteration: 0 },
          { ...execution.steps[0]!, sequence: 2, modelCallId: "decide" },
          execution.steps[1]!,
        ],
        telemetry: {
          modelCalls: [call("intent", "INTENT", 800, 60, 0), call("decide", "EXECUTION_SIMPLE", 2000, 40, 1500)],
          plan: [],
          evidence: [],
        },
      }}
    />
  )
  const usages = screen.getAllByLabelText("本步模型用量")
  expect(usages).toHaveLength(2)
  expect(usages[0]!.textContent).toContain("↑ 800")
  expect(usages[1]!.textContent).toMatch(/↑ 2,000.*↓ 40.*缓存 75%.*首字 420 ms.*deepseek-chat/)
  expect(screen.getByText("缓存命中 54%")).toBeTruthy()
})
