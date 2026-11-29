import { OrderTracePanel } from "./OrderTracePanel"
import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@workspace/ui/components/dialog"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"
import {
  Tabs,
  TabsList,
  TabsTrigger,
  TabsContent,
} from "@workspace/ui/components/tabs"
import {
  Sheet,
  SheetContent,
  SheetHeader,
  SheetTitle,
  SheetDescription,
} from "@workspace/ui/components/sheet"
import {
  Choice,
  Field,
  Feedback,
  JsonViewer,
  Confirmation,
  formData,
  formatTime,
} from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import {
  EdiStatusBadge,
  DistributorBadge,
} from "@/components/edi/EdiStatusBadge"
import { ProcessingTimeline } from "@/components/edi/ProcessingTimeline"
import { PageHeader } from "@/components/layout/PageHeader"
import { useRemote, useAction } from "@/hooks/useRemote"
import { goPartner } from "@/hooks/useRoute"
import { partnersApi, ordersApi, as2Api } from "@/services/edi"
import { opsApi } from "@/services/ops"
import type {
  OrderJob,
  OrderSource,
  OrderConfig,
  Preview,
  OrderLine,
} from "@/types/edi"

export function OrderSyncPage({
  partner,
  initialQuery = "",
  view,
  onView,
}: {
  partner: string
  initialQuery?: string
  view: string
  onView: (v: string) => void
}) {
  const [status, setStatus] = useState(""),
    [search, setSearch] = useState(initialQuery),
    [query, setQuery] = useState(initialQuery),
    [page, setPage] = useState(1),
    [size, setSize] = useState(20),
    [sourcePage, setSourcePage] = useState(1),
    [sourceSize, setSourceSize] = useState(10),
    [selected, setSelected] = useState<string[]>([]),
    [opened, setOpened] = useState<OrderJob | null>(null)
  const partners = useRemote("partners", partnersApi.list)
  const params = new URLSearchParams({ page: String(page), size: String(size) })
  if (partner) params.set("partner", partner)
  if (status) params.set("status", status)
  if (query) params.set("query", query)
  const sourcesParams = new URLSearchParams({
    page: String(sourcePage),
    size: String(sourceSize),
  })
  if (partner) sourcesParams.set("partner", partner)
  const jobs = useRemote(params.toString(), () => ordersApi.jobs(params), {
      pollIntervalMs: 10000,
    }),
    sources = useRemote(view === "sources" ? sourcesParams.toString() : "sources:inactive", () =>
      view === "sources" ? ordersApi.sources(sourcesParams) : Promise.resolve(null)
    ),
    config = useRemote(view === "config" ? partner : "config:inactive", () =>
      view === "config" && partner ? ordersApi.config(partner) : Promise.resolve(null)
    ),
    risks = useRemote(view === "risks" ? `risks:${partner}` : "risks:inactive", () =>
      view === "risks" ? opsApi.order850Risks(partner) : Promise.resolve(null)
    ),
    skus = useRemote(view === "risks" ? `skus:${partner}` : "skus:inactive", () =>
      view === "risks" ? opsApi.skuMappings(partner) : Promise.resolve(null)
    )
  const [riskNote, setRiskNote] = useState("人工核对商品、价格与地址无误")
  const [skuInput, setSkuInput] = useState({ partnerCode: partner, externalSku: "", internalSku: "", upc: "", itemName: "" })
  const action = useAction()
  const refresh = () => {
    if (view === "sources") sources.refresh()
    else if (view === "config") config.refresh()
    else if (view === "risks") {
      risks.refresh()
      skus.refresh()
    } else jobs.refresh()
    partners.refresh()
  }
  const p = partners.data?.find((p) => p.partnerCode === partner),
    counts = jobs.data?.counts || {}
  const stateOptions = [
    ["", "全部"],
    ["PENDING", "待推送"],
    ["SYNCED", "已同步"],
    ["ERROR", "同步失败"],
    ["UNCONFIRMED", "结果待核对"],
    ["DISPATCHING", "推送中"],
  ]
  const columns: ColumnDef<OrderJob>[] = [
    {
      id: "select",
      header: "选择",
      enableHiding: false,
      enableSorting: false,
      cell: ({ row }) => (
        <input
          type="checkbox"
          aria-label={`选择订单 ${row.original.orderId}`}
          disabled={
            !partner ||
            !["READY", "PAUSED", "ERROR"].includes(row.original.status) ||
            action.busy
          }
          checked={selected.includes(row.original.id)}
          onChange={(e) =>
            setSelected((s) =>
              e.target.checked
                ? [...s, row.original.id]
                : s.filter((id) => id !== row.original.id)
            )
          }
        />
      ),
    },
    {
      id: "index",
      header: "序号",
      enableSorting: false,
      cell: ({ row }) => (page - 1) * size + row.index + 1,
    },
    {
      accessorKey: "orderId",
      header: "订单信息",
      cell: ({ row }) => (
        <div>
          <button
            className="text-link font-semibold"
            onClick={() => setOpened(row.original)}
          >
            {row.original.orderId}
          </button>
          <span className="cell-meta">
            订单日期：{row.original.body.yt_order?.order_date}
          </span>
          <span className="cell-meta">
            接收环境：{row.original.usageIndicator === "T" ? "测试" : "生产"}
          </span>
          {row.original.reconcileBadge && (
            <span
              className={`mt-1 inline-block rounded border px-1.5 py-0.5 text-[11px] ${
                row.original.reconcileBadge.status === "MISMATCH"
                  ? "border-rose-200 bg-rose-50 text-rose-700"
                  : row.original.reconcileBadge.status === "OVERDUE"
                    ? "border-amber-200 bg-amber-50 text-amber-800"
                    : "border-emerald-200 bg-emerald-50 text-emerald-700"
              }`}
            >
              对账：{row.original.reconcileBadge.label}
              {row.original.reconcileBadge.openIssues > 0
                ? ` (${row.original.reconcileBadge.openIssues})`
                : ""}
            </span>
          )}
        </div>
      ),
    },
    {
      accessorKey: "partnerCode",
      header: "交易伙伴",
      cell: ({ row }) => (
        <div>
          <a
            href={
              "#/order-sync?partner=" +
              encodeURIComponent(row.original.partnerCode)
            }
          >
            {partners.data?.find(
              (p) => p.partnerCode === row.original.partnerCode
            )?.partnerName || row.original.partnerCode}
          </a>
          <span className="cell-meta">
            <DistributorBadge code={row.original.partnerCode} />
          </span>
          <span className="cell-meta">
            {row.original.body.yt_order?.distributor_id}
          </span>
        </div>
      ),
    },
    {
      id: "currentState",
      header: "当前订单状态",
      enableSorting: false,
      cell: ({ row }) => {
        const state = row.original.currentState
        return (
          <div className="min-w-44">
            <span className="font-medium">
              {state?.deliveryStatus === "SENT"
                ? "✓ "
                : state?.deliveryStatus === "ERROR" ||
                    state?.deliveryStatus === "UNCONFIRMED"
                  ? "⚠ "
                  : "◷ "}
              {state?.label || "状态加载中"}
            </span>
            {state?.confirmationStatus && (
              <span className="cell-meta">
                业务确认：{state.confirmationStatus}
              </span>
            )}
            {state?.confirmationId && (
              <a
                className="cell-meta text-link"
                href={
                  "#/confirmations?partner=" +
                  encodeURIComponent(row.original.partnerCode) +
                  "&purchaseOrder=" +
                  encodeURIComponent(row.original.orderId)
                }
              >
                查看855确认 →
              </a>
            )}
            {row.original.shipmentState && (
              <a
                className="cell-meta text-link"
                href={
                  "#/shipments?partner=" +
                  encodeURIComponent(row.original.partnerCode) +
                  "&purchaseOrder=" +
                  encodeURIComponent(row.original.orderId)
                }
              >
                {row.original.shipmentState.label} ·{" "}
                {row.original.shipmentState.notices}次ASN
              </a>
            )}
            <span className="cell-meta">{state?.detail}</span>
          </div>
        )
      },
    },
    {
      accessorKey: "status",
      header: "同步状态",
      cell: ({ row }) => (
        <div className="max-w-52">
          <EdiStatusBadge status={row.original.status} />
          <span className="cell-meta">{row.original.detail}</span>
        </div>
      ),
    },
    {
      id: "products",
      header: "商品信息",
      enableSorting: false,
      cell: ({ row }) => {
        const raw = row.original.body.yt_order?.yt_order_detail,
          items = Array.isArray(raw) ? raw : raw ? [raw] : []
        return (
          <div className="min-w-44">
            {items.slice(0, 2).map((l, i) => (
              <div key={i} className="mb-2">
                <strong>
                  {l.aces_part_name || l.distributor_sku || "未提供商品编码"}
                </strong>
                <span className="cell-meta">
                  分销商SKU：{l.distributor_sku || "—"}
                </span>
                <span className="cell-meta">
                  {l.quantity} {l.unit_of_measure} × {l.unit_price}
                </span>
              </div>
            ))}
            {items.length > 2 && (
              <span className="cell-meta">
                另有 {items.length - 2} 条商品，详情中查看
              </span>
            )}
          </div>
        )
      },
    },
    {
      id: "shipping",
      header: "收件人",
      enableSorting: false,
      cell: ({ row }) => {
        const shipping = row.original.body.yt_order?.yt_shipping_info
        return (
          <div>
            {shipping?.recipient_name || "—"}
            <span className="cell-meta">
              {[shipping?.city, shipping?.province, shipping?.country]
                .filter(Boolean)
                .join(" / ")}
            </span>
          </div>
        )
      },
    },
    {
      accessorKey: "timestamp",
      header: "状态更新时间",
      cell: ({ row }) => (
        <span className="text-xs whitespace-nowrap">
          {formatTime(row.original.timestamp)}
        </span>
      ),
    },
    {
      id: "actions",
      header: "操作",
      enableSorting: false,
      enableHiding: false,
      cell: ({ row }) => (
        <div className="space-y-2">
          <button className="text-link" onClick={() => setOpened(row.original)}>
            查看详情
          </button>
          {["READY", "PAUSED", "ERROR"].includes(row.original.status) && (
            <button
              className="text-link block"
              onClick={() => setOpened(row.original)}
            >
              {row.original.status === "ERROR" ? "核对后重试" : "推送订单"}
            </button>
          )}
        </div>
      ),
    },
  ]
  const sourceColumns: ColumnDef<OrderSource>[] = [
    {
      accessorKey: "timestamp",
      header: "接收时间",
      cell: ({ row }) => formatTime(row.original.timestamp),
    },
    { accessorKey: "partnerCode", header: "交易伙伴" },
    {
      accessorKey: "status",
      header: "校验状态",
      cell: ({ row }) => <EdiStatusBadge status={row.original.status} />,
    },
    {
      accessorKey: "messageId",
      header: "报文追踪编号 / AS2 Message-ID",
      cell: ({ row }) => (
        <span className="font-mono text-xs break-all">
          {row.original.messageId}
        </span>
      ),
    },
    { accessorKey: "detail", header: "接收处理摘要" },
    {
      id: "actions",
      header: "操作",
      enableHiding: false,
      cell: ({ row }) => <SourceLog source={row.original} />,
    },
  ]
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="X12 850 · PURCHASE ORDERS"
        title="订单同步"
        description="查看入站 850 采购订单转换与内部接口推送队列、报文执行轨迹与单据级手工核对。"
      />
      <section className="surface order-sync-page" aria-label="订单同步">
      <Feedback
        error={
          action.error ||
          partners.error ||
          jobs.error ||
          sources.error ||
          config.error
        }
        notice={action.notice}
      />
      <Tabs value={view} onValueChange={(v) => onView(String(v))}>
        <div className="order-tabs-header">
          <TabsList variant="line">
            <TabsTrigger value="orders">订单列表</TabsTrigger>
            <TabsTrigger value="sources">
              接收记录 {sources.data?.total || 0}
            </TabsTrigger>
            <TabsTrigger value="preview">转换预览</TabsTrigger>
            <TabsTrigger value="config">映射配置</TabsTrigger>
            <TabsTrigger value="risks">风控与 SKU</TabsTrigger>
          </TabsList>
          <Button variant="outline" onClick={refresh} disabled={action.busy}>
            刷新
          </Button>
        </div>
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
            onChange={(v) => {
              location.hash =
                "/order-sync?" +
                new URLSearchParams({ partner: v, view }).toString()
            }}
          />
          {view === "orders" && (
            <form
              className="order-filter-form"
              onSubmit={(e) => {
                e.preventDefault()
                setQuery(search)
                setPage(1)
                setSelected([])
              }}
            >
              <Field label="订单号">
                <Input
                  type="search"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  placeholder="输入订单号"
                />
              </Field>
              <Button type="submit">查询</Button>
              <Button
                type="button"
                variant="outline"
                onClick={() => {
                  setSearch("")
                  setQuery("")
                  setStatus("")
                  setPage(1)
                  setSelected([])
                  goPartner("order-sync", "")
                }}
              >
                重置
              </Button>
            </form>
          )}
        </div>
        {p && view === "config" && (
          <div className="order-partner-actions">
            <span>
              {!config.data?.enabled
                ? "推送未启用"
                : config.data.autoPush
                  ? "自动推送"
                  : "手动推送"}
            </span>
            <a href={"#/partners?partner=" + encodeURIComponent(partner)}>
              通信配置
            </a>
            <a href={"#/flows?partner=" + encodeURIComponent(partner)}>
              工作流配置
            </a>
          </div>
        )}
        <TabsContent value="orders">
          <div className="toolbar border-b pb-3">
            {stateOptions.map(([v, label]) => (
              <Button
                key={v}
                variant={status === v ? "secondary" : "ghost"}
                onClick={() => {
                  setStatus(v)
                  setPage(1)
                  setSelected([])
                }}
              >
                {label}{" "}
                <span className="text-xs text-muted-foreground">
                  {v === "PENDING"
                    ? (counts.READY || 0) + (counts.PAUSED || 0)
                    : v
                      ? counts[v] || 0
                      : Object.values(counts).reduce((a, b) => a + b, 0)}
                </span>
              </Button>
            ))}
          </div>
          {selected.length > 0 && (
            <form
              className="toolbar my-3"
              onSubmit={(e) => {
                const data = formData(e)
                void action.run(async () => {
                  await ordersApi.batch(
                    partner,
                    selected,
                    data.has("confirmed")
                  )
                  setSelected([])
                  refresh()
                }, "已执行批量推送，请逐单查看状态")
              }}
            >
              <span>已选 {selected.length} 张</span>
              <Confirmation />
              <Button
                type="submit"
                disabled={action.busy || selected.length > 50}
              >
                批量推送
              </Button>
            </form>
          )}
          <DataTable
            rows={jobs.data?.items || []}
            columns={columns}
            loading={jobs.loading}
            total={jobs.data?.total || 0}
            page={page}
            size={size}
            onPage={(p) => {
              setPage(p)
              setSelected([])
            }}
            onSize={(s) => {
              setSize(s)
              setPage(1)
              setSelected([])
            }}
            sortable={false}
            showLabel={false}
            label="850订单同步列表"
          />
        </TabsContent>
        <TabsContent value="sources">
          <DataTable
            rows={sources.data?.items || []}
            columns={sourceColumns}
            loading={sources.loading}
            total={sources.data?.total || 0}
            page={sourcePage}
            size={sourceSize}
            onPage={setSourcePage}
            onSize={(s) => {
              setSourceSize(s)
              setSourcePage(1)
            }}
            sortable={false}
            showLabel={false}
            label="850接收与校验记录"
          />
        </TabsContent>
        <TabsContent value="preview">
          {partner ? (
            <ConversionPreview partner={partner} />
          ) : (
            <ChoosePartner />
          )}
        </TabsContent>
        <TabsContent value="config">
          {partner && config.data ? (
            <SyncConfig
              key={partner + JSON.stringify(config.data)}
              partner={partner}
              config={config.data}
              refresh={config.refresh}
            />
          ) : (
            <ChoosePartner />
          )}
        </TabsContent>
        <TabsContent value="risks">
          <div className="space-y-4">
            <div className="rounded border p-4 space-y-3">
              <h3 className="text-sm font-semibold">850 入单前风控拦截与预警队列</h3>
              <Field label="人工审核说明">
                <Input value={riskNote} onChange={(e) => setRiskNote(e.target.value)} />
              </Field>
              {(risks.data || []).length === 0 ? (
                <p className="muted text-xs">暂无风控拦截或预警记录</p>
              ) : (
                <div className="space-y-2 text-xs">
                  {(risks.data || []).map((r) => (
                    <div key={r.id} className="rounded border p-3 flex flex-wrap items-center justify-between gap-2">
                      <div>
                        <strong>{r.partnerCode} · {r.orderId}</strong>{" "}
                        <EdiStatusBadge status={r.status} />
                        <div className="muted mt-1">{r.aiExplanation}</div>
                      </div>
                      {["BLOCKED", "WARNED"].includes(r.status) && (
                        <div className="flex gap-2">
                          <Button
                            size="sm"
                            disabled={action.busy}
                            onClick={() =>
                              void action.run(async () => {
                                await opsApi.approveOrder850Risk(r.jobId, riskNote)
                                risks.refresh()
                              }, "已放行风险订单")
                            }
                          >
                            确认放行
                          </Button>
                          <Button
                            size="sm"
                            variant="outline"
                            disabled={action.busy}
                            onClick={() =>
                              void action.run(async () => {
                                await opsApi.rejectOrder850Risk(r.jobId, riskNote)
                                risks.refresh()
                              }, "已驳回风险订单")
                            }
                          >
                            驳回拦截
                          </Button>
                        </div>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </div>
            <div className="rounded border p-4 space-y-3">
              <h3 className="text-sm font-semibold">SKU / UPC 智能映射台账</h3>
              <div className="grid gap-2 sm:grid-cols-4">
                <Input placeholder="伙伴编码" value={skuInput.partnerCode || partner} onChange={(e) => setSkuInput({ ...skuInput, partnerCode: e.target.value })} />
                <Input placeholder="伙伴 SKU" value={skuInput.externalSku} onChange={(e) => setSkuInput({ ...skuInput, externalSku: e.target.value })} />
                <Input placeholder="内部 SKU" value={skuInput.internalSku} onChange={(e) => setSkuInput({ ...skuInput, internalSku: e.target.value })} />
                <Button
                  size="sm"
                  disabled={action.busy}
                  onClick={() =>
                    void action.run(async () => {
                      await opsApi.confirmSkuMapping({
                        ...skuInput,
                        partnerCode: skuInput.partnerCode || partner,
                      })
                      skus.refresh()
                    }, "SKU 映射已确认入库")
                  }
                >
                  确认写入映射
                </Button>
              </div>
              {(skus.data || []).length > 0 && (
                <div className="space-y-1 text-xs">
                  {(skus.data || []).map((s) => (
                    <div key={`${s.partnerCode}:${s.externalSku}`} className="flex flex-wrap items-center justify-between border-b py-1">
                      <span className="font-mono">{s.partnerCode} · {s.externalSku} → {s.internalSku || "待确认"} ({s.status} · 置信度 {s.confidence})</span>
                      {s.status === "SUGGESTED" && s.internalSku && (
                        <Button
                          size="sm"
                          variant="ghost"
                          onClick={() =>
                            void action.run(async () => {
                              await opsApi.confirmSkuMapping({
                                partnerCode: s.partnerCode,
                                externalSku: s.externalSku,
                                upc: s.upc,
                                internalSku: s.internalSku,
                                itemName: s.itemName,
                              })
                              skus.refresh()
                            }, "已采纳推荐映射")
                          }
                        >
                          采纳推荐
                        </Button>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </div>
          </div>
        </TabsContent>
      </Tabs>
      <Dialog
        open={!!opened}
        onOpenChange={(v) => {
          if (!v) setOpened(null)
        }}
      >
        <DialogContent
          showCloseButton={false}
          className="flex max-h-[90dvh] w-[calc(100%-2rem)] max-w-[1120px] flex-col gap-0 rounded-md p-0 text-sm sm:max-w-[1120px]"
        >
          <DialogHeader className="shrink-0 border-b px-6 py-4">
            <div className="flex items-center justify-between gap-4">
              <DialogTitle className="text-lg font-semibold break-all">
                订单详情 · {opened?.orderId}
              </DialogTitle>
              <Button
                variant="ghost"
                size="sm"
                aria-label="关闭订单详情"
                onClick={() => setOpened(null)}
              >
                关闭
              </Button>
            </div>
            <DialogDescription>
              订单信息、商品明细、存档 JSON 与推送结果
            </DialogDescription>
          </DialogHeader>
          <div className="min-h-0 overflow-y-auto overscroll-contain px-6 py-5">
            {opened && (
              <OrderDetail
                job={opened}
                onUpdate={() => {
                  setOpened(null)
                  refresh()
                }}
              />
            )}
          </div>
        </DialogContent>
      </Dialog>
      </section>
    </div>
  )
}
function ChoosePartner() {
  return (
    <div className="empty my-6 rounded border border-dashed">
      <h2>请先选择交易伙伴</h2>
      <p>配置和预览会使用该伙伴的映射规则。</p>
    </div>
  )
}
function SourceLog({ source }: { source: OrderSource }) {
  const [open, setOpen] = useState(false)
  const run = useRemote(open ? source.id : "", () =>
    open ? ordersApi.run(source.partnerCode, source.id) : Promise.resolve(null)
  )
  return (
    <>
      <button className="text-link" onClick={() => setOpen(true)}>
        查看日志
      </button>
      <Sheet open={open} onOpenChange={setOpen}>
        <SheetContent className="w-full overflow-y-auto sm:max-w-2xl">
          <SheetHeader>
            <SheetTitle>报文执行日志</SheetTitle>
            <SheetDescription>
              实际工作流记录 · {source.partnerCode}
            </SheetDescription>
          </SheetHeader>
          <div className="p-5">
            <Feedback error={run.error} />
            {run.loading ? (
              <p>正在读取日志…</p>
            ) : run.data ? (
              <ProcessingTimeline run={run.data} />
            ) : (
              <p>暂无日志</p>
            )}
          </div>
        </SheetContent>
      </Sheet>
    </>
  )
}
function OrderDetail({
  job,
  onUpdate,
}: {
  job: OrderJob
  onUpdate: () => void
}) {
  const action = useAction()
  const order = job.body.yt_order || ({} as OrderJob["body"]["yt_order"]),
    shipping = order.yt_shipping_info
  const raw = order.yt_order_detail
  const lines = Array.isArray(raw) ? raw : raw ? [raw] : []
  const lineColumns: ColumnDef<OrderLine>[] = [
    { accessorKey: "line_number", header: "行号" },
    { accessorKey: "distributor_sku", header: "分销商 SKU" },
    { accessorKey: "aces_part_name", header: "本方料号" },
    {
      accessorKey: "description",
      header: "商品描述",
      cell: ({ getValue }) => (
        <span className="block max-w-80 break-words whitespace-normal">
          {String(getValue() || "—")}
        </span>
      ),
    },
    { accessorKey: "quantity", header: "数量" },
    { accessorKey: "unit_of_measure", header: "单位" },
    { accessorKey: "unit_price", header: "单价" },
  ]
  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center gap-3">
        <EdiStatusBadge status={job.status} />
        <span className="muted">交易伙伴：{job.partnerCode}</span>
        <span className="muted">更新时间：{formatTime(job.timestamp)}</span>
      </div>
      <div className="rounded border bg-muted/30 p-4">
        <h3 className="mb-2 font-medium">处理结果</h3>
        <p className="text-sm break-words whitespace-pre-wrap">
          {job.detail || "暂无处理信息"}
        </p>
      </div>
      <Feedback error={action.error} notice={action.notice} />
      <Tabs defaultValue="overview">
        <TabsList className="mb-4">
          <TabsTrigger value="overview">订单信息与商品</TabsTrigger>
          <TabsTrigger value="json">存档 JSON</TabsTrigger>
          <TabsTrigger value="trace">通信与报文链路</TabsTrigger>
        </TabsList>
        <TabsContent value="overview" className="space-y-5">
          <div className="grid gap-4 md:grid-cols-2">
            <section className="rounded border p-4">
              <h3 className="mb-3 font-medium">订单摘要</h3>
              <dl className="grid grid-cols-[90px_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
                <dt className="muted">订单号</dt>
                <dd className="break-all">{order.order_id || job.orderId}</dd>
                <dt className="muted">分销商</dt>
                <dd>{order.distributor_id || "—"}</dd>
                <dt className="muted">下单日期</dt>
                <dd>{order.order_date || "—"}</dd>
                <dt className="muted">订单类型</dt>
                <dd>{order.order_type || "—"}</dd>
                <dt className="muted">环境</dt>
                <dd>
                  {job.usageIndicator === "T"
                    ? "测试"
                    : job.usageIndicator === "P"
                      ? "生产"
                      : job.usageIndicator || "—"}
                </dd>
              </dl>
            </section>
            <section className="rounded border p-4">
              <h3 className="mb-3 font-medium">收货信息</h3>
              <dl className="grid grid-cols-[90px_minmax(0,1fr)] gap-x-4 gap-y-2 text-sm">
                {[
                  ["收件人", shipping?.recipient_name],
                  ["联系电话", shipping?.recipient_phone],
                  [
                    "地址",
                    [shipping?.address_line1, shipping?.address_line2]
                      .filter(Boolean)
                      .join(" "),
                  ],
                  [
                    "城市 / 州",
                    [shipping?.city, shipping?.province]
                      .filter(Boolean)
                      .join(" / "),
                  ],
                  [
                    "邮编 / 国家",
                    [shipping?.postal_code, shipping?.country]
                      .filter(Boolean)
                      .join(" / "),
                  ],
                ].map(([label, value]) => (
                  <div key={String(label)} className="contents">
                    <dt className="muted">{String(label)}</dt>
                    <dd className="break-words">
                      {value ? String(value) : "—"}
                    </dd>
                  </div>
                ))}
              </dl>
            </section>
          </div>
          <section>
            <h3 className="mb-3 font-medium">商品明细（{lines.length}条）</h3>
            <DataTable
              rows={lines}
              columns={lineColumns}
              sortable={false}
              label="订单商品明细"
            />
          </section>
        </TabsContent>
        <TabsContent value="trace">
          <OrderTracePanel key={job.id} job={job} />
        </TabsContent>
        <TabsContent value="json">
          <p className="muted mb-3">完整存档数据，包含所有商品及供应商字段。</p>
          <JsonViewer value={job.body} />
        </TabsContent>
      </Tabs>
      {["READY", "PAUSED", "ERROR"].includes(job.status) && (
        <form
          className="space-y-4"
          onSubmit={(e) => {
            const data = formData(e)
            void action.run(async () => {
              await ordersApi.push(
                job.partnerCode,
                job.id,
                data.has("confirmed")
              )
              onUpdate()
            }, "已执行推送")
          }}
        >
          <Confirmation text="确认向该伙伴绑定的内部接口推送；重试前已核对对端结果" />
          <Button type="submit" disabled={action.busy}>
            推送此订单
          </Button>
        </form>
      )}
      {job.status === "UNCONFIRMED" && (
        <form
          className="space-y-4"
          onSubmit={(e) => {
            const d = formData(e)
            void action.run(
              async () => {
                await ordersApi.reconcile(job.partnerCode, job.id, {
                  delivered: d.get("delivered") === "true",
                  confirmed: d.has("confirmed"),
                  evidence: String(d.get("evidence")),
                })
                onUpdate()
              },
              "已保存人工核对结果",
              { toast: true }
            )
          }}
        >
          <h3>核对内部系统结果</h3>
          <NativeChoice
            label="核对结果"
            name="delivered"
            options={[
              ["true", "内部系统已接收，标记已同步"],
              ["false", "确认未接收，允许手动重试"],
            ]}
          />
          <Field label="核对依据（5至1024字）">
            <Textarea name="evidence" minLength={5} maxLength={1024} required />
          </Field>
          <Confirmation />
          <Button type="submit" disabled={action.busy}>
            保存核对结果
          </Button>
        </form>
      )}
    </div>
  )
}
export function NativeChoice({
  name,
  label,
  options,
  value,
}: {
  name: string
  label: string
  options: [string, string][]
  value?: string
}) {
  const [v, setV] = useState(value || options[0][0])
  return (
    <Choice
      label={label}
      name={name}
      value={v}
      options={options}
      onChange={setV}
      required
    />
  )
}
function SyncConfig({
  partner,
  config,
  refresh,
}: {
  partner: string
  config: OrderConfig
  refresh: () => void
}) {
  const action = useAction()
  return (
    <div>
      <div className="section-head">
        <div>
          <h2>订单字段映射</h2>
        </div>
      </div>
      <Feedback error={action.error} notice={action.notice} />
      <form
        onSubmit={(e) => {
          const d = formData(e)
          const body = {
            ...config,
            ...Object.fromEntries(d),
            enabled: config.enabled,
            detailArray: false,
            forceBatch: config.forceBatch,
            autoPush: config.autoPush,
          } as unknown as OrderConfig
          void action.run(
            async () => {
              await ordersApi.saveConfig(partner, body)
              refresh()
            },
            "当前伙伴850配置已保存",
            { toast: true }
          )
        }}
      >
        <div className="form-grid max-w-6xl">
          {[
            ["distributorId", "内部系统分销商编码", "text"],
            ["supplierId", "供应商编码", "text"],
            ["country", "默认国家（报文未提供时）", "text"],
            ["shipVia", "默认配送方式", "text"],
            ["storeName", "默认店铺名称", "text"],
          ].map(([key, label, type]) => (
            <Field key={key} label={label}>
              <Input
                name={key}
                type={type}
                defaultValue={
                  key === "token"
                    ? ""
                    : String(config[key as keyof OrderConfig] ?? "")
                }
                placeholder={
                  key === "token"
                    ? config.tokenConfigured
                      ? "已配置，不回显"
                      : "尚未配置"
                    : undefined
                }
                required={["endpoint", "distributorId"].includes(key)}
                autoComplete={key === "token" ? "new-password" : undefined}
              />
            </Field>
          ))}
        </div>
        <div className="form-footer max-w-6xl">
          <p>
            <a
              className="text-link"
              href={"#/flows?partner=" + encodeURIComponent(partner)}
            >
              配置工作流 HTTP 节点 →
            </a>
          </p>
          <Button type="submit" disabled={action.busy}>
            保存映射配置
          </Button>
        </div>
      </form>
    </div>
  )
}
function ConversionPreview({ partner }: { partner: string }) {
  const [preview, setPreview] = useState<Preview | null>(null),
    action = useAction()
  return (
    <div>
      <Feedback error={action.error} notice={action.notice} />
      <form
        className="preview-tools"
        onSubmit={(e) => {
          const data = formData(e)
          void action.run(
            async () => setPreview(await ordersApi.preview(partner, data)),
            "转换完成，未创建任务、未调用内部接口"
          )
        }}
      >
        <Field label="850 原始报文（最大8MiB）">
          <Input type="file" name="file" required />
        </Field>
        <Button type="submit" disabled={action.busy}>
          校验并预览 XML / JSON
        </Button>
        <Button
          type="button"
          variant="outline"
          disabled={action.busy}
          onClick={() =>
            void action.run(async () => {
              const sample = await as2Api.sample(partner, "INBOUND")
              const data = new FormData()
              data.set(
                "file",
                new File([sample.content], sample.filename, {
                  type: "application/edi-x12",
                })
              )
              setPreview(await ordersApi.preview(partner, data))
            }, "入站850转换完成，未创建任务、未调用接口")
          }
        >
          生成入站850并预览
        </Button>
      </form>
      {preview && (
        <div className="space-y-4">
          <details open>
            <summary>订单 JSON（{preview.orders.length}张）</summary>
            <JsonViewer value={preview.orders.map((o) => o.json)} />
          </details>
          <details>
            <summary>X12 中间 XML（自研格式）</summary>
            <JsonViewer value={preview.xml} />
          </details>
        </div>
      )}
    </div>
  )
}
