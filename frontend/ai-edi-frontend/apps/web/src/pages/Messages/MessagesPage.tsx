import type { ArchiveTier } from "@/services/archive"
import { As2TracePanel } from "@/components/edi/As2TracePanel"
import { PageHeader } from "@/components/layout/PageHeader"
import { ReadableX12View } from "./ReadableX12View"
import {
  useFunctionalAcks,
  FunctionalAckLabel,
  FunctionalAckDetails,
} from "@/components/edi/FunctionalAck"
import { useMessageTransactionTypes } from "@/hooks/useMessageTransactionTypes"
import { CopyText } from "@/components/common/CopyText"
import {
  useCursorPages,
  defaultArchiveDates,
  archiveWindow,
  archiveDate,
} from "@/hooks/useCursorPages"
import { useEffect, useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Sheet,
  SheetContent,
  SheetHeader,
  SheetTitle,
  SheetDescription,
} from "@workspace/ui/components/sheet"
import {
  Tabs,
  TabsList,
  TabsTrigger,
  TabsContent,
} from "@workspace/ui/components/tabs"
import {
  Feedback,
  Loading,
  Choice,
  Field,
  JsonViewer,
  formatTime,
} from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import {
  EdiStatusBadge,
  ediStatusLabel,
  TransactionTypeBadge,
} from "@/components/edi/EdiStatusBadge"
import { useRemote } from "@/hooks/useRemote"
import { clearRememberedPartner } from "@/hooks/useRoute"
import { partnersApi, as2Api } from "@/services/edi"
import { monitoringApi } from "@/services/monitoring"
import type { MessageRecord, UnifiedMessageItem } from "@/types/monitoring"
import type { As2Event } from "@/types/edi"
export function MessagesPage({ partner = "" }: { partner?: string }) {
  const [autoRefresh, setAutoRefresh] = useState(true)
  const partners = useRemote("message-partners", () => partnersApi.list())
  const [selected, setSelected] = useState(partner),
    [tab, setTab] = useState(partner ? "as2" : "unified")
  const missingFromList =
    !!selected &&
    !!partners.data &&
    partners.data.length > 0 &&
    !partners.data.some((p) => p.partnerCode === selected)
  const activePartner = missingFromList ? "" : selected
  useEffect(() => {
    if (missingFromList) clearRememberedPartner()
  }, [missingFromList])
  const [query, setQuery] = useState(""),
    [status, setStatus] = useState(""),
    [direction, setDirection] = useState(""),
    [docType, setDocType] = useState("")
  const [page, setPage] = useState(1),
    [size, setSize] = useState(20)
  const [detail, setDetail] = useState(""),
    [event, setEvent] = useState<As2Event>()
  const [tier, setTier] = useState<ArchiveTier>("ACTIVE")
  const [dates, setDates] = useState(defaultArchiveDates)
  const eventNavigation = useCursorPages(
    `${activePartner}:${direction}:${docType}:${status}:${tier}:${query}:${size}:${dates.from}:${dates.to}`
  )
  const eventParams = new URLSearchParams({
    size: String(size),
    tier,
    cursor: eventNavigation.cursor,
    ...archiveWindow(dates.from, dates.to),
  })
  if (direction) eventParams.set("direction", direction)
  if (docType) eventParams.set("docType", docType)
  if (status) eventParams.set("status", status)
  if (query.trim()) eventParams.set("query", query.trim())
  const eventKey = "events:" + activePartner + ":" + eventParams
  const events = useRemote(
    eventKey,
    async () => ({
      ...(activePartner
        ? await as2Api.eventsCursor(activePartner, eventParams)
        : { items: [], nextCursor: null, hasMore: false, since: 0, until: 0 }),
      requestKey: eventKey,
    }),
    { pollIntervalMs: autoRefresh && tab === "as2" && activePartner ? 5000 : 0 }
  )
  const shownDates = { from: dates.from || archiveDate(events.data?.since), to: dates.to || archiveDate(events.data?.until) }
  const messages = useRemote(
    "messages:" + activePartner,
    () => monitoringApi.messages(activePartner),
    { pollIntervalMs: autoRefresh && tab === "database" ? 5000 : 0 }
  )
  const unifiedParams = new URLSearchParams({
    page: String(page),
    size: String(size),
  })
  if (activePartner) unifiedParams.set("partner", activePartner)
  if (direction) unifiedParams.set("direction", direction)
  if (docType) unifiedParams.set("docType", docType)
  if (status) unifiedParams.set("status", status)
  if (query.trim()) unifiedParams.set("query", query.trim())
  const unified = useRemote(
    tab === "unified" ? "unified:" + unifiedParams : "unified:skip",
    () =>
      tab === "unified"
        ? monitoringApi.unifiedMessages(unifiedParams)
        : Promise.resolve({ items: [], total: 0, page: 1, size }),
    { pollIntervalMs: autoRefresh && tab === "unified" ? 5000 : 0 }
  )
  const filter = (values: string[]) =>
    values.join(" ").toLowerCase().includes(query.trim().toLowerCase())
  const eventRows = (events.data?.items || []).map((x) => ({
    ...x.event,
    docTypes: x.metadata.docTypes,
    orderNumbers: x.metadata.orderNumbers,
  }))
  const acks = useFunctionalAcks(
    [
      ...eventRows.filter((e) => e.direction === "OUT").map((e) => e.id),
      event?.direction === "OUT" ? event.id : null,
    ],
    autoRefresh && tab === "as2"
  )
  const messageRows = (messages.data ?? []).filter(
    (x) =>
      (!status || x.status === status) &&
      (!direction || x.direction === direction) &&
      filter([
        x.messageNo,
        x.as2MessageId ?? "",
        x.errorMessage ?? "",
        x.partnerCode,
      ])
  )
  const resetPage = () => {
    setPage(1)
    eventNavigation.reset()
  }
  const count = messageRows.length
  const currentPage = Math.min(page, Math.max(1, Math.ceil(count / size)))
  const slice = <T,>(rows: T[]) =>
    rows.slice((currentPage - 1) * size, currentPage * size)
  const currentMessageRows = slice(messageRows)
  const transactionTypes = useMessageTransactionTypes(
    tab === "database"
      ? currentMessageRows.map((message) => message.messageNo)
      : []
  )
  const statuses =
    tab === "as2" || tab === "unified"
      ? [
          "RECEIVED",
          "DUPLICATE_RECEIVED",
          "RECEIVE_REJECTED",
          "MDN_NEGATIVE",
          "SENDING",
          "MDN_VERIFIED",
          "UNCONFIRMED",
          "RECEIVE_FAILED",
          "SEND_FAILED",
        ]
      : [...new Set((messages.data || []).map((x) => x.status))]
  const unifiedColumns: ColumnDef<UnifiedMessageItem>[] = [
    { accessorKey: "partnerCode", header: "伙伴" },
    {
      accessorKey: "messageId",
      header: "AS2 Message-ID",
      cell: ({ row }) => (
        <button
          className="text-left break-all text-primary"
          onClick={() =>
            setEvent({
              id: row.original.id,
              partnerCode: row.original.partnerCode,
              direction: row.original.direction,
              messageId: row.original.messageId,
              status: row.original.status,
              detail: row.original.detail,
              bytes: row.original.bytes,
              timestamp: row.original.timestamp,
            })
          }
        >
          {row.original.messageId || "—"}
        </button>
      ),
    },
    {
      id: "docType",
      header: "报文类型",
      enableSorting: false,
      cell: ({ row }) => (
        <div className="flex flex-wrap gap-1">
          {row.original.docTypes.length ? (
            row.original.docTypes.map((code) => (
              <TransactionTypeBadge key={code} code={code} />
            ))
          ) : (
            <span className="muted">未识别</span>
          )}
        </div>
      ),
    },
    {
      accessorKey: "direction",
      header: "方向",
      cell: ({ getValue }) => (getValue() === "IN" ? "接收" : "发送"),
    },
    {
      id: "orderNumbers",
      header: "订单号",
      cell: ({ row }) => row.original.orderNumbers.join("、") || "—",
    },
    {
      accessorKey: "status",
      header: "通信结果",
      cell: ({ row }) => <EdiStatusBadge status={row.original.status} />,
    },
    {
      id: "ackStatus",
      header: "997回执",
      cell: ({ row }) =>
        row.original.direction === "OUT"
          ? row.original.ackStatus
            ? <EdiStatusBadge status={row.original.ackStatus} />
            : "—"
          : "—",
    },
    { accessorKey: "bytes", header: "字节数" },
    {
      accessorKey: "timestamp",
      header: "时间",
      cell: ({ row }) => formatTime(row.original.timestamp),
    },
  ]
  const eventColumns: ColumnDef<
    As2Event & { docTypes: string[]; orderNumbers: string[] }
  >[] = [
    {
      accessorKey: "messageId",
      header: "AS2 Message-ID",
      cell: ({ row }) => (
        <button
          className="text-left break-all text-primary"
          onClick={() => setEvent(row.original)}
        >
          {row.original.messageId || "—"}
        </button>
      ),
    },
    {
      id: "docType",
      header: "报文类型",
      enableSorting: false,
      cell: ({ row }) => (
        <div className="flex flex-wrap gap-1">
          {row.original.docTypes.length ? (
            row.original.docTypes.map((code) => (
              <TransactionTypeBadge key={code} code={code} />
            ))
          ) : (
            <span className="muted">未识别</span>
          )}
        </div>
      ),
    },
    {
      accessorKey: "direction",
      header: "方向",
      cell: ({ getValue }) => (getValue() === "IN" ? "接收" : "发送"),
    },
    {
      id: "orderNumbers",
      header: "订单号",
      cell: ({ row }) => row.original.orderNumbers.join("、") || "—",
    },
    {
      accessorKey: "status",
      header: "通信结果",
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
      id: "functionalAck",
      header: "997功能回执",
      cell: ({ row }) =>
        row.original.direction === "OUT" ? (
          <FunctionalAckLabel
            eventId={row.original.id}
            view={acks.data?.[row.original.id]}
            pending={acks.loading}
          />
        ) : (
          "—"
        ),
    },
    { accessorKey: "bytes", header: "字节数" },
    {
      accessorKey: "timestamp",
      header: "时间",
      cell: ({ row }) => formatTime(row.original.timestamp),
    },
    {
      id: "actions",
      header: "操作",
      enableSorting: false,
      cell: ({ row }) => (
        <Button
          size="sm"
          variant="ghost"
          onClick={() => setEvent(row.original)}
        >
          查看详情
        </Button>
      ),
    },
  ]
  const columns: ColumnDef<MessageRecord>[] = [
    {
      accessorKey: "messageNo",
      header: "报文编号",
      cell: ({ row }) => (
        <button
          className="text-left text-primary"
          onClick={() => setDetail(row.original.messageNo)}
        >
          {row.original.messageNo}
        </button>
      ),
    },
    { accessorKey: "partnerCode", header: "伙伴" },
    {
      id: "docType",
      header: "报文类型",
      enableSorting: false,
      cell: ({ row }) => {
        const types = transactionTypes.data?.[row.original.messageNo] ?? []
        return (
          <div className="flex flex-wrap gap-1">
            {transactionTypes.loading ? (
              <span className="muted">读取中</span>
            ) : !transactionTypes.error && types.length ? (
              types.map((code) => <TransactionTypeBadge key={code} code={code} />)
            ) : (
              <span className="muted">未识别</span>
            )}
          </div>
        )
      },
    },
    {
      accessorKey: "direction",
      header: "方向",
      cell: ({ getValue }) => (getValue() === "INBOUND" ? "接收" : "发送"),
    },
    {
      accessorKey: "status",
      header: "处理状态",
      cell: ({ row }) => <EdiStatusBadge status={row.original.status} />,
    },
    { accessorKey: "mdnStatus", header: "MDN 状态" },
    { accessorKey: "errorMessage", header: "错误信息" },
    {
      accessorKey: "createTime",
      header: "创建时间",
      cell: ({ row }) => formatTime(row.original.createTime),
    },
    {
      accessorKey: "updateTime",
      header: "更新时间",
      cell: ({ row }) => formatTime(row.original.updateTime),
    },
    {
      id: "actions",
      header: "操作",
      enableSorting: false,
      cell: ({ row }) => (
        <Button
          size="sm"
          variant="ghost"
          onClick={() => setDetail(row.original.messageNo)}
        >
          详情与日志
        </Button>
      ),
    },
  ]
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="AS2 & X12 · DB INDEXED"
        title="报文记录"
        description="按数据库索引高效分页检索 AS2 通信事件与报文处理日志，在详情抽屉查看 MDN 链路与 X12 中文字典视图。"
        actions={
          <div className="flex items-center gap-3">
            <label className="flex items-center gap-2 text-xs text-muted-foreground">
              <input
                type="checkbox"
                checked={autoRefresh}
                onChange={(e) => setAutoRefresh(e.target.checked)}
              />
              自动刷新 · 5秒
            </label>
            <Button
              variant="outline"
              onClick={() => {
                unified.refresh()
                events.refresh()
                acks.refresh()
                messages.refresh()
                partners.refresh()
              }}
            >
              刷新记录
            </Button>
          </div>
        }
      />
      <section className="surface space-y-5">
      <details className="text-xs text-muted-foreground">
        <summary>如何查找伙伴报文与 Message-ID？</summary>
        <p className="mt-2">
          AS2通信事件记录每次实际收发（含重传）。报文处理记录来自edi_message数据库表，记录另一条报文处理链路的解析与执行状态，两者数据来源独立。
          Message-ID由发送方AS2软件自动生成，无需手工填写。选择交易伙伴即可浏览记录，方向选“接收”查看入站报文。订单详情的通信链路中可查看和复制Message-ID。这里按伙伴查询全部已保存事件并分页展示，无需先填写Message-ID。
        </p>
      </details>
      <Feedback
        error={
          partners.error ||
          (tab === "unified"
            ? unified.error
            : tab === "as2"
              ? events.error
              : messages.error)
        }
      />
      <Tabs
        value={tab}
        onValueChange={(v) => {
          setTab(String(v))
          setStatus("")
          resetPage()
        }}
      >
        <TabsList>
          <TabsTrigger value="unified">统一报文中心</TabsTrigger>
          <TabsTrigger value="as2">AS2 通信事件</TabsTrigger>
          <TabsTrigger value="database">报文处理记录</TabsTrigger>
        </TabsList>
        <div className="toolbar filter-bar mt-5">
          <Choice
            label="交易伙伴"
            value={activePartner}
            options={[
              ["", "全部 / 请选择伙伴"],
              ...(partners.data ?? []).map(
                (x) =>
                  [x.partnerCode, x.partnerName + " · " + x.partnerCode] as [
                    string,
                    string,
                  ]
              ),
            ]}
            onChange={(v) => {
              setSelected(v)
              setStatus("")
              resetPage()
            }}
          />
          {(tab === "as2" || tab === "unified") && (
            <Choice
              label="报文类型"
              value={docType}
              options={[
                ["", "全部类型"],
                ...["850", "855", "856", "846", "860", "865", "997", "810"].map(
                  (x) => [x, x] as [string, string]
                ),
              ]}
              onChange={(v) => {
                setDocType(v)
                resetPage()
              }}
            />
          )}
          <Field label="搜索记录">
            <Input
              type="search"
              value={query}
              placeholder={
                tab === "as2" || tab === "unified"
                  ? "可选：订单号 / Message-ID"
                  : "可选：订单号 / Message-ID / 错误信息"
              }
              onChange={(e) => {
                setQuery(e.target.value)
                resetPage()
              }}
            />
          </Field>
          <Choice
            label="状态"
            value={status}
            options={[
              ["", "全部状态"],
              ...statuses.map((status): [string, string] => [
                status,
                ediStatusLabel(status),
              ]),
            ]}
            onChange={(v) => {
              setStatus(v)
              resetPage()
            }}
          />
          <Choice
            label="方向"
            value={direction}
            options={[
              ["", "全部方向"],
              [tab === "database" ? "INBOUND" : "IN", "接收"],
              [tab === "database" ? "OUTBOUND" : "OUT", "发送"],
            ]}
            onChange={(v) => {
              setDirection(v)
              resetPage()
            }}
          />
          <Button
            variant="outline"
            onClick={() => {
              setQuery("")
              setStatus("")
              setDirection("")
              setDocType("")
              resetPage()
            }}
          >
            重置筛选
          </Button>
        </div>
        <TabsContent value="unified">
          <p className="muted my-4">
            跨伙伴统一视图：支持按伙伴、报文类型、方向、状态、订单号或 Message-ID 检索全量 AS2 索引事件并展示 997 回执状态。
          </p>
          <DataTable
            rows={unified.data?.items ?? []}
            columns={unifiedColumns}
            loading={unified.loading}
            total={unified.data?.total ?? 0}
            page={page}
            size={size}
            onPage={setPage}
            onSize={(v) => {
              setSize(v)
              resetPage()
            }}
            label="统一报文中心（跨伙伴后端分页）"
          />
        </TabsContent>
        <TabsContent value="as2">
          <p className="muted my-4">
            按伙伴和日期查询通信事件，每次最多31天；类型按报文ST01识别。
          </p>
          <div className="mb-4 flex flex-wrap gap-3">
            <Choice label="记录范围" value={tier} options={[["ACTIVE", "当前记录"], ["HISTORY", "历史归档"]]} onChange={(value) => { setTier(value as ArchiveTier); setDates(value === "HISTORY" ? { from: "", to: "" } : defaultArchiveDates()); resetPage() }} />
            <Field label="开始日期">
              <Input
                type="date"
                value={shownDates.from}
                onChange={(e) =>
                  setDates({ ...shownDates, from: e.target.value })
                }
              />
            </Field>
            <Field label="结束日期">
              <Input
                type="date"
                value={shownDates.to}
                onChange={(e) =>
                  setDates({ ...shownDates, to: e.target.value })
                }
              />
            </Field>
          </div>
          {activePartner ? (
            <DataTable
              rows={eventRows}
              columns={eventColumns}
              page={eventNavigation.page}
              size={size}
              hasMore={
                events.data?.requestKey === eventKey &&
                (events.data?.hasMore ?? false)
              }
              onPage={(target) =>
                eventNavigation.move(target, events.data?.nextCursor)
              }
              onSize={(v) => {
                setSize(v)
                resetPage()
              }}
              loading={
                events.loading ||
                (!!events.data && events.data.requestKey !== eventKey)
              }
              label="伙伴AS2通信事件（后端分页）"
            />
          ) : (
            <p className="empty">请选择交易伙伴查看通信事件</p>
          )}
        </TabsContent>
        <TabsContent value="database">
          <p className="muted my-4">
            来自 edi_message
            的最近200条。仅对返回集合搜索、过滤和分页，不代表全量记录；交易集、订单号与控制号在详情查看。加密AS2运行路径的记录请查看另一Tab。
          </p>
          <DataTable
            rows={currentMessageRows}
            columns={columns}
            loading={messages.loading}
            total={count}
            page={currentPage}
            size={size}
            onPage={setPage}
            onSize={(v) => {
              setSize(v)
              resetPage()
            }}
            label="数据库最近200条报文"
          />
        </TabsContent>
      </Tabs>
      {detail && (
        <MessageDetailSheet
          key={detail}
          messageNo={detail}
          close={() => setDetail("")}
        />
      )}
      <Sheet
        open={!!event}
        onOpenChange={(open) => {
          if (!open) setEvent(undefined)
        }}
      >
        <SheetContent className="w-full overflow-y-auto sm:max-w-3xl">
          <SheetHeader>
            <SheetTitle>AS2 通信详情</SheetTitle>
            <SheetDescription>协议事件，不代表订单业务结果</SheetDescription>
          </SheetHeader>
          {event && (
            <div className="space-y-4 p-6">
              <EdiStatusBadge status={event.status} />
              {event.direction === "OUT" && (
                <FunctionalAckDetails
                  eventId={event.id}
                  view={acks.data?.[event.id]}
                  pending={acks.loading}
                  error={acks.error}
                />
              )}
              <p className="font-mono break-all">{event.messageId}</p>
              <p className="whitespace-pre-wrap">{event.detail}</p>
              <div className="flex flex-wrap gap-2">
                <CopyText
                  value={event.messageId || ""}
                  label="复制 Message-ID"
                />
                <CopyText value={event.detail} label="复制处理信息" />
              </div>
              <As2TracePanel
                key={event.id}
                partner={event.partnerCode}
                eventId={event.id}
              />
              <ReadableX12View
                key={`readable-${event.id}`}
                partnerCode={event.partnerCode}
                eventId={event.id}
              />
              <JsonViewer value={event} />
              <a
                href={
                  "#/order-sync?partner=" +
                  encodeURIComponent(event.partnerCode)
                }
              >
                查看伙伴订单与执行日志 →
              </a>
            </div>
          )}
        </SheetContent>
      </Sheet>
      </section>
    </div>
  )
}
function MessageDetailSheet({
  messageNo,
  close,
}: {
  messageNo: string
  close: () => void
}) {
  const record = useRemote(messageNo, () => monitoringApi.detail(messageNo)),
    d = record.data
  return (
    <Sheet
      open
      onOpenChange={(open) => {
        if (!open) close()
      }}
    >
      <SheetContent className="w-full overflow-y-auto sm:max-w-4xl">
        <SheetHeader>
          <SheetTitle>报文详情 · {messageNo}</SheetTitle>
          <SheetDescription>真实报文、交易集与处理日志</SheetDescription>
        </SheetHeader>
        <div className="space-y-5 p-6">
          <Feedback error={record.error} />
          {record.error && (
            <Button variant="outline" onClick={record.refresh}>
              重新加载
            </Button>
          )}
          {record.loading ? (
            <Loading />
          ) : (
            d && (
              <Tabs defaultValue="overview">
                <TabsList>
                  <TabsTrigger value="overview">概要</TabsTrigger>
                  <TabsTrigger value="parsed">交易集数据</TabsTrigger>
                  <TabsTrigger value="logs">处理日志</TabsTrigger>
                </TabsList>
                <TabsContent value="overview">
                  <EdiStatusBadge status={d.message.status} />
                  <p className="mt-4">MDN：{d.message.mdnStatus}</p>
                  <Feedback error={d.message.errorMessage ?? undefined} />
                  <CopyText
                    value={
                      d.message.errorMessage ||
                      JSON.stringify(d.message, null, 2)
                    }
                  />
                  <JsonViewer value={d.message} />
                </TabsContent>
                <TabsContent value="parsed">
                  {d.interchanges.length ? (
                    d.interchanges.map((x) => (
                      <article className="surface my-4" key={x.id}>
                        <TransactionTypeBadge code={x.docType} />
                        <p>
                          订单号：{x.poNumber || "—"} · ISA / GS / ST：
                          {x.isaControl} / {x.gsControl} / {x.stControl}
                        </p>
                        <p>997：{x.ackStatus || "—"}</p>
                        <Feedback error={x.errorDetail ?? undefined} />
                        <JsonViewer value={x} />
                      </article>
                    ))
                  ) : (
                    <p className="empty">暂无交易集解析数据</p>
                  )}
                </TabsContent>
                <TabsContent value="logs">
                  {d.logs.length ? (
                    <ol className="timeline">
                      {d.logs.map((x) => (
                        <li key={x.id}>
                          <strong>{x.step}</strong>{" "}
                          <EdiStatusBadge status={x.result} />
                          <p>{x.detail}</p>
                          <small className="muted">
                            {formatTime(x.createTime)}
                          </small>
                        </li>
                      ))}
                    </ol>
                  ) : (
                    <p className="empty">暂无处理日志</p>
                  )}
                </TabsContent>
              </Tabs>
            )
          )}
        </div>
      </SheetContent>
    </Sheet>
  )
}
