import { useRemote } from "@/hooks/useRemote"
import { useMessageTransactionTypes } from "@/hooks/useMessageTransactionTypes"
import { ordersApi } from "@/services/edi"
import { TransactionTypeBadge } from "@/components/edi/EdiStatusBadge"
export function EventTransactionType({
  partner,
  sourceId,
  direction,
}: {
  partner: string
  sourceId: string
  direction: string
}) {
  const eligible = direction === "IN" && /^[a-f0-9]{64}$/.test(sourceId)
  const log = useRemote(partner + ":" + sourceId, () =>
    eligible ? ordersApi.run(partner, sourceId) : Promise.resolve(null)
  )
  const types = [
    ...new Set(
      (log.data?.steps || []).flatMap((step) =>
        [...step.detail.matchAll(/ST01=([0-9]{3}(?:,[0-9]{3})*)/g)].flatMap(
          (match) => match[1].split(",")
        )
      )
    ),
  ]
  return (
    <div className="flex flex-wrap gap-1">
      {log.loading ? (
        <span className="muted">读取中</span>
      ) : !log.error && types.length ? (
        types.map((code) => <TransactionTypeBadge key={code} code={code} />)
      ) : (
        <span
          className="muted"
          title="已有执行日志未提供交易集类型；不根据AS2传输成功推测类型"
        >
          未识别
        </span>
      )}
    </div>
  )
}
export function DatabaseTransactionType({ messageNo }: { messageNo: string }) {
  const details = useMessageTransactionTypes([messageNo])
  const types = details.data?.[messageNo] ?? []
  return (
    <div className="flex flex-wrap gap-1">
      {details.loading ? (
        <span className="muted">读取中</span>
      ) : !details.error && types.length ? (
        types.map((code) => <TransactionTypeBadge key={code} code={code} />)
      ) : (
        <span className="muted">未识别</span>
      )}
    </div>
  )
}
