import { useEffect, useState } from "react"
import type { AgentExecution, AgentIntent, AgentModelCall } from "@/services/ai"
import { ChatMarkdown } from "./ChatMarkdown"
import { AgentTaskTimeline } from "./AgentTaskTimeline"
const states: Record<string, string> = {
  RUNNING: "执行中",
  COMPLETED: "已完成",
  ERROR: "失败",
  CANCELLED: "已停止",
  LIMIT_REACHED: "达到上限",
  TIMEOUT: "超时",
  PENDING: "待执行",
  SUCCEEDED: "成功",
  FAILED: "失败",
  BLOCKED: "依赖未完成",
  INTERRUPTED: "执行中断，需核对",
  WAITING_INPUT: "待补充",
  UNSUPPORTED: "未开放",
  READY: "已识别",
  PARTIAL: "证据不完整",
  REUSED: "复用证据",
}
const reasons: Record<string, string> = {
  FINAL: "已生成答复",
  DRAFT_READY: "草稿已生成，等待确认",
  ITERATION_LIMIT: "达到循环次数上限",
  TOOL_LIMIT: "达到工具调用上限",
  REPEATED_CALL: "重复调用已拦截",
  CANCELLED: "用户停止执行",
  TIMEOUT: "达到总耗时上限",
  RESTARTED: "服务重启，任务已中断",
  ERROR: "执行失败",
  INTENT_PARSE_ERROR: "意图识别结果格式无效",
  INTENT_ERROR: "意图识别失败",
  CLARIFICATION_REQUIRED: "需要补充任务信息",
  UNSUPPORTED_CAPABILITY: "当前能力尚未开放",
  INSUFFICIENT_EVIDENCE: "目标尚无成功工具证据",
  INPUT_BINDING_UNAVAILABLE: "查询没有范围一致的唯一订单，请补充完整订单号",
  PARTIAL_PLAN: "部分目标完成，失败或受阻目标仍需处理",
  PLAN_BLOCKED: "失败或受阻目标已停止执行",
  REPLAN_LIMIT: "达到两次计划调整上限",
  TASK_INPUT_REQUIRED: "需要补充查询条件或核对不完整证据",
  TOOL_REVIEW_REQUIRED: "工具结果或权限需要人工核对",
}
const intentNames: Record<string, string> = {
  CAPABILITY_EXPLAIN: "能力说明",
  GENERAL_EXPLAIN: "知识解释",
  SOCIAL_CHAT: "普通交流",
  PARTNER_LIST: "伙伴查询",
  PARTNER_CONFIG: "伙伴配置查询",
  SELF_AS2_CONFIG: "本方 AS2 配置查询",
  ORDER_QUERY: "订单查询",
  ORDER_DIAGNOSE: "订单诊断",
  PARTNER_DRAFT_CREATE: "伙伴草稿",
  PARTNER_CONNECTIVITY: "伙伴连通测试",
  WORKFLOW_DRAFT_CREATE: "工作流草稿",
  DRAFT_UPDATE: "草稿补充",
  EXTERNAL_RESEARCH: "外部资料查询",
  BUSINESS_WRITE_REQUEST: "业务操作请求",
  UNKNOWN: "普通对话",
}
const modelPhases: Record<string, string> = {
  INTENT: "意图识别",
  EXECUTION_SIMPLE: "简单执行",
  EXECUTION_COMPLEX: "复杂执行",
  ANSWER: "直接答复",
  GENERAL: "普通处理",
}
const reported = (value?: number | null) =>
  value == null ? "未报告" : value.toLocaleString("zh-CN")
