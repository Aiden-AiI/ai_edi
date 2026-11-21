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
const labels: Record<string, string> = {
  RECEIVED: "↓ 已接收",
  PROCESSING: "◷ 转换中",
  READY: "待确认发送",
  QUEUED: "◷ 发送排队",
  SENDING: "↑ 发送中",
  SENT: "✓ MDN已验证",
  ERROR: "! 转换失败",
  SEND_FAILED: "! 未发送",
  UNCONFIRMED: "? 送达待核对",
}
export function InventoryPage({ partner }: { partner: string }) {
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
    <section className="surface space-y-4" aria-label="库存同步">
      <div className="section-head">
        <div>
          <h2>库存同步</h2>
        </div>
      </div>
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
  )
}
