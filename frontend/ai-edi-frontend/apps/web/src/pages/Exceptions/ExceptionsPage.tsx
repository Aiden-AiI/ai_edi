import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Choice,
  Feedback,
  Field,
  formatTime,
} from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { PageHeader } from "@/components/layout/PageHeader"
import { ReconcilePanel } from "./ReconcilePanel"
import { useAction, useRemote } from "@/hooks/useRemote"
import { useRoute } from "@/hooks/useRoute"
import {
  opsApi,
  type ContextualDiagnosisView,
  type ExceptionCase,
  type ExceptionDetailView,
  type ExceptionStatus,
} from "@/services/ops"

const STATUS_OPTIONS: [string, string][] = [
  ["", "全部状态"],
  ["OPEN", "待处理 (OPEN)"],
  ["IN_PROGRESS", "处理中 (IN_PROGRESS)"],
  ["RESOLVED", "已解决 (RESOLVED)"],
  ["IGNORED", "已忽略 (IGNORED)"],
]

const UPDATE_STATUS_OPTIONS: [ExceptionStatus, string][] = [
  ["OPEN", "待处理 (OPEN)"],
  ["IN_PROGRESS", "处理中 (IN_PROGRESS)"],
  ["RESOLVED", "已解决 (RESOLVED)"],
  ["IGNORED", "已忽略 (IGNORED)"],
]

const DOC_OPTIONS: [string, string][] = [
  ["", "全部单据"],
  ["850", "850 采购订单"],
  ["846", "846 库存同步"],
  ["855", "855 订单确认"],
  ["856", "856 发货通知"],
  ["810", "810 发票"],
  ["997", "997 功能回执"],
  ["AS2", "AS2 传输层"],
]

const STATUS_STYLES: Record<string, string> = {
  OPEN: "bg-rose-50 text-rose-700 border-rose-200",
  IN_PROGRESS: "bg-amber-50 text-amber-800 border-amber-200",
  RESOLVED: "bg-emerald-50 text-emerald-700 border-emerald-200",
  IGNORED: "bg-slate-100 text-slate-600 border-slate-200",
}

const SEVERITY_STYLES: Record<string, string> = {
  CRITICAL: "bg-rose-600 text-white border-rose-700",
  ERROR: "bg-amber-50 text-amber-800 border-amber-200",
}

function formatEpoch(ms: number | null | undefined): string {
  if (!ms || Number.isNaN(ms)) return "—"
  return formatTime(new Date(ms).toISOString())
}

function createIdempotencyKey(caseId: string): string {
  const shortId = caseId.replace(/[^A-Za-z0-9]/g, "").slice(0, 12) || "case"
  const suffix =
    typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
      ? crypto.randomUUID().slice(0, 8)
      : Math.random().toString(36).slice(2, 10)
  return `replay-${shortId}-${Date.now()}-${suffix}`
}

