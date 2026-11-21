import type { Run } from "@/types/edi"
import { EdiStatusBadge } from "./EdiStatusBadge"
import { formatTime } from "@/components/common/Controls"
const names: Record<string, string> = {
  AS2: "AS2 接收与验签解密",
  X12: "X12 解析与校验",
  ROUTE_850: "识别850订单",
  MAP: "伙伴字段映射",
  JSON: "生成接口JSON",
  REST: "内部接口推送",
  SYSTEM: "系统执行异常",
}
export function ProcessingTimeline({ run }: { run: Run }) {
  return (
    <div>
      <p className="muted">
        {formatTime(run.timestamp)} · 工作流 v{run.revision}
      </p>
      <p className="font-mono text-xs break-all">{run.messageId}</p>
      <ol className="timeline">
        {run.steps.map((s, i) => (
          <li key={i}>
            <div className="toolbar">
              <strong>{names[s.node] || s.node}</strong>
              <EdiStatusBadge status={s.status} />
            </div>
            <p>{s.detail}</p>
          </li>
        ))}
      </ol>
      <p className="muted">
        日志来自实际执行记录；MDN、997 与内部接口结果需分别核对。
      </p>
    </div>
  )
}