const count = (value: number) => value.toLocaleString("zh-CN")
/** Share of input served from the provider prompt cache; unknown when either count is unreported. */
function cacheHit(calls: AgentModelCall[]) {
  const known = calls.filter(
    (call) => call.usage.inputTokens && call.usage.cachedInputTokens != null
  )
  if (!known.length) return null
  const input = known.reduce(
    (sum, call) => sum + (call.usage.inputTokens ?? 0),
    0
  )
  const cached = known.reduce(
    (sum, call) => sum + (call.usage.cachedInputTokens ?? 0),
    0
  )
  return input ? Math.round((cached / input) * 100) : null
}
/** Compact per-step usage in the order a reader scans it: tokens, cache, latency, model. */
export function StepUsage({ calls }: { calls: AgentModelCall[] }) {
  if (!calls.length) return null
  const input = calls.reduce(
    (sum, call) => sum + (call.usage.inputTokens ?? 0),
    0
  )
  const output = calls.reduce(
    (sum, call) => sum + (call.usage.outputTokens ?? 0),
    0
  )
  const reasoning = calls.reduce(
    (sum, call) => sum + (call.usage.reasoningTokens ?? 0),
    0
  )
  const complete = calls.every(
    (call) => call.usage.inputTokens != null && call.usage.outputTokens != null
  )
  const hit = cacheHit(calls)
  const first = calls.find((call) => call.firstTokenMs != null)?.firstTokenMs
  const model = calls.at(-1)?.reportedModel || calls.at(-1)?.requestedModel
  return (
    <span className="agent-step-usage" aria-label="本步模型用量">
      {complete ? (
        <>
          <span title="输入 tokens">↑ {count(input)}</span>
          <span title="输出 tokens">↓ {count(output)}</span>
        </>
      ) : (
        <span>用量未报告</span>
      )}
      {reasoning > 0 && (
        <span title="推理 tokens，属于输出">推理 {count(reasoning)}</span>
      )}
      {hit != null && <span title="输入命中提示缓存的比例">缓存 {hit}%</span>}
      {first != null && (
        <span title="首个 token 到达耗时">首字 {count(first)} ms</span>
      )}
      {calls.length > 1 && <span>{calls.length} 次请求</span>}
      {model && <span className="agent-step-model">{model}</span>}
    </span>
  )
}
function ToolResultDetails({ step }: { step: AgentExecution["steps"][number] }) {
  const [expanded, setExpanded] = useState(false)
  return (
    <details className="agent-tool-details" onToggle={(event) => setExpanded(event.currentTarget.open)}>
      <summary>查看参数与结果</summary>
      {expanded && (
        <>
          <h4>调用参数</h4>
          <pre>{step.arguments || "{}"}</pre>
          <h4>工具结果</h4>
          {step.result ? <ChatMarkdown text={step.result} /> : <p>等待工具返回…</p>}
        </>
      )}
    </details>
  )
}