function ExceptionDetailDrawer({
  detail,
  onMutated,
}: {
  detail: ExceptionDetailView
  onMutated: (msg: string) => void
}) {
  const { item, playbook, replays, aiDiagnosisAvailable } = detail
  const [editStatus, setEditStatus] = useState<ExceptionStatus>(item.status)
  const [assignee, setAssignee] = useState(item.assignee || "")
  const [resolutionNote, setResolutionNote] = useState(item.resolutionNote || "")
  const [replayKey, setReplayKey] = useState(() => createIdempotencyKey(item.id))
  const [replayReason, setReplayReason] = useState("")
  const [replayConfirmed, setReplayConfirmed] = useState(false)
  const [diagnosis, setDiagnosis] = useState<ContextualDiagnosisView | null>(null)

  const statusAction = useAction()
  const replayAction = useAction()
  const diagAction = useAction()

  const handleDiagnose = () =>
    void diagAction.run(async () => {
      const res = await opsApi.diagnoseException(item.id)
      setDiagnosis(res)
    }, "上下文根因诊断已生成")

  const handleUpdateStatus = () =>
    void statusAction.run(async () => {
      const saved = await opsApi.updateException(item.id, {
        status: editStatus,
        assignee: assignee.trim(),
        resolutionNote: resolutionNote.trim(),
      })
      onMutated(`异常单已更新为 ${saved.status}`)
    }, "处置状态已保存")

  const handleSafeReplay = () =>
    void replayAction.run(async () => {
      if (!replayConfirmed) {
        throw new Error("请先勾选人工核对确认后再执行安全重放")
      }
      if (replayReason.trim().length < 3) {
        throw new Error("请填写至少 3 个字的重放原因")
      }
      const res = await opsApi.replayException(item.id, {
        idempotencyKey: replayKey.trim(),
        reason: replayReason.trim(),
        confirmed: true,
      })
      if (res.deduplicated) {
        onMutated(`命中幂等键 ${res.audit.idempotencyKey}，已返回历史重放结果`)
      } else if (res.audit.status === "SUCCEEDED") {
        onMutated(`安全重放成功，异常单已标记为 ${res.exceptionCase.status}`)
      } else if (res.audit.status === "DISPATCHED") {
        onMutated(
          `已安全入队，等待后台发送及回执终态确认（异常单保持 ${res.exceptionCase.status}）`
        )
      } else {
        onMutated(`安全重放已记录，但下游返回失败：${res.audit.resultDetail}`)
      }
    }, "安全重放请求已处理")

  return (
    <section className="surface space-y-5" aria-label="异常详情与处置">
      <Feedback error={statusAction.error || replayAction.error || diagAction.error} />

      <div className="section-head flex flex-wrap items-center justify-between gap-3">
        <div>
          <span className="eyebrow">{item.errorCode}</span>
          <h2>
            {playbook.title}（{item.partnerCode} · {item.docType}）
          </h2>
        </div>
        <div className="flex items-center gap-2 text-xs">
          <span className="rounded border border-sky-200 bg-sky-50 px-2 py-0.5 text-sky-800">
            确定性规则手册（不依赖 AI）
          </span>
          <span className="rounded border px-2 py-0.5 text-muted-foreground">
            AI 辅助诊断：{aiDiagnosisAvailable ? "可用" : "已关闭/未配置"}
          </span>
        </div>
      </div>

      <div className="grid gap-3 rounded-lg border bg-muted/20 p-3 text-xs sm:grid-cols-4">
        <div>
          <span className="muted block">来源阶段 / 引用 ID</span>
          <span className="font-mono break-all">
            {item.sourceStage} · {item.sourceRefId}
          </span>
        </div>
        <div>
          <span className="muted block">业务单号</span>
          <span className="font-mono">{item.orderNumber || "—"}</span>
        </div>
        <div>
          <span className="muted block">当前状态 / 负责人</span>
          <strong>{item.status}</strong>
          {item.assignee ? ` · ${item.assignee}` : ""}
        </div>
        <div>
          <span className="muted block">首次 / 最近发生</span>
          <span>
            {formatEpoch(item.createdAt)} / {formatEpoch(item.updatedAt)}
          </span>
        </div>
      </div>

      <div className="rounded-lg border p-3 text-xs">
        <div className="mb-1 flex flex-wrap items-center justify-between gap-2">
          <span className="muted">原始异常摘要</span>
          <Button
            size="sm"
            variant="outline"
            disabled={diagAction.busy}
            onClick={handleDiagnose}
          >
            {diagAction.busy ? "诊断中..." : "上下文根因诊断（IG + AK3/AK4）"}
          </Button>
        </div>
        <p className="font-mono break-words">{item.summary}</p>
      </div>

      {diagnosis && (
        <div className="rounded-lg border border-indigo-200 bg-indigo-50/40 p-4 space-y-2 text-xs">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <strong>{diagnosis.modeLabel}</strong>
            {diagnosis.extractedHints.length > 0 && (
              <span className="font-mono text-indigo-900">
                线索：{diagnosis.extractedHints.join(" · ")}
              </span>
            )}
          </div>
          <div className="muted">实施指南基线：{diagnosis.partnerGuideSummary}</div>
          <pre className="whitespace-pre-wrap font-sans leading-relaxed">{diagnosis.diagnosisText}</pre>
          {diagnosis.actionCards.length > 0 && (
            <div className="flex flex-wrap gap-2 pt-1">
              {diagnosis.actionCards.map((c) => (
                <a key={c.id} href={c.targetHash} className="text-link underline">
                  {c.title} →
                </a>
              ))}
            </div>
          )}
        </div>
      )}

      <div className="grid gap-4 md:grid-cols-2">
        <div className="rounded-lg border p-4 space-y-2">
          <h3 className="text-sm font-semibold">可能原因</h3>
          <ul className="list-disc pl-5 text-xs space-y-1">
            {playbook.likelyCauses.map((cause, idx) => (
              <li key={idx}>{cause}</li>
            ))}
          </ul>
        </div>
        <div className="rounded-lg border p-4 space-y-2">
          <h3 className="text-sm font-semibold">标准排查步骤</h3>
          <ol className="list-decimal pl-5 text-xs space-y-1">
            {playbook.checkSteps.map((step, idx) => (
              <li key={idx}>{step}</li>
            ))}
          </ol>
        </div>
      </div>

      <div className="grid gap-6 lg:grid-cols-2">
        <div className="rounded-lg border p-4 space-y-3">
          <h3 className="text-sm font-semibold">人工状态流转</h3>
          <div className="grid gap-3 sm:grid-cols-2">
            <Choice
              label="目标状态"
              value={editStatus}
              options={UPDATE_STATUS_OPTIONS}
              onChange={(v) => setEditStatus(v as ExceptionStatus)}
            />
            <Field label="指派责任人">
              <Input
                value={assignee}
                onChange={(e) => setAssignee(e.target.value)}
                placeholder="填写处理人账号或姓名"
              />
            </Field>
          </div>
          <Field label="处置备注">
            <Input
              value={resolutionNote}
              onChange={(e) => setResolutionNote(e.target.value)}
              placeholder="记录人工核对结论或线下解决说明"
            />
          </Field>
          <Button
            type="button"
            variant="outline"
            disabled={statusAction.busy}
            onClick={handleUpdateStatus}
          >
            {statusAction.busy ? "保存中..." : "保存处置状态"}
          </Button>
        </div>

        <div className="rounded-lg border p-4 space-y-3">
          <h3 className="text-sm font-semibold">安全重放控制</h3>
          {(() => {
            const hasInFlightReplay = replays.some(
              (r) => r.status === "ACCEPTED" || r.status === "DISPATCHED"
            )
            const isClosedCase =
              item.status === "RESOLVED" || item.status === "IGNORED"
            if (!playbook.replayable) {
              return (
                <div
                  role="note"
                  className="rounded border border-amber-200 bg-amber-50 p-3 text-xs text-amber-900"
                >
                  <strong>禁止直接安全重放：</strong>
                  {playbook.replayHint}
                </div>
              )
            }
            if (isClosedCase) {
              return (
                <div
                  role="note"
                  className="rounded border border-emerald-200 bg-emerald-50 p-3 text-xs text-emerald-900"
                >
                  <strong>异常单已处于终态（{item.status}）：</strong>
                  禁止再次触发安全重放，防止重复发单。
                </div>
              )
            }
            if (hasInFlightReplay) {
              return (
                <div
                  role="note"
                  className="rounded border border-sky-200 bg-sky-50 p-3 text-xs text-sky-900"
                >
                  <strong>已有在途重放任务（ACCEPTED / DISPATCHED）：</strong>
                  请等待后台发送及回执终态确认，期间禁止重复发起重放。
                </div>
              )
            }
            return (
              <>
                <p className="text-xs text-emerald-700 bg-emerald-50 border border-emerald-200 rounded p-2">
                  允许安全重放：{playbook.replayHint}
                </p>
                <Field label="幂等键">
                  <Input
                    value={replayKey}
                    onChange={(e) => setReplayKey(e.target.value)}
                    placeholder="自动生成，防止并发双击重复重放"
                  />
                </Field>
                <Field label="重放原因">
                  <Input
                    value={replayReason}
                    onChange={(e) => setReplayReason(e.target.value)}
                    placeholder="如：下游 OMS 已恢复，核对未重复落单"
                  />
                </Field>
                <label className="flex items-center gap-2 text-xs cursor-pointer">
                  <input
                    type="checkbox"
                    checked={replayConfirmed}
                    onChange={(e) => setReplayConfirmed(e.target.checked)}
                  />
                  <span>我已对照排查步骤核实对端状态，确认执行安全重放</span>
                </label>
                <Button
                  type="button"
                  disabled={replayAction.busy || !replayConfirmed}
                  onClick={handleSafeReplay}
                >
                  {replayAction.busy ? "重放执行中..." : "执行安全重放"}
                </Button>
              </>
            )
          })()}
        </div>
      </div>

      <div className="space-y-2">
        <h3 className="text-sm font-semibold">
          安全重放幂等审计（共 {replays.length} 次）
        </h3>
        {replays.length === 0 ? (
          <p className="text-xs text-muted-foreground">暂无重放执行记录</p>
        ) : (
          <div className="space-y-2">
            {replays.map((r) => (
              <div
                key={r.idempotencyKey}
                className="flex flex-wrap items-center justify-between gap-2 rounded border p-2.5 text-xs"
              >
                <div className="space-y-0.5">
                  <div className="flex flex-wrap items-center gap-2 font-mono font-medium">
                    <span
                      className={
                        r.status === "SUCCEEDED"
                          ? "rounded bg-emerald-50 px-1.5 py-0.5 text-emerald-700 border border-emerald-200"
                          : r.status === "DISPATCHED"
                            ? "rounded bg-sky-50 px-1.5 py-0.5 text-sky-700 border border-sky-200"
                            : r.status === "FAILED"
                              ? "rounded bg-rose-50 px-1.5 py-0.5 text-rose-700 border border-rose-200"
                              : "rounded bg-muted px-1.5 py-0.5 text-muted-foreground border"
                      }
                    >
                      {r.status === "DISPATCHED"
                        ? "DISPATCHED（已入队待回执确认）"
                        : r.status}
                    </span>
                    <span>key={r.idempotencyKey}</span>
                  </div>
                  <div className="text-muted-foreground">
                    操作人：{r.operatorAccount} · 原因：{r.confirmReason}
                  </div>
                  {r.resultDetail ? <div>结果：{r.resultDetail}</div> : null}
                </div>
                <div className="text-muted-foreground">
                  {formatEpoch(r.createdAt)}
                </div>
              </div>
            ))}
          </div>
        )}
      </div>
    </section>
  )
}

