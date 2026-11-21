import { useRemote } from "@/hooks/useRemote"
import { api } from "@/services/api"
export interface AckGroup {
  partner: string
  functionalId: string
  groupControl: string
  usage: string
  status: string
  detail: string
  dueAt: number
  updatedAt: number
}
export interface AckView {
  status: string
  required: boolean
  groups: AckGroup[]
}
export const ackLabels: Record<string, string> = {
  WAITING_997: "等待997",
  ACK_TIMEOUT: "997超时未收到",
  ACK_RECEIVED: "997已接受",
  ACK_UNVERIFIED: "997已收到，结果待核对",
  ACK_REJECTED: "997已拒绝",
  ACK_PARTIAL: "997部分接受",
  ACK_ACCEPTED_WITH_ERRORS: "997接受但有错误",
  NOT_REQUIRED: "发送时未要求997",
  NOT_TRACKED: "未建立997跟踪",
  ACK_SENT: "已回复997",
  ACK_MATCHED: "997已关联",
  ACK_SKIPPED: "997未匹配",
  ACK_ERROR: "997处理失败",
}
export function useFunctionalAcks(
  events: (string | undefined | null)[],
  enabled = true
) {
  const ids = [...new Set(events.filter((id): id is string => !!id))].sort()
  return useRemote(
    "functional-acks:" + ids.join(","),
    async () => {
      const result: Record<string, AckView> = {}
      for (let offset = 0; offset < ids.length; offset += 100) {
        Object.assign(
          result,
          await api<Record<string, AckView>>(
            "/x12/acks?" +
              new URLSearchParams({
                events: ids.slice(offset, offset + 100).join(","),
              })
          )
        )
      }
      return result
    },
    {
      pollIntervalMs: enabled ? 5000 : 0,
      shouldPoll: (value) =>
        Object.values(value).some((v) =>
          ["WAITING_997", "ACK_TIMEOUT", "NOT_TRACKED"].includes(v.status)
        ),
    }
  )
}
export function FunctionalAckLabel({
  view,
  pending = false,
  eventId,
}: {
  view?: AckView
  pending?: boolean
  eventId?: string | null
}) {
  if (!eventId)
    return <span className="text-muted-foreground">尚未产生发送记录</span>
  if (!view)
    return (
      <span className="text-muted-foreground">
        {pending ? "997状态查询中" : "997状态查询失败"}
      </span>
    )
  const success = view.status === "ACK_RECEIVED"
  const warning = [
    "ACK_UNVERIFIED",
    "ACK_REJECTED",
    "ACK_PARTIAL",
    "ACK_ACCEPTED_WITH_ERRORS",
    "ACK_TIMEOUT",
    "NOT_TRACKED",
  ].includes(view.status)
  return (
    <span
      className={
        success
          ? "text-emerald-700"
          : warning
            ? "text-amber-700"
            : "text-muted-foreground"
      }
    >
      {success ? "✓ " : warning ? "⚠ " : "◷ "}
      {ackLabels[view.status] || view.status}
    </span>
  )
}
export function FunctionalAckDetails({
  view,
  pending,
  eventId,
  error,
}: {
  view?: AckView
  pending?: boolean
  eventId?: string | null
  error?: string
}) {
  return (
    <section className="space-y-2 rounded border p-3" aria-label="997功能回执">
      <h4 className="font-medium">
        997 功能回执 ·{" "}
        <FunctionalAckLabel view={view} pending={pending} eventId={eventId} />
      </h4>
      {error && <p className="text-sm text-amber-700">{error}</p>}
      {view?.groups.map((g) => (
        <div
          key={`${g.partner}:${g.functionalId}:${g.groupControl}:${g.usage}`}
          className="border-t pt-2 text-sm"
        >
          <p>
            GS类型：{g.functionalId} · GS控制号：{g.groupControl} ·{" "}
            {g.usage === "T" ? "测试" : "生产"} ·{" "}
            {ackLabels[g.status] || g.status}
          </p>
          <p className="break-all text-muted-foreground">{g.detail}</p>
          {g.status === "WAITING_997" && (
            <p>等待截止：{new Date(g.dueAt).toLocaleString()}</p>
          )}
          <p className="text-muted-foreground">
            状态更新：{new Date(g.updatedAt).toLocaleString()}
          </p>
        </div>
      ))}
      <p className="text-xs text-muted-foreground">
        MDN确认AS2送达；997确认报文处理结果，均不等同于订单业务完成。超时或拒绝不自动重发。
      </p>
    </section>
  )
}
