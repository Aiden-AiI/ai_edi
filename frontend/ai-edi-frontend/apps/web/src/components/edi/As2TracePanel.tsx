import { useState } from "react"
import { useRemote } from "@/hooks/useRemote"
import { api, partnerPath } from "@/services/api"
import {
  Choice,
  Feedback,
  Loading,
  formatTime,
} from "@/components/common/Controls"
import { RawMessageDialog } from "./RawMessageDialog"
import { Button } from "@workspace/ui/components/button"
import { FunctionalAckDetails, ackLabels } from "./FunctionalAck"
import type { AckView } from "./FunctionalAck"
interface Entry {
  id: string
  eventId: string
  type: string
  direction: string
  status: string
  timestamp: string | null
  messageId: string | null
  detail: string
  httpStatus: number | null
  rawAvailable: boolean
}
interface Trace {
  entries: Entry[]
  functionalAck: AckView | null
}
interface Raw {
  body: string
  base64: string
  sha256: string
  bytes: number
  headers: Record<string, string[]>
  note: string
}
const labels: Record<string, string> = {
  ...ackLabels,
  RECEIVED: "已接收并验签解密",
  DUPLICATE_RECEIVED: "重复接收",
  MDN_VERIFIED: "MDN已验证",
  MDN_UNVERIFIED: "已收到MDN，校验未通过",
  MDN_NEGATIVE: "否定MDN",
  MDN_RETURNED: "已返回MDN",
  MDN_ARCHIVED: "历史MDN存档",
  MDN_NOT_SAVED: "未保存MDN原文",
  GENERATED: "已生成，发送关联未保存",
  SENDING: "发送中",
  SEND_FAILED: "发送失败",
  UNCONFIRMED: "送达待核对",
  READY: "等待处理",
  PROCESSING: "处理中",
}
export function As2TracePanel({
  partner,
  eventId,
  attempts = [],
}: {
  partner: string
  eventId: string
  attempts?: { eventId?: string; label: string }[]
}) {
  const [activeEvent, setActiveEvent] = useState(eventId)
  const events = [
    ...new Map(
      [{ eventId, label: "当前发送 · " + eventId }, ...attempts]
        .filter((a) => !!a.eventId)
        .map((a) => [a.eventId!, a.label])
    ).entries(),
  ]
  const path =
    partnerPath(partner) +
    "/events/" +
    encodeURIComponent(activeEvent) +
    "/trace"
  const trace = useRemote(
    "as2-trace:" + partner + ":" + activeEvent,
    () => api<Trace>(path),
    { pollIntervalMs: 10000 }
  )
  const [selected, setSelected] = useState<Entry | null>(null)
  return (
    <section className="space-y-3" aria-label="MDN与997链路日志">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="section-title">MDN 与997收发日志</h3>
        <Button variant="outline" onClick={trace.refresh}>
          刷新收发日志
        </Button>
      </div>
      <p className="muted">
        方向以本系统为准。MDN确认传输，997确认X12处理；生成报文或收到MDN不能替代997接受结果。
      </p>
      {events.length > 1 && (
        <Choice
          label="发送尝试通信记录"
          value={activeEvent}
          options={events}
          onChange={(value) => {
            setActiveEvent(value)
            setSelected(null)
          }}
        />
      )}
      <Feedback error={trace.error} />
      {trace.loading && !trace.data ? (
        <Loading />
      ) : (
        trace.data && (
          <>
            {trace.data.functionalAck && (
              <FunctionalAckDetails
                eventId={activeEvent}
                view={trace.data.functionalAck}
              />
            )}
            <ol className="divide-y rounded border" aria-label="实际通信记录">
              {trace.data.entries.map((entry) => (
                <li key={entry.id} className="space-y-2 p-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap gap-2 text-sm">
                      <strong>
                        {entry.direction === "IN"
                          ? "接收 ←"
                          : entry.direction === "OUT"
                            ? "发送 →"
                            : "系统处理"}{" "}
                        {entry.type}
                      </strong>
                      <span>{labels[entry.status] || entry.status}</span>
                      {entry.httpStatus != null && (
                        <span>HTTP {entry.httpStatus}</span>
                      )}
                      <span className="muted">
                        {entry.timestamp
                          ? formatTime(entry.timestamp)
                          : "时间未单独保存"}
                      </span>
                    </div>
                    {entry.rawAvailable ? (
                      <Button
                        variant="outline"
                        size="sm"
                        onClick={() => setSelected(entry)}
                      >
                        查看{entry.type}原文
                      </Button>
                    ) : (
                      <span className="muted">
                        {entry.type === "997处理"
                          ? "处理记录"
                          : "原文未保存或已清理"}
                      </span>
                    )}
                  </div>
                  <p className="text-sm break-words">{entry.detail}</p>
                  <p className="font-mono text-xs break-all">
                    通信 ID：{entry.eventId}
                    {entry.messageId && (
                      <>
                        {" "}
                        ·{" "}
                        {entry.type === "MDN"
                          ? "关联原报文 Message-ID"
                          : "Message-ID"}
                        ：{entry.messageId}
                      </>
                    )}
                  </p>
                </li>
              ))}
            </ol>
          </>
        )
      )}
      {selected && (
        <RawMessageDialog
          key={activeEvent + selected.id}
          id={activeEvent + selected.id}
          title={`${selected.direction === "IN" ? "接收" : "发送"} ${selected.type} 原文`}
          format={selected.type === "MDN" ? "MDN" : "X12"}
          filename={`${selected.type}-${selected.eventId}.${selected.type === "MDN" ? "eml" : "x12"}`}
          onClose={() => setSelected(null)}
          load={() =>
            api<Raw>(
              path +
                "/raw?" +
                new URLSearchParams({ entry: selected.id }).toString()
            )
          }
        />
      )}
    </section>
  )
}