export function ExceptionsPage({
  initialId,
  initialPartner,
  tab = "",
}: {
  initialId?: string
  initialPartner?: string
  tab?: string
} = {}) {
  const route = useRoute()
  const deepLinkId = (initialId ?? route.id ?? "").trim()
  const [partnerInput, setPartnerInput] = useState(
    initialPartner ?? route.partner ?? ""
  )
  const [docTypeInput, setDocTypeInput] = useState("")
  const [statusInput, setStatusInput] = useState("")
  const [errorCodeInput, setErrorCodeInput] = useState("")
  const [applied, setApplied] = useState({
    partner: (initialPartner ?? route.partner ?? "").trim(),
    docType: "",
    status: "",
    errorCode: "",
  })
  const [page, setPage] = useState(1)
  const [size, setSize] = useState(20)
  const [selectedId, setSelectedId] = useState("")
  const [notice, setNotice] = useState("")
  const activeTab: "exceptions" | "reconcile" =
    tab === "reconcile" ? "reconcile" : "exceptions"
  const setActiveTab = (next: "exceptions" | "reconcile") => {
    const q = new URLSearchParams()
    if (applied.partner) q.set("partner", applied.partner)
    if (next === "reconcile") q.set("tab", "reconcile")
    location.hash = "/exceptions" + (q.toString() ? "?" + q.toString() : "")
  }

  const list = useRemote(
    `ops-exc-${applied.partner}-${applied.docType}-${applied.status}-${applied.errorCode}-${page}-${size}`,
    () =>
      opsApi.exceptions({
        partner: applied.partner,
        docType: applied.docType,
        status: applied.status,
        errorCode: applied.errorCode,
        page,
        size,
      })
  )

  const activeId = selectedId || deepLinkId
  const detail = useRemote(
    activeId ? `ops-exc-detail-${activeId}` : "ops-exc-detail-none",
    async () => {
      if (!activeId) return null
      return opsApi.exceptionDetail(activeId)
    }
  )

  const openCase = (id: string) => {
    setNotice("")
    setSelectedId(id)
  }

  const columns: ColumnDef<ExceptionCase>[] = [
    {
      accessorKey: "severity",
      header: "级别",
      cell: ({ getValue }) => {
        const sev = String(getValue() || "ERROR")
        return (
          <span
            className={`inline-block whitespace-nowrap rounded border px-1.5 py-0.5 text-[11px] font-semibold ${
              SEVERITY_STYLES[sev] || SEVERITY_STYLES.ERROR
            }`}
          >
            {sev}
          </span>
        )
      },
    },
    {
      accessorKey: "status",
      header: "状态",
      cell: ({ getValue }) => {
        const st = String(getValue() || "OPEN")
        return (
          <span
            className={`inline-block whitespace-nowrap rounded border px-1.5 py-0.5 text-[11px] font-medium ${
              STATUS_STYLES[st] || STATUS_STYLES.OPEN
            }`}
          >
            {st}
          </span>
        )
      },
    },
    {
      accessorKey: "partnerCode",
      header: "伙伴",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue() || "—")}</span>
      ),
    },
    {
      accessorKey: "docType",
      header: "单据",
    },
    {
      accessorKey: "errorCode",
      header: "标准错误码",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs font-medium">
          {String(getValue())}
        </span>
      ),
    },
    {
      accessorKey: "orderNumber",
      header: "业务单号",
      cell: ({ getValue }) => String(getValue() || "—"),
    },
    {
      accessorKey: "summary",
      header: "异常摘要",
      cell: ({ getValue }) => (
        <div
          className="max-w-md truncate text-xs"
          title={String(getValue() || "")}
        >
          {String(getValue() || "—")}
        </div>
      ),
    },
    {
      accessorKey: "updatedAt",
      header: "最近发生",
      cell: ({ getValue }) => formatEpoch(Number(getValue() || 0)),
    },
    {
      id: "actions",
      header: "处置",
      enableSorting: false,
      enableHiding: false,
      cell: ({ row }) => (
        <Button
          type="button"
          size="sm"
          variant={row.original.id === activeId ? "default" : "outline"}
          onClick={() => openCase(row.original.id)}
        >
          查看与处置
        </Button>
      ),
    },
  ]

  const activeError = list.error || detail.error

  return (
    <div className="space-y-5">
      <PageHeader
        eyebrow="UNIFIED EXCEPTION HUB · DETERMINISTIC PLAYBOOKS"
        title="统一异常中心"
        description="自动聚拢 AS2 / X12 / 997 / MAP / 850 / 846 / 855 / 856 异常，提供不依赖 AI 的确定性错误码排查手册与幂等安全重放。"
        actions={
          <div className="flex flex-wrap gap-2">
            <Button
              type="button"
              size="sm"
              variant={activeTab === "exceptions" ? "default" : "outline"}
              onClick={() => setActiveTab("exceptions")}
            >
              异常工单
            </Button>
            <Button
              type="button"
              size="sm"
              variant={activeTab === "reconcile" ? "default" : "outline"}
              onClick={() => setActiveTab("reconcile")}
            >
              全链路对账
            </Button>
            {activeTab === "exceptions" && (
              <Button
                type="button"
                size="sm"
                variant="outline"
                onClick={() => {
                  list.refresh()
                  if (activeId) detail.refresh()
                }}
              >
                刷新
              </Button>
            )}
          </div>
        }
      />

      {activeTab === "reconcile" ? (
        <ReconcilePanel />
      ) : (
        <>
      <Feedback error={activeError} notice={notice} />

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>异常单检索</h2>
          <span className="muted text-xs">
            支持按交易伙伴、单据类型、处理状态与标准错误码过滤
          </span>
        </div>
        <div className="grid gap-3 md:grid-cols-5">
          <Field label="筛选伙伴">
            <Input
              value={partnerInput}
              onChange={(e) => setPartnerInput(e.target.value)}
              placeholder="如 WALMART"
            />
          </Field>
          <Choice
            label="单据类型"
            value={docTypeInput}
            options={DOC_OPTIONS}
            onChange={setDocTypeInput}
          />
          <Choice
            label="处置状态"
            value={statusInput}
            options={STATUS_OPTIONS}
            onChange={setStatusInput}
          />
          <Field label="错误码">
            <Input
              value={errorCodeInput}
              onChange={(e) => setErrorCodeInput(e.target.value)}
              placeholder="如 HTTP_5XX_UPSTREAM"
            />
          </Field>
          <div className="flex items-end gap-2">
            <Button
              type="button"
              onClick={() => {
                setPage(1)
                setApplied({
                  partner: partnerInput.trim(),
                  docType: docTypeInput.trim(),
                  status: statusInput.trim(),
                  errorCode: errorCodeInput.trim(),
                })
              }}
            >
              查询
            </Button>
            <Button
              type="button"
              variant="outline"
              onClick={() => {
                setPartnerInput("")
                setDocTypeInput("")
                setStatusInput("")
                setErrorCodeInput("")
                setPage(1)
                setApplied({
                  partner: "",
                  docType: "",
                  status: "",
                  errorCode: "",
                })
              }}
            >
              重置
            </Button>
          </div>
        </div>

        <DataTable
          label="异常列表"
          rows={list.data?.items || []}
          columns={columns}
          loading={list.loading}
          total={list.data?.total ?? 0}
          page={page}
          size={size}
          onPage={setPage}
          onSize={(s) => {
            setSize(s)
            setPage(1)
          }}
        />
      </section>

      {detail.data ? (
        <ExceptionDetailDrawer
          key={`${detail.data.item.id}:${detail.data.item.updatedAt}`}
          detail={detail.data}
          onMutated={(msg) => {
            setNotice(msg)
            list.refresh()
            detail.refresh()
          }}
        />
      ) : null}
        </>
      )}
    </div>
  )
}