export function AgentExecutionPanel({
  execution: e,
  intent,
  conversation,
  messageId,
}: {
  execution: AgentExecution
  intent?: AgentIntent | null
  conversation?: string
  messageId?: string
}) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (e.status !== "RUNNING") return
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [e.status])
  const seconds = (elapsed: number, started: string, running: boolean) => {
    const timestamp = Date.parse(started)
    return (
      (running && Number.isFinite(timestamp)
        ? Math.max(elapsed, now - timestamp)
        : elapsed) / 1000
    ).toFixed(1)
  }
  const calls = e.telemetry?.modelCalls
  const knownInput = calls?.some((call) => call.usage.inputTokens != null)
  const knownOutput = calls?.some((call) => call.usage.outputTokens != null)
  const completeUsage = calls?.every(
    (call) => call.usage.inputTokens != null && call.usage.outputTokens != null
  )
  const inputTokens =
    calls?.reduce((sum, call) => sum + (call.usage.inputTokens ?? 0), 0) ?? 0
  const outputTokens =
    calls?.reduce((sum, call) => sum + (call.usage.outputTokens ?? 0), 0) ?? 0
  const totalHit = calls ? cacheHit(calls) : null
  const callsFor = (step: AgentExecution["steps"][number]) =>
    !calls
      ? []
      : step.kind === "INTENT"
        ? calls.filter((call) => call.phase === "INTENT")
        : step.modelCallId
          ? calls.filter((call) => call.requestId === step.modelCallId)
          : []
  return (
    <details
      className="agent-execution"
      open={e.status === "RUNNING" ? true : undefined}
    >
      <summary>
        <span className={"agent-state state-" + e.status.toLowerCase()}>
          {states[e.status] || e.status}
        </span>
        <strong>执行过程</strong>
        <span>
          第 {e.iteration} / {e.maxIterations} 轮 · 工具 {e.toolCalls} /{" "}
          {e.maxToolCalls} 次
        </span>
        {calls && (
          <span>
            模型 {calls.length} 次
            {calls.length > 0 && (completeUsage
              ? ` · 输入 ${inputTokens.toLocaleString("zh-CN")} / 输出 ${outputTokens.toLocaleString("zh-CN")} tokens`
              : knownInput || knownOutput
                ? ` · 已报告输入 ${knownInput ? inputTokens.toLocaleString("zh-CN") : "未知"} / 输出 ${knownOutput ? outputTokens.toLocaleString("zh-CN") : "未知"} tokens`
                : " · 用量未报告")}
          </span>
        )}
        {totalHit != null && <span>缓存命中 {totalHit}%</span>}
        <span>
          {seconds(e.elapsedMs, e.startedAt, e.status === "RUNNING")}s
        </span>
        <svg
          className="agent-trace-chevron"
          aria-hidden="true"
          width="14"
          height="14"
          viewBox="0 0 16 16"
          fill="none"
        >
          <path
            d="m4 6 4 4 4-4"
            stroke="currentColor"
            strokeWidth="1.5"
            strokeLinecap="round"
            strokeLinejoin="round"
          />
        </svg>
      </summary>
      <div className="agent-execution-body">
        {intent && (
          <p className="agent-trace-note">
            识别目标：
            {intent.goals
              .map((goal) => intentNames[goal.type] || "待明确目标")
              .join("、")}{" "}
            {e.telemetry?.resume
              ? ` · 沿用原任务意图（原识别 ${intent.modelCalls} 次），本轮不重新识别`
              : ` · 意图识别请求 ${intent.modelCalls} 次`}
          </p>
        )}
        {e.telemetry?.resume && (
          <p className="agent-trace-note">
            只读续跑第 {e.telemetry.resume.resumeDepth} 次 · 复用{" "}
            {e.telemetry.resume.retainedGoals} 个目标的原查询证据 ·
            轮次与工具次数仅计本轮新调用。
          </p>
        )}
        <ol className="agent-steps">
          {e.steps.map((step, stepIndex) => (
            <li
              key={`${step.kind}:${step.sequence}:${stepIndex}`}
              className={"agent-step state-" + step.status.toLowerCase()}
            >
              <div className="agent-step-heading">
                <span className="agent-step-number">
                  {step.kind === "INTENT" ? "识别" : step.iteration}
                </span>
                <strong>{step.kind === "TOOL" ? step.tool : step.title}</strong>
                <span>{states[step.status] || step.status}</span>
                <StepUsage calls={callsFor(step)} />
                {step.kind === "INTENT" && intent?.source === "RULE" && (
                  <span className="agent-step-usage">
                    规则识别 · 未调用模型
                  </span>
                )}
                {step.kind === "DECISION" &&
                  !step.modelCallId &&
                  step.title === "按识别结果直接读取" && (
                    <span className="agent-step-usage">未调用模型</span>
                  )}
                <time>
                  {seconds(
                    step.elapsedMs,
                    step.startedAt,
                    step.status === "RUNNING"
                  )}
                  s
                </time>
              </div>
              <p>{step.summary}</p>
              {step.outcome && (
                <p className="agent-trace-note">
                  工具结果：
                  {
                    {
                      SUCCESS: "成功",
                      EMPTY: "查询完成，结果为空",
                      PARTIAL: "证据不完整",
                      ERROR: "执行失败",
                      TIMEOUT: "工具超时",
                      UNKNOWN_EFFECT: "操作结果待核对",
                    }[step.outcome.status]
                  }
                  {step.outcome.businessStatus === "UNKNOWN" &&
                    " · 下游业务结果未确认"}
                  {step.outcome.businessStatus === "DRAFT_ONLY" &&
                    " · 仅生成草稿，尚未保存"}
                  {step.outcome.errorCode && ` · ${step.outcome.errorCode}`}
                  {step.outcome.retryable &&
                    " · 仅服务端允许的只读故障可重试一次"}
                </p>
              )}
              {step.kind === "TOOL" && <ToolResultDetails step={step} />}
            </li>
          ))}
        </ol>
        {e.stopReason && (
          <p className="agent-stop-reason">
            停止原因：{reasons[e.stopReason] || e.stopReason}
          </p>
        )}
        <details className="agent-tool-details agent-more">
          <summary>计划、上下文与用量明细</summary>
          {e.telemetry?.plan?.length ? (
            <details className="agent-tool-details">
              <summary>任务计划与实际状态</summary>
              <ol>
                {e.telemetry.plan.map((step) => (
                  <li key={step.goalId}>
                    {step.goalId} · {intentNames[step.intent] || "业务目标"} ·{" "}
                    {states[step.status] || step.status} · 尝试 {step.attempts}{" "}
                    次
                    {step.dependsOn.length > 0 && (
                      <span> · 前置目标：{step.dependsOn.join("、")}</span>
                    )}
                  </li>
                ))}
              </ol>
            </details>
          ) : null}
          {e.telemetry?.replans?.length ? (
            <details className="agent-tool-details">
              <summary>
                本轮计划调整（{e.telemetry.replans.length} / 2）
              </summary>
              <ol>
                {e.telemetry.replans.map((revision) => (
                  <li key={revision.revision}>
                    <p>
                      第 {revision.revision} 次调整 · 第 {revision.iteration} 轮
                      · 目标 {revision.goalId}：
                      {states[revision.reason] || revision.reason}
                    </p>
                    <p>
                      保留成功目标：
                      {revision.retainedGoals.join("、") || "暂无"}
                      ；阻断目标：{revision.disabledGoals.join("、") || "暂无"}
                      。
                    </p>
                    <p>
                      调整时可继续的原目标：
                      {revision.eligibleGoals.join("、") || "暂无"}。
                    </p>
                  </li>
                ))}
              </ol>
              <p className="agent-trace-note">
                只调整原合同内的剩余只读步骤，参数与总预算保持原有约束；独立目标成功不表示整项任务完成。
              </p>
            </details>
          ) : null}
          {e.telemetry?.context && (
            <p className="agent-trace-note">
              配置窗口{" "}
              {e.telemetry.context.configuredWindow.toLocaleString("zh-CN")}{" "}
              tokens · 输入字节上界{" "}
              {e.telemetry.context.inputByteUpperBound.toLocaleString("zh-CN")}{" "}
              · 已压缩 {e.telemetry.context.compactedResults}{" "}
              条较早结果正文。字节上界不是实际 token 用量。
            </p>
          )}
          {e.telemetry?.modelCalls?.length ? (
            <details className="agent-tool-details">
              <summary>模型用量与估算费用</summary>
              <ul>
                {e.telemetry.modelCalls.map((call) => (
                  <li key={call.requestId} className="space-y-1">
                    <p>
                      {modelPhases[call.phase] || "模型请求"} · 请求模型{" "}
                      {call.requestedModel}
                      {call.reportedModel &&
                      call.reportedModel !== call.requestedModel
                        ? ` · 返回模型 ${call.reportedModel}`
                        : ""}
                      {` · ${reported(call.elapsedMs)} ms · ${states[call.status] || call.status}`}
                      {call.firstTokenMs != null &&
                        ` · 首字 ${reported(call.firstTokenMs)} ms`}
                      {call.streamed && " · 流式"}
                      {call.provider && ` · ${call.provider}`}
                    </p>
                    <p>
                      输入 {reported(call.usage.inputTokens)} · 输出{" "}
                      {reported(call.usage.outputTokens)} · 缓存读{" "}
                      {reported(call.usage.cachedInputTokens)} · 缓存写{" "}
                      {reported(call.usage.cacheWriteTokens)}
                    </p>
                    <p>
                      {call.estimatedCost == null
                        ? "费用未计算：缺少用量分项或对应模型价格。"
                        : `估算费用 ${call.estimatedCost.toPrecision(6)} ${call.currency} · 价格版本 ${call.priceVersion}`}
                    </p>
                  </li>
                ))}
              </ul>
              <p className="agent-trace-note">
                按供应商报告用量和管理员价格估算，账单以供应商为准。推理 token
                属于输出分项，不重复加价。
              </p>
            </details>
          ) : null}
          {conversation && messageId && (
            <AgentTaskTimeline
              conversation={conversation}
              messageId={messageId}
              status={e.status}
            />
          )}
        </details>
      </div>
    </details>
  )
}
