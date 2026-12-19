import { IncidentInsights } from "./IncidentInsights"
import { lazy, memo, Suspense, useEffect, useMemo, useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { useRemote } from "@/hooks/useRemote"
import { useAiHealth } from "@/hooks/usePrincipal"
import { monitoringApi } from "@/services/monitoring"
import { ordersApi } from "@/services/edi"
import {
  opsApi,
  reconcileApi,
  type CertificateScanResult,
} from "@/services/ops"
import { PageHeader } from "@/components/layout/PageHeader"
import { Feedback, Loading, formatTime } from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import type { OrderJob } from "@/types/edi"
import type { RuntimeMetrics } from "@/types/monitoring"
const Chart = lazy(() =>
  import("@/components/charts/OrderDistribution").then((m) => ({
    default: m.OrderDistribution,
  }))
)
const jobStates = [
  ["READY", "待推送"],
  ["PAUSED", "暂停"],
  ["DISPATCHING", "推送中"],
  ["SYNCED", "已同步"],
  ["ERROR", "失败"],
  ["UNCONFIRMED", "待核对"],
]
const metricFields: [string, string, string][] = [
  ["workerActive", "线程池正在执行", "当前进程"],
  ["workerQueue", "线程池等待任务", "当前进程"],
  ["workerQueueRemaining", "线程池剩余容量", "当前进程"],
  ["globalLimit", "全局并发上限", "配置"],
  ["partnerLimit", "伙伴并发上限", "配置"],
  ["dispatchActive", "占用全局槽位", "数据库租约"],
  ["oldestPendingAgeMs", "最老待推送任务等待", "ms，按状态更新时间"],
  ["finishedAttemptsLastMinute", "最近一分钟完成调用", "含成功和失败尝试"],
  ["as2.receiveCount", "AS2 接收计数", "本进程启动以来"],
  ["as2.receiveRejected", "AS2 接收拒绝计数", "本进程启动以来"],
  ["as2.receiveAvgMs", "AS2 接收平均耗时", "ms，含同步处理与回执"],
  ["as2.receiveMaxMs", "AS2 接收最大耗时", "ms，非 P95"],
  ["heapUsedBytes", "JVM 已使用堆", "bytes"],
]
const number = (v: number | undefined) =>
  v === undefined
    ? "—"
    : new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 2 }).format(v)
