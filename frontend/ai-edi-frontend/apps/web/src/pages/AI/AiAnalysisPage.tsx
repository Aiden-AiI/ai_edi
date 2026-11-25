import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Choice,
  Field,
  Feedback,
  Loading,
  formatTime,
} from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { goPartner } from "@/hooks/useRoute"
import { partnersApi } from "@/services/edi"
import { workbenchApi, type AiScope, type LogResult } from "@/services/ai"
import { LogEvidence } from "./LogConnectorPanel"
import { AnalysisReport } from "./AnalysisReport"
import { PageHeader } from "@/components/layout/PageHeader"
export function AiAnalysisPage({ partner }: { partner: string }) {
  const [range, setRange] = useState(24),
    [order, setOrder] = useState(""),
    [type, setType] = useState(""),
    [page, setPage] = useState(1),
    [clock, setClock] = useState(() => Date.now()),
    [analysisId, setAnalysisId] = useState(""),
    [logs, setLogs] = useState<LogResult>()
  const scope: AiScope = {
    partner,
    start: clock - range * 3600000,
    end: clock,
    type,
    order,
    page,
    size: 20,
  }
  const remote = useRemote(
      JSON.stringify(scope),
      () =>
        workbenchApi.activity({
          ...scope,
          start: Date.now() - range * 3600000,
          end: Date.now(),
        }),
      { pollIntervalMs: 15000 }
    ),
    partners = useRemote("partners", partnersApi.list),
    action = useAction()
  const recent = useRemote(
    partner + "-recent-analyses",
    () => workbenchApi.analyses(partner),
    { pollIntervalMs: 15000 }
  )
  const analysis = useRemote(
    analysisId +
      (recent.data?.[0]?.id || "") +
      (recent.data?.[0]?.updatedAt || ""),
    () =>
      analysisId
        ? workbenchApi.analysis(analysisId)
        : Promise.resolve(recent.data?.[0] || null),
    { pollIntervalMs: analysisId || recent.data?.[0]?.id ? 3000 : 0 }
  )
  const data = remote.data
  return (
    <div className="ai-analysis-workspace">
      <PageHeader
        eyebrow="AI INTELLIGENCE · ACTIVITY EVIDENCE"
        title="AI 分析"
        description="按伙伴与时间窗聚合真实收发证据，支持 AI 总结及无模型时的确定性规则聚合摘要。"
        actions={
          <div className="flex gap-2">
            <Button
              variant="outline"
              onClick={() => {
                setClock(Date.now())
                remote.refresh()
              }}
            >
              刷新
            </Button>
            <Button
              disabled={action.busy || !data}
              onClick={() =>
                void action.run(async () => {
                  const run = await workbenchApi.analyze(data?.scope || scope)
                  setAnalysisId(run.id)
                }, "分析任务已创建")
              }
            >
              分析当前范围
            </Button>
          </div>
        }
      />
      <div className="order-filters">
        <Choice
          label="交易伙伴"
          value={partner}
          options={[
            ["", "全部交易伙伴"],
            ...(partners.data || []).map(
              (p) =>
                [p.partnerCode, p.partnerName + " · " + p.partnerCode] as [
                  string,
                  string,
                ]
            ),
          ]}
          onChange={(v) => goPartner("ai-analysis", v)}
        />
        <Choice
          label="时间范围"
          value={String(range)}
          options={[
            ["1", "近1小时"],
            ["24", "近24小时"],
            ["168", "近7天"],
          ]}
          onChange={(v) => {
            setRange(Number(v))
            setPage(1)
            setClock(Date.now())
          }}
        />
        <Choice
          label="报文类型"
          value={type}
          options={[["", "全部类型"], "850", "855", "856", "846", "860", "997"]}
          onChange={(v) => {
            setType(v)
            setPage(1)
          }}
        />
        <Field label="订单号">
          <Input
            type="search"
            value={order}
            placeholder="输入完整订单号"
            onChange={(e) => {
              setOrder(e.target.value)
              setPage(1)
            }}
          />
        </Field>
      </div>
      <Feedback error={remote.error || action.error || analysis.error} />
      {data && !data.indexComplete && (
        <p className="text-sm text-amber-700">
          {data.indexError || "历史事件索引回填中，统计尚未完整"}
        </p>
      )}
      <div className="ai-stat-strip">
        {[
          ["接收次数", data?.incoming],
          ["发送记录", data?.outgoing],
          ["额外重复接收", data?.duplicateReceipts],
          ["HTTP同步失败", data?.httpErrors],
          ["结果待核对", data?.unconfirmed],
        ].map(([label, value]) => (
          <div key={String(label)}>
            <span>{label}</span>
            <strong>{value ?? "—"}</strong>
          </div>
        ))}
      </div>
      <div className="ai-analysis-grid">
        <div className="min-w-0 space-y-5">
          <section className="surface">
            <h3 className="mb-3 font-semibold">重复接收分组</h3>
            <div className="overflow-auto">
              <table className="ai-evidence-table">
                <thead>
                  <tr>
                    <th>伙伴 / 分组</th>
                    <th>总次数</th>
                    <th>额外重复</th>
                    <th>Message-ID数</th>
                    <th>最近接收</th>
                  </tr>
                </thead>
                <tbody>
                  {data?.duplicates.map((d) => (
                    <tr key={d.kind + d.partner + d.reference}>
                      <td>
                        <strong>{d.partner}</strong>
                        <p>
                          {d.kind === "MESSAGE_ID"
                            ? "相同 Message-ID 重试"
                            : d.kind === "CONTENT"
                              ? "相同内容重新发送"
                              : "同订单不同内容，需核对变更"}
                        </p>
                        <code className="text-xs break-all">{d.reference}</code>
                      </td>
                      <td>{d.receipts}</td>
                      <td>{d.extra}</td>
                      <td>{d.messageIds}</td>
                      <td>{formatTime(d.last)}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
            {data && !data.duplicates.length && (
              <p className="py-3 text-sm text-muted-foreground">
                当前范围没有重复组。
              </p>
            )}
          </section>
          <section className="surface">
            <h3 className="mb-3 font-semibold">订单与接口结果</h3>
            <div className="overflow-auto">
              <table className="ai-evidence-table">
                <thead>
                  <tr>
                    <th>订单</th>
                    <th>伙伴</th>
                    <th>HTTP结果</th>
                    <th>证据</th>
                  </tr>
                </thead>
                <tbody>
                  {data?.orders.map((j) => (
                    <tr key={j.id}>
                      <td>
                        <a
                          href={
                            "#/order-sync?partner=" +
                            encodeURIComponent(j.partnerCode) +
                            "&query=" +
                            encodeURIComponent(j.orderId)
                          }
                        >
                          {j.orderId}
                        </a>
                      </td>
                      <td>{j.partnerCode}</td>
                      <td>
                        {j.status}
                        <p>{j.detail}</p>
                      </td>
                      <td>
                        <Button
                          size="sm"
                          variant="outline"
                          disabled={action.busy}
                          onClick={() =>
                            void action.run(async () => {
                              const t = Date.parse(j.timestamp)
                              setLogs(
                                await workbenchApi.logs(
                                  j.orderId,
                                  Math.max(0, t - 300000),
                                  Math.min(Date.now(), t + 1800000)
                                )
                              )
                            }, "日志查询完成")
                          }
                        >
                          查内部日志
                        </Button>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          </section>
          <section className="surface">
            <div className="mb-3 flex justify-between">
              <h3 className="font-semibold">收发记录 · {data?.total ?? 0}</h3>
              <span className="text-xs text-muted-foreground">
                每次传输独立记录
              </span>
            </div>
            {remote.loading && !data ? (
              <Loading />
            ) : (
              <div className="overflow-auto">
                <table className="ai-evidence-table">
                  <thead>
                    <tr>
                      <th>时间 / 伙伴</th>
                      <th>方向</th>
                      <th>状态</th>
                      <th>Message-ID</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data?.events.map((e) => (
                      <tr key={e.id}>
                        <td>
                          {formatTime(e.timestamp)}
                          <p>{e.partnerCode}</p>
                        </td>
                        <td>{e.direction}</td>
                        <td>{e.status}</td>
                        <td className="max-w-72 text-xs break-all">
                          {e.messageId || "未生成"}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
            <div className="mt-4 flex justify-end gap-3">
              <Button
                variant="outline"
                disabled={page === 1}
                onClick={() => setPage((p) => p - 1)}
              >
                上一页
              </Button>
              <span>第 {page} 页</span>
              <Button
                variant="outline"
                disabled={!data || page * 20 >= data.total}
                onClick={() => setPage((p) => p + 1)}
              >
                下一页
              </Button>
            </div>
          </section>
        </div>
        <aside className="space-y-5">
          <section className="surface">
            <h3 className="mb-3 font-semibold">分析与证据</h3>
            {analysis.data ? (
              <>
                <p className="mb-3 text-xs text-muted-foreground">
                  {analysis.data.status} · {formatTime(analysis.data.updatedAt)}
                  <br />
                  {analysis.data.scope.partner || "全部伙伴"} ·{" "}
                  {formatTime(
                    new Date(analysis.data.scope.start).toISOString()
                  )}{" "}
                  —{" "}
                  {formatTime(new Date(analysis.data.scope.end).toISOString())}
                </p>
                <Feedback error={analysis.data.error} />
                <div className="mb-4 rounded border bg-muted/40 px-3 py-2 text-xs leading-5">
                  接口当前状态以左侧记录为准。历史失败与日志只是对应尝试的证据，OMS最终结果仍需核对；AI解读不会修改订单状态。
                </div>
                <AnalysisReport
                  text={analysis.data.text || "任务已排队，正在生成分析。"}
                />
                {analysis.data.evidence?.map((item, index) => (
                  <details
                    className="mt-4 border-t pt-3"
                    key={item.orderId + index}
                  >
                    <summary className="cursor-pointer text-sm">
                      ORDER-{index + 1} · {item.orderId} · 日志证据
                    </summary>
                    <div className="mt-3">
                      <LogEvidence result={item} />
                    </div>
                  </details>
                ))}
              </>
            ) : (
              <p className="text-sm text-muted-foreground">
                选择范围后开始分析。统计由数据库计算，AI依据脱敏证据解释。
              </p>
            )}
          </section>
          {logs && (
            <section className="surface">
              <h3 className="mb-3 font-semibold">{logs.orderId} · 内部日志</h3>
              <LogEvidence result={logs} />
            </section>
          )}
          <a className="block text-sm" href="#/ai-chat">
            在 AI 对话中查询订单 →
          </a>
        </aside>
      </div>
    </div>
  )
}
