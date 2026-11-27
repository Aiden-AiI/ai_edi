import { useRef, useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@workspace/ui/components/dialog"
import { Choice, Feedback, Field } from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { useAction, useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { inventoryApi, type InventoryJob } from "@/services/inventory846"
import { FunctionalAckLabel } from "@/components/edi/FunctionalAck"
import { As2TracePanel } from "@/components/edi/As2TracePanel"
import { RawMessageDialog } from "@/components/edi/RawMessageDialog"
import { PageHeader } from "@/components/layout/PageHeader"
import { InventoryImapPanel } from "./InventoryImapPanel"
const labels: Record<string, string> = {
  RECEIVED: "↓ 已接收",
  PROCESSING: "◷ 转换中",
  BLOCKED: "⛔ 闸门拦截（待审批）",
  REJECTED: "✕ 审批拒绝",
  READY: "待确认发送",
  QUEUED: "◷ 发送排队",
  SENDING: "↑ 发送中",
  SENT: "✓ MDN已验证",
  ERROR: "! 转换失败",
  SEND_FAILED: "! 未发送",
  UNCONFIRMED: "? 送达待核对",
}
export function InventoryPage({
  partner,
  tab = "",
}: {
  partner: string
  tab?: string
}) {
  const activeTab: "batches" | "imap" = tab === "imap" ? "imap" : "batches"
  const setActiveTab = (next: "batches" | "imap") => {
    const q = new URLSearchParams()
    if (partner) q.set("partner", partner)
    if (next === "imap") q.set("tab", "imap")
    location.hash = "/inventory" + (q.toString() ? "?" + q.toString() : "")
  }
  const [page, setPage] = useState(1),
    [size, setSize] = useState(20),
    [draft, setDraft] = useState(""),
    [search, setSearch] = useState(""),
    [uploadFile, setUploadFile] = useState<File | null>(null),
    [uploadKey, setUploadKey] = useState("")
  const fileInput = useRef<HTMLInputElement>(null)
  const [selection, setSelected] = useState<InventoryJob | null>(null),
    [raw, setRaw] = useState<{ job: InventoryJob; stage: string } | null>(null),
    [confirmed, setConfirmed] = useState(false)
  const partners = useRemote("inventory-partners", partnersApi.list),
    action = useAction()
  const records = useRemote(
    partner + search + page + size,
    () => inventoryApi.list(partner, search, page, size),
    {
      pollIntervalMs: 5000,
      shouldPoll: (v) =>
        v.items.some(
          (j) =>
            ["RECEIVED", "PROCESSING", "QUEUED", "SENDING"].includes(
              j.status
            ) || j.functionalAck?.status === "WAITING_997"
        ),
    }
  )
  const selected = selection
    ? records.data?.items.find((j) => j.id === selection.id) || selection
    : null
  const columns: ColumnDef<InventoryJob>[] = [
    {
      accessorKey: "createdAt",
      header: "接收时间",
      cell: ({ row }) =>
        new Date(row.original.createdAt).toLocaleString("zh-CN", {
          hour12: false,
        }),
    },
    { accessorKey: "partner", header: "交易伙伴" },
    {
      accessorKey: "filename",
      header: "库存文件 / 幂等键",
      cell: ({ row }) => (
        <div className="max-w-72 break-all">
          <strong>{row.original.filename}</strong>
          <p className="muted text-xs">{row.original.requestKey}</p>
        </div>
      ),
    },
    {
      accessorKey: "items",
      header: "商品数",
      cell: ({ row }) =>
        row.original.items ? row.original.items.toLocaleString() : "转换后统计",
    },
    {
      accessorKey: "bytes",
      header: "CSV大小",
      cell: ({ row }) => (row.original.bytes / 1048576).toFixed(2) + " MiB",
    },
    {
      accessorKey: "status",
      header: "转换 / MDN",
      cell: ({ row }) => labels[row.original.status] || row.original.status,
    },
    {
      id: "ack",
      header: "997回执",
      cell: ({ row }) => (
        <FunctionalAckLabel
          eventId={row.original.eventId}
          view={row.original.functionalAck ?? undefined}
        />
      ),
    },
    {
      id: "action",
      header: "操作",
      cell: ({ row }) => (
        <Button
          variant="outline"
          size="sm"
          onClick={() => {
            setSelected(row.original)
            setConfirmed(false)
          }}
        >
          详情与原文件
        </Button>
      ),
    },
  ]
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="X12 846 · INVENTORY & QUALITY GATE"
        title="库存同步"
        description="流式转换 CSV 至 X12 846 报文，执行大盘质量闸门拦截、基线差异核对、IMAP 邮箱自动拉取与人工审批放行。"
        actions={
          <div className="flex gap-2">
            <Button
              variant={activeTab === "batches" ? "default" : "outline"}
              size="sm"
              onClick={() => setActiveTab("batches")}
            >
              库存批次
            </Button>
            <Button
              variant={activeTab === "imap" ? "default" : "outline"}
              size="sm"
              onClick={() => setActiveTab("imap")}
            >
              邮箱接入与隔离区
            </Button>
          </div>
        }
      />
      {activeTab === "imap" ? (
        <InventoryImapPanel />
      ) : (
        <section className="surface space-y-4" aria-label="库存同步">
      <Feedback
        error={partners.error || records.error || action.error}
        notice={action.notice}
      />
      <div className="rounded border p-4" aria-label="上传库存CSV">
        <div className="flex flex-wrap items-end gap-3">
          <label className="grid gap-1 text-sm">
            <span>上传库存价格 CSV</span>
            <Input
              ref={fileInput}
              type="file"
              accept=".csv,text/csv"
              onChange={(e) => {
                const file = e.target.files?.[0] || null
                setUploadFile(file)
                setUploadKey(file ? `inventory-${crypto.randomUUID()}` : "")
              }}
            />
          </label>
          <Button
            disabled={!partner || !uploadFile || action.busy}
            onClick={() =>
              void action.run(async () => {
                if (!uploadFile || !uploadKey) return
                await inventoryApi.upload(partner, uploadFile, uploadKey)
                setUploadFile(null)
                setUploadKey("")
                if (fileInput.current) fileInput.current.value = ""
                setPage(1)
                records.refresh()
              }, "文件已接收，正在后台转换846")
            }
          >
            {action.busy ? "上传中…" : "上传并创建同步任务"}
          </Button>
        </div>
        <p className="muted mt-2 text-sm">
          {uploadFile
            ? `${uploadFile.name} · ${(uploadFile.size / 1048576).toFixed(2)} MiB`
            : "选择 CSV 文件后直接上传。请先选择交易伙伴，并确认846工作流已发布且接收已启用。"}
        </p>
      </div>
      <form
        className="filter-bar record-filter-bar"
        aria-label="筛选库存批次"
        onSubmit={(e) => {
          e.preventDefault()
          setSearch(draft.trim())
          setPage(1)
          records.refresh()
        }}
      >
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
          onChange={(p) => {
            location.hash = "/inventory?" + new URLSearchParams({ partner: p })
          }}
        />
        <Field label="关键词">
          <Input
            type="search"
            placeholder="文件名、幂等键或任务 ID"
            value={draft}
            onChange={(e) => setDraft(e.target.value)}
          />
        </Field>
        <div className="filter-actions">
          <Button type="submit">查询</Button>
          <Button
            type="button"
            variant="outline"
            onClick={() => {
              setDraft("")
              setSearch("")
              setPage(1)
            }}
          >
            重置
          </Button>
          <Button type="button" variant="outline" onClick={records.refresh}>
            刷新
          </Button>
          <Button
            type="button"
            variant="outline"
            disabled={!partner}
            onClick={() => {
              location.hash =
                "/flows?" + new URLSearchParams({ partner, workflow: "846" })
            }}
          >
            配置工作流
          </Button>
        </div>
      </form>
      <DataTable
        columns={columns}
        rows={records.data?.items || []}
        loading={records.loading}
        total={records.data?.total || 0}
        page={page}
        size={size}
        onPage={setPage}
        onSize={(s) => {
          setSize(s)
          setPage(1)
        }}
        label="库存批次"
      />
      {selected && (
        <Dialog
          open
          onOpenChange={(open) => {
            if (!open) {
              setSelected(null)
              setRaw(null)
              setConfirmed(false)
            }
          }}
        >
          <DialogContent className="flex max-h-[85dvh] w-[calc(100vw-2rem)] flex-col gap-0 overflow-hidden rounded-md p-0 sm:max-w-5xl">
            <DialogHeader className="shrink-0 border-b p-4 pr-12">
              <DialogTitle>库存同步详情</DialogTitle>
              <DialogDescription className="break-all">
                {selected.partner} · {selected.filename}
              </DialogDescription>
            </DialogHeader>
            <div className="min-h-0 space-y-4 overflow-y-auto p-4">
              <Feedback error={action.error} notice={action.notice} />
              <p>
                {labels[selected.status] || selected.status} · {selected.detail}
              </p>
              <p className="muted break-all">
                任务：{selected.id} · SHA-256：{selected.sha256}
              </p>
              <div className="flex flex-wrap gap-2">
                {[
                  ["CSV", "原始CSV"],
                  ["XML", "CSV输出XML"],
                  ["MODEL", "MAP输出XML"],
                  ["X12", "完整846"],
                ].map(([stage, label]) => (
                  <Button
                    key={stage}
                    variant="outline"
                    onClick={() => setRaw({ job: selected, stage })}
                  >
                    {label}
                  </Button>
                ))}
              </div>
              {["READY", "SEND_FAILED"].includes(selected.status) && (
                <div className="flex flex-wrap items-center gap-3">
                  <label className="flex gap-2">
                    <input
                      type="checkbox"
                      checked={confirmed}
                      onChange={(e) => setConfirmed(e.target.checked)}
                    />
                    我确认向该伙伴发送整份846库存
                  </label>
                  <Button
                    disabled={!confirmed || action.busy}
                    onClick={() =>
                      void action.run(async () => {
                        setSelected(
                          await inventoryApi.send(selected.partner, selected.id)
                        )
                        setConfirmed(false)
                        records.refresh()
                      }, "已确认发送846")
                    }
                  >
                    确认发送
                  </Button>
                </div>
              )}
              <InventoryGateReview
                key={selected.id}
                job={selected}
                onUpdated={(updated) => {
                  setSelected(updated)
                  records.refresh()
                }}
              />
              {selected.eventId && (
                <As2TracePanel
                  partner={selected.partner}
                  eventId={selected.eventId}
                />
              )}
            </div>
            {raw && (
              <RawMessageDialog
                key={raw.job.id + raw.stage}
                id={raw.job.id + raw.stage}
                title={raw.job.filename + " · " + raw.stage}
                format={
                  raw.stage === "CSV"
                    ? "CSV"
                    : raw.stage === "X12"
                      ? "X12"
                      : "XML"
                }
                filename={raw.job.filename}
                load={() =>
                  inventoryApi.raw(raw.job.partner, raw.job.id, raw.stage)
                }
                onClose={() => setRaw(null)}
              />
            )}
          </DialogContent>
        </Dialog>
      )}
      </section>
      )}
    </div>
  )
}

const GATE_STATUS_LABELS: Record<string, string> = {
  PASSED: "✓ 闸门通过",
  WARNED: "⚠ 预警放行（WARN_ONLY）",
  BLOCKED: "⛔ 已拦截待人工审批",
  APPROVED: "✓ 已人工审批放行",
  REJECTED: "✕ 已审批拒绝发送",
}

function InventoryGateReview({
  job,
  onUpdated,
}: {
  job: InventoryJob
  onUpdated: (next: InventoryJob) => void
}) {
  const detailRemote = useRemote(`gate-detail-${job.id}`, () =>
    inventoryApi.gateDetail(job.id).catch(() => null)
  )
  const policyRemote = useRemote(`gate-policy-${job.partner}`, () =>
    inventoryApi.gatePolicy(job.partner).catch(() => null)
  )
  const decideAction = useAction()
  const policyAction = useAction()

  const [reason, setReason] = useState("")
  const [decisionNotice, setDecisionNotice] = useState("")
  const [editingPolicy, setEditingPolicy] = useState(false)
  const [policyDraft, setPolicyDraft] = useState<{
    mode: "BLOCK" | "WARN_ONLY"
    skuDropPct: number
    qtyChangePct: number
    zeroRatioPct: number
  } | null>(null)

  const record = detailRemote.data?.record || null
  const policy = detailRemote.data?.policy || policyRemote.data || null

  const decide = (approve: boolean) =>
    void decideAction.run(async () => {
      setDecisionNotice("")
      const clean = reason.trim()
      if (!clean) {
        throw new Error("请填写人工核实与审批理由（至少 1 个字符）")
      }
      const res = approve
        ? await inventoryApi.approveGate(job.id, clean)
        : await inventoryApi.rejectGate(job.id, clean)
      setReason("")
      setDecisionNotice(
        approve
          ? "已审批放行并提交至 846 发送队列"
          : "已审批拒绝，该 846 批次不会对外发送"
      )
      detailRemote.refresh()
      onUpdated(res.job)
    }, approve ? "已审批放行" : "已审批拒绝")

  const openPolicyEditor = () => {
    const base = policy || {
      mode: "BLOCK" as const,
      skuDropPct: 30,
      qtyChangePct: 50,
      zeroRatioPct: 80,
    }
    setPolicyDraft({
      mode: base.mode,
      skuDropPct: base.skuDropPct,
      qtyChangePct: base.qtyChangePct,
      zeroRatioPct: base.zeroRatioPct,
    })
    setEditingPolicy(true)
  }

  const savePolicy = () => {
    if (!policyDraft) return
    void policyAction.run(async () => {
      await inventoryApi.saveGatePolicy(job.partner, policyDraft)
      setEditingPolicy(false)
      setDecisionNotice(`已保存伙伴 ${job.partner} 的 846 质量闸门阈值`)
      policyRemote.refresh()
      detailRemote.refresh()
    }, "已保存质量闸门阈值")
  }

  return (
    <div className="space-y-3 rounded-md border p-3">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div>
          <h3 className="text-sm font-semibold">846 发送前质量闸门</h3>
          <p className="text-xs text-muted-foreground">
            {record
              ? `状态：${GATE_STATUS_LABELS[record.status] || record.status} · 策略模式：${record.mode}`
              : "当前批次暂无闸门评估记录（可能仍在转换中或转换失败）"}
          </p>
        </div>
        {policy && (
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={() =>
              editingPolicy ? setEditingPolicy(false) : openPolicyEditor()
            }
          >
            {editingPolicy ? "收起阈值设置" : `调整 ${job.partner} 闸门阈值`}
          </Button>
        )}
      </div>

      <Feedback
        error={decideAction.error || policyAction.error}
        notice={decisionNotice}
      />

      {record && (
        <>
          <div className="grid gap-2 text-xs sm:grid-cols-3">
            <div className="rounded bg-muted/40 p-2">
              <div className="text-muted-foreground">本批 SKU / 上次成功基线</div>
              <div className="mt-1 font-mono text-sm font-medium">
                {record.skuCount} /{" "}
                {record.prevSkuCount === null ? "无基线" : record.prevSkuCount}
              </div>
            </div>
            <div className="rounded bg-muted/40 p-2">
              <div className="text-muted-foreground">本批总库存 / 上次基线</div>
              <div className="mt-1 font-mono text-sm font-medium">
                {record.totalQty} /{" "}
                {record.prevTotalQty === null ? "无基线" : record.prevTotalQty}
              </div>
            </div>
            <div className="rounded bg-muted/40 p-2">
              <div className="text-muted-foreground">零库存 SKU 占比</div>
              <div className="mt-1 font-mono text-sm font-medium">
                {(record.zeroSkuRatio * 100).toFixed(1)}%（
                {record.zeroSkuCount} 个）
              </div>
            </div>
          </div>

          {record.violations.length > 0 && (
            <div className="space-y-1.5 rounded border border-amber-500/40 bg-amber-500/5 p-2.5 text-xs">
              <div className="font-medium">触发的质量阈值违例</div>
              {record.violations.map((v, idx) => (
                <div key={v.errorCode + idx} className="flex flex-col gap-0.5">
                  <span>
                    <strong className="font-mono">{v.errorCode}</strong> ·{" "}
                    {v.message}
                  </span>
                  <span className="text-muted-foreground">
                    当前值：{v.actualValue} · 基线：{v.baselineValue} · 观测幅度{" "}
                    {v.observedPct}% ≥ 阈值 {v.thresholdPct}%
                  </span>
                </div>
              ))}
            </div>
          )}

          {record.decidedBy && (
            <p className="text-xs text-muted-foreground">
              审批人：{record.decidedBy} · 说明：{record.decisionNote}
            </p>
          )}

          {record.status === "BLOCKED" && (
            <div className="space-y-2 border-t pt-2">
              <label className="block text-xs font-medium">
                人工核实与审批原因（放行或拒绝均必填，写入安全审计）
              </label>
              <input
                type="text"
                className="w-full rounded-md border bg-background px-3 py-1.5 text-sm"
                placeholder="例如：已联系仓管核实为季节性清仓下架，确认发送完整 846"
                value={reason}
                disabled={decideAction.busy}
                onChange={(e) => setReason(e.target.value)}
              />
              <div className="flex flex-wrap gap-2">
                <Button
                  type="button"
                  disabled={decideAction.busy}
                  onClick={() => decide(true)}
                >
                  审批放行并入队发送
                </Button>
                <Button
                  type="button"
                  variant="destructive"
                  disabled={decideAction.busy}
                  onClick={() => decide(false)}
                >
                  拒绝本次发送
                </Button>
              </div>
            </div>
          )}
        </>
      )}

      {editingPolicy && policyDraft && (
        <div className="space-y-3 rounded border border-dashed p-3 text-xs">
          <div className="font-medium">伙伴 {job.partner} 846 质量闸门策略</div>
          <div className="grid gap-3 sm:grid-cols-4">
            <label className="flex flex-col gap-1">
              <span>动作模式</span>
              <select
                className="h-8 rounded border bg-background px-2"
                value={policyDraft.mode}
                onChange={(e) =>
                  setPolicyDraft({
                    ...policyDraft,
                    mode: e.target.value as "BLOCK" | "WARN_ONLY",
                  })
                }
              >
                <option value="BLOCK">BLOCK（直接阻断待审批）</option>
                <option value="WARN_ONLY">WARN_ONLY（告警但继续发送）</option>
              </select>
            </label>
            <label className="flex flex-col gap-1">
              <span>SKU 降幅阈值 (%)</span>
              <input
                type="number"
                min={1}
                max={100}
                className="h-8 rounded border bg-background px-2"
                value={policyDraft.skuDropPct}
                onChange={(e) =>
                  setPolicyDraft({
                    ...policyDraft,
                    skuDropPct: Number(e.target.value) || 30,
                  })
                }
              />
            </label>
            <label className="flex flex-col gap-1">
              <span>总库存变化阈值 (%)</span>
              <input
                type="number"
                min={1}
                max={10000}
                className="h-8 rounded border bg-background px-2"
                value={policyDraft.qtyChangePct}
                onChange={(e) =>
                  setPolicyDraft({
                    ...policyDraft,
                    qtyChangePct: Number(e.target.value) || 50,
                  })
                }
              />
            </label>
            <label className="flex flex-col gap-1">
              <span>零库存占比阈值 (%)</span>
              <input
                type="number"
                min={1}
                max={100}
                className="h-8 rounded border bg-background px-2"
                value={policyDraft.zeroRatioPct}
                onChange={(e) =>
                  setPolicyDraft({
                    ...policyDraft,
                    zeroRatioPct: Number(e.target.value) || 80,
                  })
                }
              />
            </label>
          </div>
          <div className="flex gap-2">
            <Button
              type="button"
              size="sm"
              disabled={policyAction.busy}
              onClick={savePolicy}
            >
              保存阈值策略
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={policyAction.busy}
              onClick={() => setEditingPolicy(false)}
            >
              取消
            </Button>
          </div>
        </div>
      )}
    </div>
  )
}