export function MonitoringPage({ dashboard = false }: { dashboard?: boolean }) {
  const metrics = useRemote("runtime-metrics", () => monitoringApi.metrics())
  const jobs = useRemote("recent-orders", () =>
    ordersApi.jobs(new URLSearchParams({ page: "1", size: "10" }))
  )
  const reconcileSummary = useRemote(
    dashboard ? "monitoring-reconcile:skip" : "monitoring-reconcile",
    () => (dashboard ? Promise.resolve(null) : reconcileApi.summary().catch(() => null))
  )
  const [slaRange, setSlaRange] = useState<"24h" | "7d" | "30d">("24h")
  const slaTrends = useRemote(
    dashboard ? "monitoring-sla:skip" : `monitoring-sla:${slaRange}`,
    () => (dashboard ? Promise.resolve(null) : monitoringApi.slaTrends(slaRange).catch(() => null))
  )
  const [updated, setUpdated] = useState("")
  const [refreshTick, setRefreshTick] = useState(0)
  const m: RuntimeMetrics = metrics.error ? {} : (metrics.data ?? {})
  const entries = jobStates.map(([status, label]) => ({
    label,
    count: jobs.data?.counts[status] ?? 0,
  }))
  const refresh = () => {
    metrics.refresh()
    jobs.refresh()
    reconcileSummary.refresh()
    slaTrends.refresh()
    setRefreshTick((t) => t + 1)
    setUpdated(new Date().toLocaleTimeString())
  }
  const columns: ColumnDef<OrderJob>[] = useMemo(() => [
    {
      accessorKey: "orderId",
      header: "订单号",
      cell: ({ row }) => (
        <a
          href={
            "#/order-sync?partner=" +
            encodeURIComponent(row.original.partnerCode) +
            "&query=" +
            encodeURIComponent(row.original.orderId)
          }
        >
          {row.original.orderId}
        </a>
      ),
    },
    { accessorKey: "partnerCode", header: "伙伴" },
    {
      accessorKey: "status",
      header: "同步状态",
      cell: ({ row }) => <EdiStatusBadge status={row.original.status} />,
    },
    {
      accessorKey: "detail",
      header: "处理信息",
      cell: ({ row }) => (
        <span className="break-words">{row.original.detail}</span>
      ),
    },
    {
      accessorKey: "timestamp",
      header: "更新时间",
      cell: ({ row }) => formatTime(row.original.timestamp),
    },
  ], [])
  if (dashboard)
    return (
      <OperationsOverview
        metrics={m}
        jobs={jobs.data?.items ?? []}
        counts={jobs.data?.counts}
        total={jobs.data?.total}
        loading={metrics.loading || jobs.loading}
        error={metrics.error || jobs.error}
        updated={updated}
        refresh={refresh}
        refreshTick={refreshTick}
        columns={columns}
      />
    )
  return (
    <div className="monitoring-workspace space-y-5">
      <PageHeader
        eyebrow="RUNTIME TELEMETRY"
        title="运行指标与队列"
        description={`当前数据库总量与进程快照 · 手动刷新${updated ? " · 最近请求 " + updated : ""}`}
        actions={
          <Button
            variant="outline"
            onClick={refresh}
            disabled={metrics.loading || jobs.loading}
          >
            刷新数据
          </Button>
        }
      />
      <Feedback error={metrics.error || jobs.error} />
      {metrics.loading || jobs.loading ? (
        <Loading />
      ) : (
        <div className="metrics">
          {[
            ["订单总量", jobs.data?.total, "所有伙伴，数据库当前订单"],
            [
              "已同步",
              jobs.data?.counts.SYNCED ?? (jobs.data ? 0 : undefined),
              "内部接口确认成功",
            ],
            [
              "失败 / 待核对",
              jobs.data
                ? (jobs.data.counts.ERROR ?? 0) +
                  (jobs.data.counts.UNCONFIRMED ?? 0)
                : undefined,
              "不能自动重发待核对订单",
            ],
            ["线程池等待", m.workerQueue, "当前进程队列"],
            [
              "JVM 堆（MiB）",
              m.heapUsedBytes === undefined
                ? undefined
                : m.heapUsedBytes / 1024 / 1024,
              "当前堆使用量",
            ],
          ].map(([label, value, hint]) => (
            <section className="surface metric" key={String(label)}>
              <span>{label}</span>
              <strong>{number(value as number | undefined)}</strong>
              <span>{hint}</span>
            </section>
          ))}
        </div>
      )}
      {reconcileSummary.data && (
        <section className="surface flex flex-wrap items-center justify-between gap-3 text-sm">
          <div>
            <strong>全链路对账状态</strong>
            <span className="muted ml-3">
              未关闭差异 {reconcileSummary.data.openTotal}（超时未回{" "}
              {reconcileSummary.data.overdueCount} · 数量/金额/997 差异{" "}
              {reconcileSummary.data.mismatchCount}）
            </span>
          </div>
          <a href="#/exceptions?tab=reconcile" className="text-link text-xs">
            前往对账核销 →
          </a>
        </section>
      )}
      {!dashboard &&
        slaTrends.data &&
        typeof slaTrends.data.successRatePct === "number" &&
        Array.isArray(slaTrends.data.buckets) && (
        <section className="surface space-y-4">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <h2>运营 SLA 历史趋势</h2>
              <p className="muted text-xs">
                基于聚合表按{slaTrends.data.granularity === "day" ? "天" : "小时"}统计 · 成功率{" "}
                {slaTrends.data.successRatePct.toFixed(2)}%
              </p>
            </div>
            <div className="flex gap-1">
              {(["24h", "7d", "30d"] as const).map((r) => (
                <Button
                  key={r}
                  size="sm"
                  variant={slaRange === r ? "default" : "outline"}
                  onClick={() => setSlaRange(r)}
                >
                  {r}
                </Button>
              ))}
            </div>
          </div>
          <div className="metrics">
            <div className="metric">
              <span>周期报文总量</span>
              <strong>{number(slaTrends.data.totalCount)}</strong>
              <span>{slaTrends.data.range} 窗口</span>
            </div>
            <div className="metric">
              <span>SLA 成功率</span>
              <strong>{slaTrends.data.successRatePct.toFixed(2)}%</strong>
              <span>成功 {number(slaTrends.data.successCount)}</span>
            </div>
            <div className="metric">
              <span>通信失败</span>
              <strong>{number(slaTrends.data.failedCount)}</strong>
              <span>含拒收与 MDN 负回执</span>
            </div>
            <div className="metric">
              <span>待核对（UNCONFIRMED）</span>
              <strong>{number(slaTrends.data.unconfirmedCount)}</strong>
              <span>需人工核对</span>
            </div>
          </div>
          {slaTrends.data.buckets.length > 0 ? (
            <div className="flex h-24 items-end gap-1 overflow-x-auto pt-2">
              {(() => {
                const max = Math.max(
                  1,
                  ...slaTrends.data.buckets.map((b) => b.totalCount)
                )
                return slaTrends.data.buckets.map((b) => {
                  const pct = Math.max(8, Math.round((b.totalCount / max) * 100))
                  const label = new Date(b.bucketStartMs).toLocaleString("zh-CN", {
                    month: "2-digit",
                    day: "2-digit",
                    ...(slaTrends.data?.granularity === "hour"
                      ? { hour: "2-digit" }
                      : {}),
                  })
                  return (
                    <div
                      key={b.bucketStartMs}
                      className="flex min-w-6 flex-1 flex-col items-center gap-1"
                      title={`${label} · 总计 ${b.totalCount} · 成功 ${b.successCount} · 失败 ${b.failedCount} · 待核对 ${b.unconfirmedCount}`}
                    >
                      <div
                        className={`w-full rounded-sm ${
                          b.failedCount > 0 || b.unconfirmedCount > 0
                            ? "bg-amber-500/80"
                            : "bg-primary/80"
                        }`}
                        style={{ height: `${pct}%` }}
                      />
                    </div>
                  )
                })
              })()}
            </div>
          ) : (
            <p className="muted text-xs">当前时间窗口暂无聚合报文记录</p>
          )}
        </section>
      )}
      {dashboard && (
        <div className="two-cols">
          <section className="surface">
            <h2>订单状态分布</h2>
            {jobs.loading ? (
              <Loading />
            ) : jobs.error ? (
              <Feedback error={jobs.error} />
            ) : jobs.data?.total ? (
              <Suspense fallback={<div className="chart"><Loading /></div>}>
                <Chart entries={entries} />
              </Suspense>
            ) : (
              <p className="empty">暂无订单数据</p>
            )}
          </section>
          <section className="surface">
            <h2>需要关注</h2>
            {["ERROR", "UNCONFIRMED"].map((status) => (
              <div className="section-title" key={status}>
                <EdiStatusBadge status={status} />{" "}
                {number(
                  jobs.data ? (jobs.data.counts[status] ?? 0) : undefined
                )}
                <p>
                  <a href="#/order-sync">查看订单并按状态筛选 →</a>
                </p>
              </div>
            ))}
            <a href="#/monitoring">查看运行指标 →</a>
          </section>
        </div>
      )}
      {!dashboard && (
        <section className="surface">
          <h2>数据库任务与接收队列</h2>
          <div className="metrics">
            {Object.entries(m)
              .filter(
                ([key]) => key.startsWith("jobs.") || key.startsWith("inbox.")
              )
              .map(([key, value]) => (
                <div className="metric" key={key}>
                  <span>
                    {key.startsWith("jobs.") ? "订单任务" : "接收队列"}
                  </span>
                  <strong>{number(value)}</strong>
                  <EdiStatusBadge status={key.split(".")[1]} />
                </div>
              ))}
          </div>
        </section>
      )}
      {!dashboard && (
        <section className="surface">
          <h2>运行指标</h2>
          <DataTable
            label="真实运行指标"
            rows={metricFields.map(([key, label, scope]) => ({
              key,
              label,
              scope,
              value: number(m[key]),
            }))}
            loading={metrics.loading}
            columns={[
              { accessorKey: "label", header: "指标" },
              { accessorKey: "value", header: "当前值" },
              { accessorKey: "scope", header: "统计口径" },
              { accessorKey: "key", header: "后端字段" },
            ]}
          />
        </section>
      )}
      {dashboard && (
        <section className="surface">
          <div className="section-head">
            <h2>最近订单任务</h2>
            <a href="#/order-sync">查看全部订单 →</a>
          </div>
          <DataTable
            rows={jobs.data?.items ?? []}
            columns={columns}
            loading={jobs.loading}
            label="最近10条订单任务"
          />
        </section>
      )}
    </div>
  )
}

