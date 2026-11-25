import { Badge } from "@workspace/ui/components/badge"
import type { Tone } from "@/types/edi"

const states: Record<string, [string, Tone]> = {
  FAILED: ["失败", "danger"],
  REJECTED: ["拒收", "danger"],
  BLOCKED: ["闸门拦截", "danger"],
  GUIDE_REJECTED: ["指南拒收", "danger"],
  ACK_REJECTED: ["997 拒收", "danger"],
  ACK_ACCEPTED_WITH_ERRORS: ["997 带错接受", "warn"],
  OPEN: ["待处理", "danger"],
  IN_PROGRESS: ["处理中", "warn"],
  RESOLVED: ["已解决", "ok"],
  IGNORED: ["已忽略", "neutral"],
  HELD: ["检查未通过", "warn"],
  PARSING: ["解析中", "info"],
  SENDING: ["发送中", "info"],
  SENT: ["已发送", "ok"],
  PUSHED: ["已推送", "ok"],
  ACKED: ["已确认", "ok"],
  PENDING_CONFIRM: ["待人工确认", "warn"],
  PENDING: ["待处理", "neutral"],
  RUNNING: ["执行中", "info"],
  DEAD: ["任务终止", "danger"],
  TIMEOUT: ["超时", "danger"],
  OK: ["正常", "ok"],
  WARNING: ["需关注", "warn"],
  INFO: ["提示", "info"],
  ACTIVE: ["使用中", "ok"],
  PARALLEL: ["并行期", "info"],
  MDN_VERIFIED: ["MDN验证通过", "ok"],
  RECEIVED: ["已接收", "ok"],
  DUPLICATE_RECEIVED: ["重复接收", "info"],
  RECEIVE_REJECTED: ["接收拒绝", "warn"],
  MDN_NEGATIVE: ["否定MDN", "danger"],
  SEND_FAILED: ["失败", "danger"],
  RECEIVE_FAILED: ["失败", "danger"],
  READY: ["待推送", "neutral"],
  PAUSED: ["待推送", "neutral"],
  DISPATCHING: ["推送中", "info"],
  SYNCED: ["已同步", "ok"],
  ERROR: ["同步失败", "danger"],
  UNCONFIRMED: ["结果待核对", "warn"],
  PARSED: ["已转换", "ok"],
  INVALID: ["校验失败", "danger"],
  SKIPPED: ["已跳过", "neutral"],
  CONFLICT: ["订单冲突", "warn"],
  WAITING_CONFIG: ["等待配置", "warn"],
  WAITING_WORKFLOW: ["工作流暂停", "warn"],
  PROCESSING_ERROR: ["执行异常", "danger"],
  SUCCESS: ["成功", "ok"],
  ATTENTION: ["需要核对", "warn"],
  WAITING: ["等待处理", "warn"],
  ENABLED: ["已启用", "ok"],
  DISABLED: ["已停用", "neutral"],
}

export function ediStatusLabel(status: string) {
  return states[status]?.[0] || status
}

export function EdiStatusBadge({
  status,
  text,
  tone,
}: {
  status?: string
  text?: string
  tone?: Tone
}) {
  const [label, color] = states[status || ""] || [status || "—", "neutral"]
  const t = tone || color
  return (
    <Badge variant="outline" className={`status status-${t}`}>
      <span className="status-dot" aria-hidden="true" />
      {text || label}
    </Badge>
  )
}

export function TransactionTypeBadge({ code }: { code: string }) {
  return (
    <Badge
      variant="secondary"
      className="transaction-code"
      title={
        (
          {
            850: "Purchase Order",
            855: "Order Acknowledgement",
            856: "ASN",
            846: "Inventory",
            860: "Purchase Order Change",
            865: "Change Acknowledgement",
            810: "Invoice",
            997: "Functional Acknowledgement",
          } as Record<string, string>
        )[code]
      }
    >
      {code}
    </Badge>
  )
}

export function DistributorBadge({ code }: { code: string }) {
  return (
    <span className="font-mono text-xs text-muted-foreground">{code}</span>
  )
}
