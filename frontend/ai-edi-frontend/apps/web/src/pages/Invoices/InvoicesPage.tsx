import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Dialog,
  DialogContent,
  DialogDescription,
  DialogHeader,
  DialogTitle,
} from "@workspace/ui/components/dialog"
import {
  Choice,
  Feedback,
  Field,
  formatTime,
} from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { PageHeader } from "@/components/layout/PageHeader"
import { FunctionalAckLabel } from "@/components/edi/FunctionalAck"
import { hasPermission, usePrincipal } from "@/hooks/usePrincipal"
import { useAction, useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import {
  invoicesApi,
  type Invoice810Attempt,
  type Invoice810Job,
} from "@/services/invoice810"

const STATUS_OPTIONS: [string, string][] = [
  ["", "全部状态"],
  ["READY", "待发送 (READY)"],
  ["QUEUED", "发送排队 (QUEUED)"],
  ["SENDING", "发送中 (SENDING)"],
  ["WAITING_MDN", "等待异步 MDN"],
  ["SENT", "已发送 (SENT)"],
  ["ERROR", "发送失败 (ERROR)"],
  ["UNCONFIRMED", "结果待核对 (UNCONFIRMED)"],
]

const STATUS_LABELS: Record<string, string> = {
  READY: "待确认发送",
  QUEUED: "◷ 排队中",
  SENDING: "↑ 发送中",
  WAITING_MDN: "◷ 等待异步 MDN",
  SENT: "✓ 已发送（MDN 已验）",
  ERROR: "! 发送失败",
  UNCONFIRMED: "? 结果待核对",
}

export function InvoicesPage({
  partner: initialPartner = "",
  initialPoNumber = "",
}: {
  partner?: string
  initialPoNumber?: string
}) {
  const principal = usePrincipal()
  const canHandle = hasPermission(principal, "EXCEPTION_HANDLE")
  const [partner, setPartner] = useState(initialPartner)
  const [invoiceNo, setInvoiceNo] = useState("")
  const [poNumber, setPoNumber] = useState(initialPoNumber)
  const [status, setStatus] = useState("")
  const [page, setPage] = useState(1)
  const [size, setSize] = useState(20)
  const [selected, setSelected] = useState<Invoice810Job | null>(null)
  const [reviewNote, setReviewNote] = useState("")
  const [rawContent, setRawContent] = useState<{ x12: string; payloadJson: string } | null>(null)
  const [attempts, setAttempts] = useState<Invoice810Attempt[]>([])

  const partners = useRemote("invoice-partners", partnersApi.list)
  const action = useAction()
  const records = useRemote(
    `inv:${partner}:${invoiceNo}:${poNumber}:${status}:${page}:${size}`,
    () =>
      invoicesApi.list({
        partner,
        invoiceNo,
        poNumber,
        status,
        page,
        size,
      })
  )

  const openDetail = (job: Invoice810Job) => {
    setSelected(job)
    setReviewNote("")
    setRawContent(null)
    setAttempts([])
    void action.run(async () => {
      const [raw, att] = await Promise.all([
        invoicesApi.raw(job.partnerCode, job.id),
        invoicesApi.attempts(job.partnerCode, job.id),
      ])
      setRawContent(raw)
      setAttempts(att)
    }, "")
  }

  const handleSend = (job: Invoice810Job) => {
    void action.run(async () => {
      const note = reviewNote.trim()
      if (job.status === "UNCONFIRMED" && !note) {
        throw new Error("送达结果待核对（UNCONFIRMED）的发票必须填写核对依据后再发送")
      }
      await invoicesApi.send(
        job.partnerCode,
        job.id,
        note || "人工核对确认发送 810 发票"
      )
      setSelected(null)
      records.refresh()
    }, `发票 ${job.invoiceNo} 已加入发送队列`)
  }

  const columns: ColumnDef<Invoice810Job>[] = [
    {
      accessorKey: "createdAt",
      header: "创建时间",
      cell: ({ row }) =>
        formatTime(new Date(row.original.createdAt).toISOString()),
    },
    { accessorKey: "partnerCode", header: "交易伙伴" },
    {
      accessorKey: "invoiceNo",
      header: "发票号 / 订单号",
      cell: ({ row }) => (
        <div>
          <strong className="font-mono">{row.original.invoiceNo}</strong>
          <div className="muted text-xs">
            PO: {row.original.poNumber || "—"}
            {row.original.asnNumber ? ` · ASN: ${row.original.asnNumber}` : ""}
          </div>
        </div>
      ),
    },
    {
      accessorKey: "totalAmount",
      header: "开票总额",
      cell: ({ row }) => (
        <span className="font-mono font-semibold">
          {row.original.currencyCode || "USD"} {row.original.totalAmount}
        </span>
      ),
    },
    { accessorKey: "lineCount", header: "行数" },
    {
      accessorKey: "status",
      header: "发送 / MDN 状态",
      cell: ({ row }) =>
        STATUS_LABELS[row.original.status] || row.original.status,
    },
    {
      id: "ack",
      header: "997 回执",
      cell: ({ row }) => (
        <FunctionalAckLabel
          eventId={row.original.eventId}
          view={row.original.functionalAck ?? undefined}
        />
      ),
    },
    {
      id: "actions",
      header: "操作",
      cell: ({ row }) => (
        <Button
          variant="outline"
          size="sm"
          onClick={() => openDetail(row.original)}
        >
          详情与发送
        </Button>
      ),
    },
  ]

  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="X12 810 · INVOICE & 3-WAY MATCH"
        title="发票记录"
        description="基于 BigDecimal 精确核算与 850/856 三单比对的正式 EDI 810 发票出站流水，支持人工复核发送与 997 追踪。"
        actions={
          <Button variant="outline" onClick={() => records.refresh()}>
            刷新列表
          </Button>
        }
      />

      <section className="surface space-y-4" aria-label="发票记录">
        <Feedback
          error={partners.error || records.error || action.error}
          notice={action.notice}
        />
        <div className="flex flex-wrap items-end gap-3">
          <Choice
            label="交易伙伴"
            value={partner}
            onChange={(v) => {
              setPartner(v)
              setPage(1)
            }}
            options={[
              ["", "全部伙伴"],
              ...(partners.data || []).map(
                (p) => [p.partnerCode, `${p.partnerCode} · ${p.partnerName}`] as [string, string]
              ),
            ]}
          />
          <Field label="发票号">
            <Input
              value={invoiceNo}
              onChange={(e) => {
                setInvoiceNo(e.target.value)
                setPage(1)
              }}
              placeholder="如 INV-2026-001"
            />
          </Field>
          <Field label="采购订单号 (PO)">
            <Input
              value={poNumber}
              onChange={(e) => {
                setPoNumber(e.target.value)
                setPage(1)
              }}
              placeholder="如 PO-9001"
            />
          </Field>
          <Choice
            label="状态"
            value={status}
            onChange={(v) => {
              setStatus(v)
              setPage(1)
            }}
            options={STATUS_OPTIONS}
          />
        </div>

        <DataTable
          columns={columns}
          rows={records.data?.items || []}
          loading={records.loading}
          page={page}
          size={size}
          total={records.data?.total || 0}
          onPage={setPage}
          onSize={(s) => {
            setSize(s)
            setPage(1)
          }}
        />
      </section>

      <Dialog open={!!selected} onOpenChange={(o) => !o && setSelected(null)}>
        <DialogContent className="max-w-3xl">
          <DialogHeader>
            <DialogTitle>
              810 发票详情 · {selected?.invoiceNo}（{selected?.partnerCode}）
            </DialogTitle>
            <DialogDescription>
              PO: {selected?.poNumber || "—"} · 金额: {selected?.currencyCode}{" "}
              {selected?.totalAmount} · 状态: {selected?.status}
            </DialogDescription>
          </DialogHeader>
          {selected && (
            <div className="space-y-4">
              {selected.detail && (
                <div className="rounded border bg-muted/30 p-3 text-xs">
                  {selected.detail}
                </div>
              )}
              {["READY", "ERROR", "UNCONFIRMED"].includes(selected.status) && (
                <div className="flex flex-wrap items-end gap-2 rounded border p-3">
                  <Field
                    label={
                      selected.status === "UNCONFIRMED"
                        ? "核对依据（必填，防重复开票）"
                        : "复核备注"
                    }
                  >
                    <Input
                      value={reviewNote}
                      onChange={(e) => setReviewNote(e.target.value)}
                      placeholder={
                        selected.status === "UNCONFIRMED"
                          ? "请确认伙伴未收到后再填写核对说明"
                          : "填写人工复核说明"
                      }
                    />
                  </Field>
                  <Button
                    disabled={!canHandle || action.busy}
                    onClick={() => handleSend(selected)}
                  >
                    确认发送至 AS2
                  </Button>
                </div>
              )}
              {attempts.length > 0 && (
                <div className="space-y-1">
                  <h4 className="text-xs font-semibold">发送尝试记录</h4>
                  <ul className="space-y-1 text-xs">
                    {attempts.map((a) => (
                      <li key={a.id} className="rounded border px-2 py-1">
                        <strong>{a.status}</strong> ·{" "}
                        {formatTime(new Date(a.startedAt).toISOString())} ·{" "}
                        {a.detail || a.reviewNote || "—"}
                      </li>
                    ))}
                  </ul>
                </div>
              )}
              {rawContent?.x12 && (
                <div className="space-y-1">
                  <h4 className="text-xs font-semibold">冻结 X12 810 原文</h4>
                  <pre className="max-h-60 overflow-auto rounded border bg-muted/40 p-2 text-xs">
                    {rawContent.x12}
                  </pre>
                </div>
              )}
            </div>
          )}
        </DialogContent>
      </Dialog>
    </div>
  )
}
