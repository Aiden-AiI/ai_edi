import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Feedback, Loading, formatTime } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { agentApi, type AgentTaskEvent } from "@/services/ai"

const types: Record<string, string> = {
  TASK_SUBMITTED: "任务已提交",
  TASK_STARTED: "任务开始执行",
  TASK_FINISHED: "任务结束",
  TASK_CANCELLED: "任务已停止",
  TASK_INTERRUPTED: "任务执行中断",
  INTENT_ACCEPTED: "接受任务意图",
  MODEL_DECISION_STARTED: "开始决策",
  MODEL_DECISION_FINISHED: "决策阶段结束",
  TOOL_ATTEMPT_STARTED: "开始工具尝试",
  TOOL_ATTEMPT_FINISHED: "工具尝试结束",
  TOOL_EVIDENCE_REUSED: "复用成功证据",
  TASK_RESUME_BOUND: "绑定续跑来源",
  GOAL_STATUS_CHANGED: "目标状态更新",
  PLAN_REVISED: "调整剩余计划",
}
const statuses: Record<string, string> = {
  QUEUED: "思考中",
  RUNNING: "执行中",
  COMPLETED: "已完成",
  CANCELLED: "已停止",
  ERROR: "失败",
  TIMEOUT: "超时",
  LIMIT_REACHED: "达到上限",
  INTERRUPTED: "中断",
  FAILED: "失败",
  SUCCEEDED: "成功",
  PENDING: "待执行",
  BLOCKED: "依赖未完成",
  PARTIAL: "证据不完整",
  REUSED: "复用证据",
  SUCCESS: "成功",
  EMPTY: "查询完成，结果为空",
  UNKNOWN_EFFECT: "操作结果待核对",
  EXECUTE: "执行任务",
  DIRECT: "直接答复",
  CLARIFY: "需要补充信息",
  UNSUPPORTED: "能力未开放",
  READY: "已识别",
  WAITING_INPUT: "待补充",
  REPLANNED: "已调整",
}
function EventRow({ event }: { event: AgentTaskEvent }) {
  const failure =
    event.version === 1 &&
    ([
      "ERROR",
      "FAILED",
      "TIMEOUT",
      "PARTIAL",
      "INTERRUPTED",
      "UNKNOWN_EFFECT",
    ].includes(event.status) ||
      ["ERROR", "TIMEOUT", "PARTIAL", "UNKNOWN_EFFECT"].includes(
        event.outcomeStatus
      ))
  const success =
    event.version === 1 &&
    ["COMPLETED", "SUCCEEDED", "SUCCESS", "EMPTY", "REUSED"].includes(
      event.status
    )
  return (
    <li className="agent-event-row">
      <div className="agent-event-heading">
        <span
          aria-hidden="true"
          className={failure ? "text-destructive" : "text-muted-foreground"}
        >
          {failure ? "!" : success ? "✓" : "○"}
        </span>
        <strong>
          {event.version === 1
            ? types[event.type] || "其他事件"
            : "未支持的事件版本"}
        </strong>
        <span className="text-muted-foreground">#{event.sequence}</span>
        <time dateTime={event.timestamp}>{formatTime(event.timestamp)}</time>
      </div>
      {event.version === 1 ? (
        <>
          <p className="agent-event-metadata">
            {event.status && (
              <span className={failure ? "text-destructive" : undefined}>
                {event.previousStatus
                  ? `${statuses[event.previousStatus] || event.previousStatus} → `
                  : ""}
                {statuses[event.status] || event.status}
              </span>
            )}
            {event.goalId && <span>目标 {event.goalId}</span>}
            {event.tool && <code>{event.tool}</code>}
            {event.iteration > 0 && <span>第 {event.iteration} 轮</span>}
            {event.attempt > 0 && <span>尝试 {event.attempt} 次</span>}
            {event.outcomeStatus && (
              <span>
                工具结果：{statuses[event.outcomeStatus] || event.outcomeStatus}
              </span>
            )}
          </p>
          {event.retryable && (
            <p className="agent-event-note">
              运行时允许一次相同参数的只读重试；此事件不表示已经重试。
            </p>
          )}
          {event.type === "TOOL_EVIDENCE_REUSED" && (
            <p className="agent-event-note">
              使用已保存的成功证明，本步骤没有再次调用工具。
            </p>
          )}
          {event.observationId && (
            <p className="agent-event-note">
              证据 ID：<code>{event.observationId}</code>
            </p>
          )}
          {event.sourceTaskId && (
            <p className="agent-event-note">
              来源任务：<code>{event.sourceTaskId}</code>
            </p>
          )}
          {!types[event.type] && (
            <p className="agent-event-note">
              事件类型：<code>{event.type}</code>
            </p>
          )}
        </>
      ) : (
        <p className="agent-event-note">
          版本 {event.version}，请更新客户端后查看详情。
        </p>
      )}
    </li>
  )
}
function TimelinePages({
  conversation,
  messageId,
  status,
}: {
  conversation: string
  messageId: string
  status: string
}) {
  const [cursors, setCursors] = useState([0])
  const after = cursors.at(-1)!
  const active = ["QUEUED", "RUNNING"].includes(status)
  const remote = useRemote(
    `${conversation}:${messageId}:${after}`,
    async () => ({
      cursor: after,
      page: await agentApi.taskEvents(conversation, messageId, after),
    }),
    {
      pollIntervalMs: active ? 1000 : 0,
      shouldPoll: (value) => !value.page.hasMore,
    }
  )
  const page = remote.data?.cursor === after ? remote.data.page : undefined
  return (
    <div className="agent-timeline-body">
      <p className="agent-event-note">
        仅展示已保存的状态元数据；模型决策阶段不代表供应商已收到请求。按事件序号排序。
      </p>
      <Feedback error={remote.error} />
      {remote.loading && !page && <Loading />}
      {page?.events.length ? (
        <ol className="agent-event-list" aria-label="任务事件记录">
          {page.events.map((event) => (
            <EventRow key={event.sequence} event={event} />
          ))}
        </ol>
      ) : (
        !remote.loading &&
        !remote.error && (
          <p className="agent-event-note">
            {active
              ? "暂无已保存事件，执行中会自动刷新。"
              : "暂无已保存事件；历史任务可能没有事件记录。"}
          </p>
        )
      )}
      <div className="agent-event-pagination">
        <span className="agent-event-note">
          第 {cursors.length} 页
          {page?.events.length
            ? ` · 序号 ${page.events[0]!.sequence}–${page.events.at(-1)!.sequence}`
            : ""}
        </span>
        <Button
          variant="outline"
          className="h-9"
          disabled={cursors.length === 1 || remote.loading}
          onClick={() => setCursors((current) => current.slice(0, -1))}
        >
          上一页
        </Button>
        <Button
          variant="outline"
          className="h-9"
          disabled={
            !page?.hasMore ||
            remote.loading ||
            !!remote.error ||
            page.nextSequence <= after
          }
          onClick={() => {
            if (page && page.nextSequence > after)
              setCursors((current) => [...current, page.nextSequence])
          }}
        >
          下一页
        </Button>
        <Button
          variant="outline"
          className="h-9"
          disabled={remote.loading}
          onClick={remote.refresh}
        >
          {remote.error ? "重试读取" : "刷新事件"}
        </Button>
      </div>
      {active && page && (
        <p className="agent-event-note">
          {page.hasMore
            ? "本页已有后续事件，翻至末页可查看新进展。"
            : "执行中自动刷新当前末页，关闭面板后停止刷新。"}
        </p>
      )}
    </div>
  )
}
export function AgentTaskTimeline({
  conversation,
  messageId,
  status,
}: {
  conversation: string
  messageId: string
  status: string
}) {
  const [open, setOpen] = useState(false)
  return (
    <details
      className="agent-timeline"
      onToggle={(event) => setOpen(event.currentTarget.open)}
    >
      <summary>任务事件时间线</summary>
      {open && (
        <TimelinePages
          key={`${conversation}:${messageId}`}
          conversation={conversation}
          messageId={messageId}
          status={status}
        />
      )}
    </details>
  )
}
