import type { ArchiveTier } from "@/services/archive"
import {
  useCursorPages,
  defaultArchiveDates,
  archiveWindow,
  archiveDate,
} from "@/hooks/useCursorPages"
import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { DataTable } from "@/components/common/DataTable"
import { Feedback, Choice } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { portLogsApi, type PortEntry, type PortSide } from "@/services/portLogs"
import { As2TracePanel } from "@/components/edi/As2TracePanel"
import { RawMessageDialog } from "@/components/edi/RawMessageDialog"
const statusLabels: Record<string, string> = {
  SUCCESS: "✓ 转换完成",
  RECEIVED: "↓ 已接收",
  ACCEPTED: "✓ 已保存",
  GENERATED: "✓ 已生成",
  SYNCED: "✓ 接口确认成功",
  SENT: "↑ 已发送",
  MDN_VERIFIED: "✓ MDN已验证",
  ERROR: "! 执行失败",
  INVALID: "! 校验失败",
  UNCONFIRMED: "? 结果待核对",
  SEND_FAILED: "! 未发送",
  NOT_ARCHIVED: "原文未存档",
  DISPATCHING: "◷ 请求已准备",
  MDN_ARCHIVED: "历史MDN存档",
  PARSED: "✓ 已解析",
}
const hints: Record<string, string> = {
  AS2: "输入为合作伙伴发来的X12或MDN，输出为我们发出的X12或MDN。997同样按实际收发方向展示。",
  X12: "850：输入X12、输出XML；855/856：输入业务段XML模型、输出带交换头的完整X12。",
  MAP: "展示执行时实际使用的来源模型和映射结果；预览测试不会进入业务输入输出列表。",
  CSV: "输入为原始CSV文件，输出为按表头逐行生成的XML；大文件保留完整下载，界面仅预览前64KiB。",
  REST: "输入为实际HTTP请求JSON，输出为内部接口响应；超时、截断及失败会明确标注。",
  WEBHOOK:
    "输入为已通过鉴权的JSON请求，输出为传入MAP的JSON；保存通知不代表已向伙伴发送。",
}
export function WorkflowPortLogs({
  partner,
  workflow,
  node,
  port,
  side,
}: {
  partner: string
  workflow: string
  node: string
  port: string
  side: PortSide
}) {
  const [tier, setTier] = useState<ArchiveTier>("ACTIVE")
  const [size, setSize] = useState(20)
  const [dates, setDates] = useState(defaultArchiveDates)
  const [draft, setDraft] = useState(""),
    [search, setSearch] = useState("")
  const [selected, setSelected] = useState<PortEntry>()
  const navigation = useCursorPages(
    `${partner}:${workflow}:${node}:${side}:${tier}:${search}:${size}:${dates.from}:${dates.to}`
  )
  const page = navigation.page
  const setPage = (target: number) =>
    navigation.move(target, records.data?.nextCursor)
  const key = `${partner}:${workflow}:${node}:${side}:${tier}:${search}:${navigation.cursor}:${size}:${dates.from}:${dates.to}`
  const records = useRemote(
    key,
    async () => ({
      ...(await portLogsApi.cursor(
        partner,
        workflow,
        node,
        side,
        search,
        size,
        navigation.cursor,
        archiveWindow(dates.from, dates.to).since,
        archiveWindow(dates.from, dates.to).until,
        tier
      )),
      requestKey: key,
    }),
    { pollIntervalMs: 5000, shouldPoll: (value) => value.importing || !search }
  )
  const shownDates = { from: dates.from || archiveDate(records.data?.since), to: dates.to || archiveDate(records.data?.until) }
  const columns: ColumnDef<PortEntry>[] = [
    {
      accessorKey: "timestamp",
      header: "时间",
      cell: ({ row }) =>
        row.original.timestamp
          ? new Date(row.original.timestamp).toLocaleString("zh-CN", {
              hour12: false,
            })
          : "历史时间未保存",
    },
    {
      accessorKey: "reference",
      header: "订单 / Message-ID",
      cell: ({ row }) => (
        <div className="max-w-72 break-all">
          <strong>{row.original.reference || "—"}</strong>
          <p className="text-xs text-muted-foreground">
            {row.original.executionId}
          </p>
        </div>
      ),
    },
    {
      accessorKey: "format",
      header: "格式",
      cell: ({ row }) => (
        <span className="font-mono">{row.original.format}</span>
      ),
    },
    {
      accessorKey: "status",
      header: "状态",
      cell: ({ row }) => (
        <span>{statusLabels[row.original.status] || row.original.status}</span>
      ),
    },
    {
      accessorKey: "detail",
      header: "说明",
      cell: ({ row }) => (
        <div className="max-w-md break-words">
          {row.original.detail}
          <p className="text-xs text-muted-foreground">
            {row.original.origin === "ARCHIVE"
              ? "历史存档 · 原节点编号未保存"
              : `执行快照 · 工作流版本 ${row.original.revision}`}
          </p>
        </div>
      ),
    },
    {
      id: "actions",
      header: "操作",
      cell: ({ row }) => (
        <Button
          variant="outline"
          size="sm"
          disabled={!row.original.rawAvailable}
          onClick={() => setSelected(row.original)}
        >
          {row.original.rawAvailable ? "查看原文" : "原文未保存"}
        </Button>
      ),
    },
  ]
  const label = side === "INPUT" ? "输入" : "输出"
  return (
    <section className="space-y-4" aria-label={`${port}${label}列表`}>
      <p className="text-sm text-muted-foreground">
        {hints[port] || "展示该节点的真实执行输入与输出存档。"}
      </p>
      <form
        className="flex flex-wrap items-end gap-2"
        onSubmit={(e) => {
          e.preventDefault()
          if (draft.trim() === search && page === 1) records.refresh()
          setSearch(draft.trim())
          setPage(1)
        }}
      >
        <Choice label="记录范围" value={tier} options={[["ACTIVE", "当前记录"], ["HISTORY", "历史归档"]]} onChange={(value) => { setTier(value as ArchiveTier); setDates(value === "HISTORY" ? { from: "", to: "" } : defaultArchiveDates()) }} />
        <label className="min-w-0 flex-1 space-y-1">
          <span className="text-sm">订单号 / 通信标识前缀</span>
          <Input
            type="search"
            value={draft}
            maxLength={128}
            onChange={(e) => setDraft(e.target.value)}
            placeholder="输入订单号或通信标识前缀"
          />
        </label>
        <label className="space-y-1">
          <span className="text-sm">开始日期</span>
          <Input
            type="date"
            value={shownDates.from}
            onChange={(e) => setDates({ ...shownDates, from: e.target.value })}
          />
        </label>
        <label className="space-y-1">
          <span className="text-sm">结束日期</span>
          <Input
            type="date"
            value={shownDates.to}
            onChange={(e) => setDates({ ...shownDates, to: e.target.value })}
          />
        </label>
        <Button type="submit" variant="outline">
          查询
        </Button>
        <Button type="button" variant="outline" onClick={records.refresh}>
          刷新
        </Button>
      </form>
      <p className="text-xs text-muted-foreground">
        搜索当前端口方向的存档正文、通信标识及关联订单号；MDN和997按真实收发关联匹配订单。关键词按普通文本匹配。
      </p>
      <Feedback
        error={records.error || records.data?.importError}
        notice={
          records.data?.importing
            ? "正在索引已有历史存档，列表会自动更新…"
            : undefined
        }
      />
      <DataTable
        rows={records.data?.items || []}
        columns={columns}
        loading={
          records.loading || (!!records.data && records.data.requestKey !== key)
        }
        hasMore={
          records.data?.requestKey === key && (records.data?.hasMore ?? false)
        }
        page={page}
        size={size}
        onPage={setPage}
        onSize={(value) => {
          setSize(value)
          setPage(1)
        }}
        sortable={false}
        label={`${port}${label}列表`}
      />
      {selected && (
        <RawMessageDialog
          key={selected.id}
          id={selected.id}
          title={`${port}${label} · ${selected.format} 原文`}
          format={selected.format}
          filename={`${port}-${side.toLowerCase()}-${selected.id}.${selected.format === "X12" ? "x12" : selected.format === "XML" ? "xml" : selected.format === "MDN" ? "eml" : selected.format === "JSON" ? "json" : "txt"}`}
          onClose={() => setSelected(undefined)}
          load={async () => {
            const raw = await portLogsApi.raw(
              partner,
              workflow,
              node,
              selected.id
            )
            return {
              body: raw.body,
              base64: raw.base64,
              bytes: raw.entry.bytes,
              sha256: raw.entry.sha256,
              note: raw.entry.detail,
              downloadUrl: raw.downloadUrl,
            }
          }}
          trace={
            port === "AS2" ? (
              <As2TracePanel partner={partner} eventId={selected.executionId} />
            ) : undefined
          }
        />
      )}
    </section>
  )
}
