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
import { hasPermission, usePrincipal } from "@/hooks/usePrincipal"
import { useAction, useRemote } from "@/hooks/useRemote"
import { reconcileApi, type ReconcileIssue } from "@/services/ops"

const RULE_OPTIONS: [string, string][] = [
  ["", "全部对账规则"],
  ["ACK855_OVERDUE", "855 确认超时"],
  ["ASN856_OVERDUE", "856 发货超时"],
  ["ASN856_QTY_MISMATCH", "856 数量差异"],
  ["INV810_AMOUNT_MISMATCH", "810 金额差异"],
  ["X12_997_OVERDUE_OR_REJECTED", "997 超时/拒收"],
]

const RULE_LABELS: Record<string, string> = {
  ACK855_OVERDUE: "855 超时未回",
  ASN856_OVERDUE: "856 超时未发",
  ASN856_QTY_MISMATCH: "856 数量差异",
  INV810_AMOUNT_MISMATCH: "810 金额差异",
  X12_997_OVERDUE_OR_REJECTED: "997 超时/拒收",
}

export function ReconcilePanel() {
  const principal = usePrincipal()
  const canHandle = hasPermission(principal, "EXCEPTION_HANDLE")
  const [partner, setPartner] = useState("")
  const [poNumber, setPoNumber] = useState("")
  const [ruleCode, setRuleCode] = useState("")
  const [status, setStatus] = useState("OPEN")
  const [page, setPage] = useState(1)
  const [size, setSize] = useState(20)
  const [noteById, setNoteById] = useState<Record<string, string>>({})

  const summary = useRemote("reconcile-summary", reconcileApi.summary)
  const reports = useRemote("reconcile-reports", () => reconcileApi.reports(7))
  const issues = useRemote(
    `rec:${partner}:${poNumber}:${ruleCode}:${status}:${page}:${size}`,
    () =>
      reconcileApi.issues({
        partner,
        poNumber,
        ruleCode,
        status,
        page,
        size,
      })
  )
  const action = useAction()

  const refreshAll = () => {
    summary.refresh()
    issues.refresh()
    reports.refresh()
  }

  const columns: ColumnDef<ReconcileIssue>[] = [
    {
      accessorKey: "updatedAt",
      header: "检测时间",
      cell: ({ row }) =>
        formatTime(new Date(row.original.updatedAt).toISOString()),
    },
    { accessorKey: "partnerCode", header: "交易伙伴" },
    {
      accessorKey: "poNumber",
      header: "采购订单号",
      cell: ({ row }) => (
        <span className="font-mono">{row.original.poNumber || "—"}</span>
      ),
    },
    {
      accessorKey: "ruleCode",
      header: "差异类型",
      cell: ({ row }) => (
        <span className="rounded border px-2 py-0.5 text-xs">
          {RULE_LABELS[row.original.ruleCode] || row.original.ruleCode}
        </span>
      ),
    },
    {
      id: "comparison",
      header: "预期 vs 实际",
      cell: ({ row }) => (
        <div className="text-xs">
          <div>预期：{row.original.expectedSummary}</div>
          <div className="muted">实际：{row.original.actualSummary}</div>
        </div>
      ),
    },
    { accessorKey: "status", header: "状态" },
    {
      id: "action",
      header: "核销",
      cell: ({ row }) =>
        row.original.status === "OPEN" ? (
          <div className="flex items-center gap-2">
            <Input
              className="h-8 w-36 text-xs"
              placeholder="核销备注"
              value={noteById[row.original.id] || ""}
              onChange={(e) =>
                setNoteById((prev) => ({
                  ...prev,
                  [row.original.id]: e.target.value,
                }))
              }
            />
            <Button
              size="sm"
              variant="outline"
              disabled={!canHandle || action.busy}
              onClick={() =>
                void action.run(async () => {
                  await reconcileApi.resolve(
                    row.original.id,
                    noteById[row.original.id] || "人工确认核销"
                  )
                  refreshAll()
                }, "对账差异已核销")
              }
            >
              核销
            </Button>
          </div>
        ) : (
          <span className="muted text-xs">已核销</span>
        ),
    },
  ]

  return (
    <div className="space-y-4">
      <Feedback
        error={summary.error || issues.error || reports.error || action.error}
        notice={action.notice}
      />

      <section className="surface space-y-4" aria-label="全链路对账概览">
        <div className="section-head">
          <div>
            <h3>跨单据全链路对账（850 ↔ 855 ↔ 856 ↔ 810 ↔ 997）</h3>
            <p className="muted text-xs">
              自动核验 855/856 超时未回、856 数量差异、810 金额偏差及 997 拒收/超时。
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <Button
              variant="outline"
              disabled={!canHandle || action.busy}
              onClick={() =>
                void action.run(async () => {
                  const res = await reconcileApi.scan()
                  refreshAll()
                  if (res.openedIssues > 0 || res.autoResolvedIssues > 0) {
                    return
                  }
                }, "全链路对账扫描已完成")
              }
            >
              立即执行对账扫描
            </Button>
            <Button
              variant="outline"
              disabled={!canHandle || action.busy}
              onClick={() =>
                void action.run(async () => {
                  await reconcileApi.generateReport()
                  refreshAll()
                }, "已生成今日对账日报")
              }
            >
              生成对账日报
            </Button>
          </div>
        </div>

        <div className="grid gap-3 sm:grid-cols-3">
          <div className="rounded border p-3">
            <div className="muted text-xs">未关闭差异总数</div>
            <div className="text-2xl font-semibold">
              {summary.data?.openTotal ?? 0}
            </div>
          </div>
          <div className="rounded border p-3">
            <div className="muted text-xs">超时未回（855 / 856）</div>
            <div className="text-2xl font-semibold text-amber-700">
              {summary.data?.overdueCount ?? 0}
            </div>
          </div>
          <div className="rounded border p-3">
            <div className="muted text-xs">数量 / 金额 / 997 差异</div>
            <div className="text-2xl font-semibold text-rose-700">
              {summary.data?.mismatchCount ?? 0}
            </div>
          </div>
        </div>

        <div className="flex flex-wrap items-end gap-3">
          <Field label="交易伙伴">
            <Input
              value={partner}
              onChange={(e) => {
                setPartner(e.target.value)
                setPage(1)
              }}
              placeholder="伙伴编码"
            />
          </Field>
          <Field label="采购订单号">
            <Input
              value={poNumber}
              onChange={(e) => {
                setPoNumber(e.target.value)
                setPage(1)
              }}
              placeholder="PO 号"
            />
          </Field>
          <Choice
            label="对账规则"
            value={ruleCode}
            onChange={(v) => {
              setRuleCode(v)
              setPage(1)
            }}
            options={RULE_OPTIONS}
          />
          <Choice
            label="状态"
            value={status}
            onChange={(v) => {
              setStatus(v)
              setPage(1)
            }}
            options={[
              ["OPEN", "未关闭 (OPEN)"],
              ["RESOLVED", "已核销 (RESOLVED)"],
              ["", "全部"],
            ]}
          />
        </div>

        <DataTable
          columns={columns}
          rows={issues.data?.items || []}
          loading={issues.loading}
          page={page}
          size={size}
          total={issues.data?.total || 0}
          onPage={setPage}
          onSize={(s) => {
            setSize(s)
            setPage(1)
          }}
        />
      </section>

      {(reports.data || []).length > 0 && (
        <section className="surface space-y-2" aria-label="对账日报历史">
          <h3>最近对账日报</h3>
          <ul className="space-y-1 text-xs">
            {(reports.data || []).map((r) => (
              <li key={r.id} className="rounded border p-2">
                <strong>{r.reportDate}</strong> · {r.summaryText}
              </li>
            ))}
          </ul>
        </section>
      )}
    </div>
  )
}