const OperationsOverview = memo(function OperationsOverview({
  metrics: m,
  jobs,
  counts,
  total,
  loading,
  error,
  updated,
  refresh,
  refreshTick,
  columns,
}: {
  metrics: RuntimeMetrics
  jobs: OrderJob[]
  counts?: Record<string, number>
  total?: number
  loading: boolean
  error?: string
  updated: string
  refresh: () => void
  refreshTick: number
  columns: ColumnDef<OrderJob>[]
}) {
  const aiHealth = useAiHealth()
  const [openExceptions, setOpenExceptions] = useState<number | null>(null)
  const [certReport, setCertReport] = useState<CertificateScanResult | null>(
    null
  )

  useEffect(() => {
    let alive = true
    opsApi
      .exceptions({ status: "OPEN", page: 1, size: 1 })
      .then((res) => {
        if (alive && res && typeof res.total === "number") {
          setOpenExceptions(res.total)
        }
      })
      .catch(() => {
        // 局部测试或无权限时静默跳过
      })
    opsApi
      .certificateExpiry()
      .then((res) => {
        if (alive && res && typeof res.totalCertificates === "number") {
          setCertReport(res)
        }
      })
      .catch(() => {
        // 非 SYSTEM_ADMIN 或未开启时静默跳过
      })
    return () => {
      alive = false
    }
  }, [refreshTick])

  const attention = counts
    ? (counts.ERROR ?? 0) + (counts.UNCONFIRMED ?? 0)
    : undefined
  const stats = [
    ["订单总量", total, "数据库当前订单", "M4 5h16v14H4z M8 9h8 M8 13h5"],
    [
      "已同步",
      counts ? (counts.SYNCED ?? 0) : undefined,
      "内部接口确认成功",
      "m5 12 4 4 10-10",
    ],
    [
      "失败 / 待核对",
      attention,
      "需关注的订单任务",
      "M12 8v5 M12 16h.01 M12 3 2 21h20z",
    ],
    [
      "线程池等待",
      m.workerQueue,
      "当前进程队列",
      "M12 8v4l3 2 M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0",
    ],
  ] as const
  const entries = jobStates.map(([status, label]) => ({
    label,
    count: counts?.[status] ?? 0,
  }))

  const certUrgent = certReport
    ? certReport.expiredCount + certReport.within1dCount + certReport.within7dCount
    : 0
  const certWarning30d = certReport ? certReport.within30dCount : 0
  const aiStateLabel = !aiHealth
    ? "检测中"
    : aiHealth.state === "AI_ON"
      ? "AI 在线"
      : aiHealth.state === "AI_OFF"
        ? "规则模式"
        : aiHealth.state === "HALF_OPEN"
          ? "恢复探测"
          : "已降级"
  const aiTone = !aiHealth
    ? "neutral"
    : aiHealth.state === "AI_ON"
      ? "ok"
      : aiHealth.state === "AI_OFF"
        ? "neutral"
        : "warn"

  return (
    <div className="operations-overview">
      <PageHeader
        eyebrow="EDI CONTROL PLANE"
        title="运行概览"
        description="集中监控订单同步、AS2 通信、异常中心、证书到期防线与 AI 治理状态。"
        actions={
          <>
            <span className="muted text-xs">
              {updated ? "最近请求 " + updated : "当前快照"}
            </span>
            <Button
              className="refresh-button"
              disabled={loading}
              onClick={refresh}
            >
              <svg
                viewBox="0 0 20 20"
                fill="none"
                stroke="currentColor"
                strokeWidth="1.5"
                aria-hidden="true"
              >
                <path d="M16 6V2m0 4h-4M4 14v4m0-4h4M15.5 6A6.5 6.5 0 0 0 4 5m.5 9A6.5 6.5 0 0 0 16 15" />
              </svg>
              {loading ? "正在刷新" : "刷新数据"}
            </Button>
          </>
        }
      />
      <Feedback error={error} />
      <div className="overview-grid">
        <div className="overview-primary">
          <div className="overview-stats">
            {stats.map(([label, value, hint, path], i) => (
              <section className={"stat-card" + (label === "失败 / 待核对" && Number(value) > 0 ? " stat-attention" : "")} key={label}>
                <div className="stat-heading">
                  <span>{label}</span>
                  <span className={"stat-icon stat-icon-" + i}>
                    <svg
                      viewBox="0 0 24 24"
                      fill="none"
                      stroke="currentColor"
                      strokeWidth="1.5"
                      aria-hidden="true"
                    >
                      <path d={path} />
                    </svg>
                  </span>
                </div>
                <strong>{loading ? "—" : number(value)}</strong>
                <small>{hint}</small>
              </section>
            ))}
          </div>

          <section
            className="ops-guardrails-strip"
            aria-label="运维防线与治理态势"
          >
            <a
              href="#/exceptions"
              className={
                "guardrail-card" +
                (openExceptions && openExceptions > 0 ? " tone-danger" : "")
              }
            >
              <div className="guardrail-head">
                <span className="guardrail-title">统一异常中心</span>
                <EdiStatusBadge
                  status={
                    openExceptions === null
                      ? "PENDING"
                      : openExceptions > 0
                        ? "OPEN"
                        : "OK"
                  }
                  text={
                    openExceptions === null
                      ? "待载入"
                      : openExceptions > 0
                        ? "需处置"
                        : "零堆积"
                  }
                />
              </div>
              <div className="guardrail-metric-row">
                <span className="guardrail-value">
                  {openExceptions === null
                    ? "—"
                    : `${openExceptions.toLocaleString("zh-CN")} 笔`}
                </span>
              </div>
              <div className="guardrail-foot">
                <span>确定性处置手册 · 安全幂等重放</span>
                <span className="guardrail-link-hint">处理 →</span>
              </div>
            </a>

            <a
              href="#/alerts"
              className={
                "guardrail-card" +
                (certReport && certReport.expiredCount > 0
                  ? " tone-danger"
                  : certUrgent > 0
                    ? " tone-warn"
                    : "")
              }
            >
              <div className="guardrail-head">
                <span className="guardrail-title">AS2 证书防线</span>
                <EdiStatusBadge
                  tone={
                    !certReport
                      ? "neutral"
                      : certReport.expiredCount > 0
                        ? "danger"
                        : certUrgent > 0 || certWarning30d > 0
                          ? "warn"
                          : "ok"
                  }
                  text={
                    !certReport
                      ? "管理员可见"
                      : certReport.expiredCount > 0
                        ? `${certReport.expiredCount} 张过期`
                        : certUrgent > 0
                          ? `${certUrgent} 张临期`
                          : certWarning30d > 0
                            ? `${certWarning30d} 张近30天`
                            : "全部有效"
                  }
                />
              </div>
              <div className="guardrail-metric-row">
                <span className="guardrail-value">
                  {certReport
                    ? `${certReport.totalCertificates} 张证书`
                    : "—"}
                </span>
              </div>
              <div className="guardrail-foot">
                <span>
                  {certReport
                    ? `30天内预警 ${certWarning30d} 张`
                    : "每日自动巡检 + 钉钉防轰炸"}
                </span>
                <span className="guardrail-link-hint">巡检 →</span>
              </div>
            </a>

            <a
              href="#/ai-settings"
              className={
                "guardrail-card" + (aiTone === "warn" ? " tone-warn" : "")
              }
            >
              <div className="guardrail-head">
                <span className="guardrail-title">AI 治理网关</span>
                <EdiStatusBadge tone={aiTone} text={aiStateLabel} />
              </div>
              <div className="guardrail-metric-row">
                <span className="guardrail-value">
                  {aiHealth
                    ? `${aiHealth.dailyTokensUsed.toLocaleString("zh-CN")} tok`
                    : "—"}
                </span>
              </div>
              <div className="guardrail-foot">
                <span>
                  {aiHealth
                    ? `日配额 ${aiHealth.dailyTokenBudget.toLocaleString("zh-CN")}`
                    : "AI 可选增强 · 断网不阻断 EDI"}
                </span>
                <span className="guardrail-link-hint">网关 →</span>
              </div>
            </a>
          </section>
          <div className="overview-charts">
            <section className="surface">
              <div className="panel-heading">
                <h2>订单状态分布</h2>
                <span className="panel-meta">全部伙伴</span>
              </div>
              {loading ? (
                <Loading />
              ) : !counts ? (
                <p className="empty">数据暂不可用</p>
              ) : total ? (
                <Suspense fallback={<div className="chart"><Loading /></div>}>
                  <Chart entries={entries} />
                </Suspense>
              ) : (
                <p className="empty">暂无订单数据</p>
              )}
              <div className="panel-footnote">数据库当前总量</div>
            </section>
            <section className="surface runtime-health">
              <div className="panel-heading">
                <h2>通信与处理</h2>
                <a href="#/monitoring">更多指标 →</a>
              </div>
              {[
                ["AS2 接收", m["as2.receiveCount"], "次"],
                ["接收平均耗时", m["as2.receiveAvgMs"], "ms"],
                ["执行任务", m.workerActive, "个"],
                ["全局并发上限", m.globalLimit, "个"],
                ["伙伴并发上限", m.partnerLimit, "个"],
                [
                  "JVM 堆",
                  m.heapUsedBytes === undefined
                    ? undefined
                    : m.heapUsedBytes / 1024 / 1024,
                  "MiB",
                ],
              ].map(([label, value, unit]) => (
                <div className="health-row" key={String(label)}>
                  <span>{label}</span>
                  <strong>
                    {number(value as number | undefined)} <small>{unit}</small>
                  </strong>
                </div>
              ))}
              <div className="panel-footnote">
                进程快照 · AS2 计数重启后归零
              </div>
            </section>
          </div>
          <section className="surface recent-tasks">
            <div className="panel-heading">
              <h2>最近订单任务</h2>
              <a href="#/order-sync">查看全部 →</a>
            </div>
            <DataTable
              label="最近10条订单任务"
              showLabel={false}
              rows={jobs}
              columns={columns}
              loading={loading}
            />
          </section>
        </div>
        <IncidentInsights />
      </div>
    </div>
  )
})
