import { ackLabels } from "@/components/edi/FunctionalAck"
import { PartnerProtocolForm } from "./PartnerProtocolForm"
import { PartnerResources } from "./PartnerResources"
import { useState } from "react"
import { useRemote, useAction } from "@/hooks/useRemote"
import { x12Api } from "@/services/edi"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Feedback, Loading } from "@/components/common/Controls"
import type { X12Configuration } from "@/types/edi"
export function X12Panel({
  code,
  onSaved,
}: {
  code: string
  onSaved?: () => void
}) {
  const config = useRemote(code, () => x12Api.config(code))
  const records = useRemote(code, () => x12Api.records(code), {
    pollIntervalMs: 5000,
  })
  const action = useAction()
  const [draft, setDraft] = useState<X12Configuration | null>(null)
  if (config.loading) return <Loading />
  const value = draft || config.data
  if (!value) return <Feedback error={config.error || "无法读取X12配置"} />
  const change = (next: Partial<X12Configuration>) =>
    setDraft({ ...value, ...next })
  return (
    <section className="space-y-6">
      <PartnerProtocolForm code={code} scope="x12" onSaved={onSaved} />
      <PartnerResources
        code={code}
        kind="rules"
        onResourceChanged={() => config.refresh()}
      />
      <Feedback
        error={action.error || config.error || records.error}
        notice={action.notice}
      />
      <div className="space-y-4 rounded border p-5">
        <h3 className="section-title">997 功能回执</h3>
        <label className="flex items-start gap-3">
          <input
            className="mt-1"
            type="checkbox"
            checked={value.autoReply997}
            onChange={(e) => change({ autoReply997: e.target.checked })}
          />
          <span>
            <span className="font-medium">自动回复 997 ACK</span>
            <span className="muted mt-1 block">
              收到业务报文并通过 X12 信封校验后，后台生成 997，通过该伙伴的 AS2
              配置发送。收到 997 不再回复 997。
            </span>
          </span>
        </label>
        <label className="flex items-start gap-3">
          <input
            className="mt-1"
            type="checkbox"
            checked={value.require997}
            onChange={(e) => change({ require997: e.target.checked })}
          />
          <span>
            <span className="font-medium">要求对方回复 997 ACK</span>
            <span className="muted mt-1 block">
              发送业务报文时记录待回执状态，并关联对方返回的
              997。需双方约定，不修改 ISA14，不替代 MDN。
            </span>
          </span>
        </label>
        <label className="block max-w-xs">
          <span className="mb-2 block text-sm font-medium">
            等待 997 超时（分钟）
          </span>
          <Input
            type="number"
            min={1}
            max={10080}
            value={value.ackTimeoutMinutes}
            onChange={(e) =>
              change({ ackTimeoutMinutes: Number(e.target.value) })
            }
          />
        </label>
        <p className="muted">仅接受合法 004010 报文；结果不确定时不自动重发。</p>
        <div className="border-t pt-4">
          <Button
            disabled={action.busy}
            onClick={() =>
              action.run(
                async () => {
                  const saved = await x12Api.save(code, value)
                  setDraft(saved)
                  config.refresh()
                },
                "X12配置已保存",
                { toast: true }
              )
            }
          >
            保存 X12 配置
          </Button>
        </div>
      </div>
      <div className="space-y-3">
        <div className="flex items-center justify-between">
          <h3 className="section-title">997 回执记录</h3>
          <Button variant="outline" onClick={records.refresh}>
            刷新回执记录
          </Button>
        </div>
        {records.data?.length ? (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm">
              <thead>
                <tr className="border-b">
                  <th className="p-3">状态</th>
                  <th className="p-3">处理信息</th>
                  <th className="p-3">时间</th>
                </tr>
              </thead>
              <tbody>
                {records.data.map((r) => (
                  <tr className="border-b" key={r.id}>
                    <td className="p-3 whitespace-nowrap">
                      {(
                        {
                          READY: "待处理",
                          PROCESSING: "处理中",
                          ACK_SENT: "997已发送",
                          ACK_MATCHED: "997已关联",
                          ACK_RECEIVED: "997已接受",
                          WAITING_997: "等待997",
                          ACK_TIMEOUT: "等待超时",
                          ACK_ERROR: "处理失败",
                          ACK_SKIPPED: "已跳过",
                          UNCONFIRMED: "结果待核对",
                        } as Record<string, string>
                      )[r.status] ||
                        ackLabels[r.status] ||
                        r.status}
                    </td>
                    <td className="max-w-lg p-3 break-words">
                      {r.detail}
                      <span className="muted mt-1 block font-mono text-xs">
                        关联记录：{r.sourceId}
                      </span>
                    </td>
                    <td className="p-3 whitespace-nowrap">
                      {new Date(r.updatedAt).toLocaleString()}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        ) : (
          <p className="empty">
            暂无回执记录，开启后仅处理新收到或新发送的报文。
          </p>
        )}
      </div>
    </section>
  )
}
