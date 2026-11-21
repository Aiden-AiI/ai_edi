import { As2TracePanel } from "@/components/edi/As2TracePanel"
import {
  useFunctionalAcks,
  FunctionalAckLabel,
  FunctionalAckDetails,
} from "@/components/edi/FunctionalAck"
import { useState, type ReactNode } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Choice, Feedback, Field, Loading } from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { useRemote, useAction } from "@/hooks/useRemote"
import { workflowsApi } from "@/services/workflows"
import { order855Api, order855Example } from "@/services/order855"
import type {
  ConfirmationConfig,
  ConfirmationJob,
  ConfirmationAttempt,
} from "@/services/order855"
const labels: Record<string, string> = {
  READY: "待确认发送",
  QUEUED: "已排队",
  SENDING: "发送中",
  SENT: "MDN已验证",
  ERROR: "发送失败",
  UNCONFIRMED: "送达待核对",
}
function State({ value }: { value: string }) {
  const color =
    value === "SENT"
      ? "text-emerald-700"
      : value === "ERROR" || value === "UNCONFIRMED"
        ? "text-amber-700"
        : "text-muted-foreground"
  return (
    <span className={color}>
      {value === "SENT"
        ? "✓ "
        : value === "ERROR" || value === "UNCONFIRMED"
          ? "⚠ "
          : "◷ "}
      {labels[value] || value}
    </span>
  )
}
export function Order855Panel({
  code,
  mode = "all",
  workflowEnabled = true,
  standalone = false,
  filters,
}: {
  code: string
  mode?: "all" | "port" | "conversion" | "records"
  workflowEnabled?: boolean
  standalone?: boolean
  filters?: ReactNode
}) {
  const [selected, setSelected] = useState<ConfirmationJob | null>(null)
  const selectedPartner = selected?.partnerCode || code
  const binding = useRemote(`${selectedPartner}:${mode}:binding`, () =>
    mode === "records" && selectedPartner
      ? workflowsApi.list(selectedPartner)
      : Promise.resolve(null)
  )
  const workflow = binding.data?.find((entry) => entry.code === "855")
  const config = useRemote(
    `${selectedPartner}:${mode}:${workflow?.installed}`,
    () =>
      mode === "records" && !selectedPartner
        ? Promise.resolve(null)
        : mode === "records" && !workflow?.installed
          ? Promise.resolve({
              enabled: false,
              autoSend: false,
              tokenConfigured: false,
              webhookPath: "",
            })
          : order855Api.config(selectedPartner)
  )
  const [draft, setDraft] = useState<ConfirmationConfig | null>(null)
  const [token, setToken] = useState("")
  const [page, setPage] = useState(1)
  const [purchaseOrder, setPurchaseOrder] = useState(
    () =>
      new URLSearchParams(window.location.hash.split("?")[1]).get(
        "purchaseOrder"
      ) || ""
  )
  const [query, setQuery] = useState(purchaseOrder)
  const [deliveryStatus, setDeliveryStatus] = useState("")
  const records = useRemote(
    `${code}:${page}:${mode}:${standalone}:${purchaseOrder}:${deliveryStatus}`,
    () =>
      mode === "all" || mode === "records"
        ? standalone
          ? order855Api.browse(code, page, purchaseOrder, deliveryStatus)
          : order855Api.page(code, page)
        : Promise.resolve({ items: [], total: 0, page, pageSize: 20 }),
    {
      pollIntervalMs: mode === "records" ? 10000 : 5000,
      shouldPoll: (value) =>
        mode === "records" ||
        value.items.some((j) => ["QUEUED", "SENDING"].includes(j.status)),
    }
  )
  const [source, setSource] = useState("")
  const [preview, setPreview] = useState("")
  const [businessPreview, setBusinessPreview] = useState("")
  const [attempts, setAttempts] = useState<ConfirmationAttempt[]>([])
  const [confirmed, setConfirmed] = useState(false)
  const [note, setNote] = useState("")
  const acks = useFunctionalAcks([
    ...(records.data?.items || []).map((j) => j.eventId),
    selected?.eventId,
    ...attempts.map((a) => a.eventId),
  ])
  const traceEventId =
    selected?.eventId || attempts.find((a) => a.eventId)?.eventId
  const action = useAction()
  const value = draft || config.data
  const columns: ColumnDef<ConfirmationJob>[] = [
    ...(standalone ? [{ accessorKey: "partnerCode", header: "交易伙伴" }] : []),
    { accessorKey: "orderId", header: "内部订单号" },
    { accessorKey: "purchaseOrder", header: "买方采购订单号" },
    {
      accessorKey: "status",
      header: "投递状态",
      cell: ({ row }) => <State value={row.original.status} />,
    },
    {
      id: "functionalAck",
      header: "997功能回执",
      cell: ({ row }) => (
        <FunctionalAckLabel
          eventId={row.original.eventId}
          view={
            row.original.eventId ? acks.data?.[row.original.eventId] : undefined
          }
          pending={acks.loading}
        />
      ),
    },
    {
      accessorKey: "updatedAt",
      header: "更新时间",
      cell: ({ row }) => new Date(row.original.updatedAt).toLocaleString(),
    },
    {
      id: "actions",
      header: "操作",
      cell: ({ row }) => (
        <Button
          size="sm"
          variant="outline"
          disabled={action.busy}
          onClick={() =>
            void action.run(async () => {
              const [job, history] = await Promise.all([
                order855Api.get(row.original.partnerCode, row.original.id),
                order855Api.attempts(row.original.partnerCode, row.original.id),
              ])
              setSelected(job)
              setAttempts(history)
              setConfirmed(false)
              setNote("")
            }, "855详情已加载")
          }
        >
          查看确认
        </Button>
      ),
    },
  ]
  if (mode !== "records" && config.loading) return <Loading />
  if (mode !== "records" && !value)
    return <Feedback error={config.error || "无法加载855配置"} />
  return (
    <section className="space-y-4 border-t pt-6" aria-label="855订单确认">
      {mode !== "records" && (
        <h3 className="section-title">
          {mode === "conversion"
            ? "855 MAP 业务映射预览"
            : "855 订单确认 · Webhook"}
        </h3>
      )}
      {mode !== "records" && (
        <p className="muted">
          内部系统提交 JSON，MAP
          按已保存规则生成855业务段，X12组装信封，无需XML节点。当前校验00/AC协议；202
          响应表示通知已保存，实际投递结果请在侧边栏的订单确认中查看。
        </p>
      )}
      <Feedback
        error={
          action.error ||
          config.error ||
          records.error ||
          binding.error ||
          acks.error
        }
        notice={action.notice}
      />
      {(mode === "all" || mode === "port") && (
        <div className="space-y-3 rounded border p-4">
          <label className="flex gap-2">
            <input
              type="checkbox"
              checked={value?.enabled ?? false}
              onChange={(e) =>
                setDraft({ ...value!, enabled: e.target.checked })
              }
            />
            启用 855 Webhook 接收与发送
          </label>
          <label className="flex gap-2">
            <input
              type="checkbox"
              checked={value?.autoSend ?? false}
              onChange={(e) =>
                setDraft({ ...value!, autoSend: e.target.checked })
              }
            />
            新收到的有效确认自动发送 855（开启后会向伙伴发送业务报文）
          </label>
          <p className="muted">
            已有待确认记录仍需手动发送。停用会暂停已排队任务，无法撤回已发出的请求。
          </p>
          <label className="block space-y-2">
            <span>
              Webhook Bearer 令牌{" "}
              {value?.tokenConfigured ? "（已配置，留空保留）" : "（尚未配置）"}
            </span>
            <Input
              type="password"
              autoComplete="new-password"
              value={token}
              onChange={(e) => setToken(e.target.value)}
              placeholder="32–128位字母、数字、下划线或短横线"
            />
          </label>
          <div className="flex flex-wrap gap-2">
            <Button
              variant="outline"
              onClick={() =>
                setToken(
                  Array.from(crypto.getRandomValues(new Uint8Array(32)), (n) =>
                    n.toString(16).padStart(2, "0")
                  ).join("")
                )
              }
            >
              生成随机令牌
            </Button>
            <Button
              variant="outline"
              disabled={!token}
              onClick={() =>
                void action.run(async () => {
                  await navigator.clipboard.writeText(token)
                }, "令牌已复制，请保存在内部系统的安全配置中")
              }
            >
              复制令牌
            </Button>
            <Button
              disabled={action.busy}
              onClick={() =>
                void action.run(
                  async () => {
                    const saved = await order855Api.save(code, {
                      enabled: value?.enabled ?? false,
                      autoSend: value?.autoSend ?? false,
                      webhookToken: token,
                    })
                    setDraft(saved)
                    setToken("")
                    config.refresh()
                  },
                  "855配置已保存",
                  { toast: true }
                )
              }
            >
              保存 855 配置
            </Button>
          </div>
          <p className="text-sm break-all">
            Webhook：<code>POST {value?.webhookPath}</code>
          </p>
          <p className="muted">
            与 EDI 共用端口，本地为 8091；内部系统应填写可访问的 HTTPS
            地址，并携带 Authorization: Bearer 令牌。保存后不回显令牌。
          </p>
        </div>
      )}
      {(mode === "all" || mode === "conversion") && (
        <details className="rounded border p-4">
          <summary className="cursor-pointer font-medium">
            JSON → 855 业务段及完整 X12 预览
          </summary>
          <div className="mt-4 space-y-3">
            <Button
              variant="outline"
              onClick={() => {
                setSource(order855Example)
                setPreview("")
                setBusinessPreview("")
              }}
            >
              载入提供的样例
            </Button>
            <label className="block">
              <span className="mb-2 block text-sm">OrderConfirmation JSON</span>
              <textarea
                className="min-h-64 w-full rounded border bg-background p-3 font-mono text-xs"
                value={source}
                onChange={(e) => {
                  setSource(e.target.value)
                  setPreview("")
                  setBusinessPreview("")
                }}
              />
            </label>
            <Button
              disabled={action.busy || !source.trim()}
              onClick={() =>
                void action.run(async () => {
                  setPreview("")
                  setBusinessPreview("")
                  const result = await order855Api.preview(code, source)
                  setPreview(result.x12)
                  const element = result.x12.startsWith("ISA")
                    ? result.x12[3]
                    : "*"
                  const terminator = result.x12.startsWith("ISA")
                    ? result.x12[105]
                    : "~"
                  setBusinessPreview(
                    (result.businessSegments || [])
                      .map(
                        (segment) =>
                          [segment.tag, ...segment.elements].join(element) +
                          terminator
                      )
                      .join("\n")
                  )
                }, "转换预览完成，未创建发送任务")
              }
            >
              校验并预览
            </Button>
            {businessPreview && (
              <div>
                <h4 className="font-medium">MAP 输出：855业务段</h4>
                <pre className="overflow-auto rounded bg-muted p-3 text-xs">
                  {businessPreview}
                </pre>
              </div>
            )}
            {preview && (
              <div>
                <h4 className="font-medium">
                  X12 输出：共用信封组装后的完整报文
                </h4>
                <pre className="overflow-auto rounded bg-muted p-3 text-xs">
                  {preview.replaceAll("~", "~\n").replaceAll("^", "^\n")}
                </pre>
              </div>
            )}
          </div>
        </details>
      )}
      {(mode === "all" || mode === "records") && (
        <>
          {!standalone && (
            <div className="flex justify-between">
              <h4 className="font-medium">订单确认</h4>
              <Button
                variant="outline"
                onClick={() => {
                  records.refresh()
                  acks.refresh()
                }}
              >
                刷新记录
              </Button>
            </div>
          )}
          {standalone && (
            <form
              className="filter-bar record-filter-bar"
              aria-label="筛选订单确认"
              onSubmit={(e) => {
                e.preventDefault()
                setPage(1)
                setPurchaseOrder(query.trim())
              }}
            >
              {filters}
              <Field label="采购订单号">
                <Input
                  type="search"
                  value={query}
                  onChange={(e) => setQuery(e.target.value)}
                  placeholder="按采购订单号查找确认"
                  maxLength={128}
                />
              </Field>
              <Choice
                label="投递状态"
                value={deliveryStatus}
                options={[["", "全部状态"], ...Object.entries(labels)]}
                onChange={(status) => {
                  setDeliveryStatus(status)
                  setPage(1)
                }}
              />
              <div className="filter-actions">
                <Button type="submit">查询</Button>
                <Button
                  type="button"
                  variant="outline"
                  onClick={() => {
                    setQuery("")
                    setPurchaseOrder("")
                    setDeliveryStatus("")
                    setPage(1)
                  }}
                >
                  重置
                </Button>
                <Button
                  type="button"
                  variant="outline"
                  onClick={() => {
                    records.refresh()
                    acks.refresh()
                  }}
                >
                  刷新
                </Button>
              </div>
            </form>
          )}
          <DataTable
            label="订单确认"
            rows={records.data?.items || []}
            columns={columns}
            loading={records.loading}
            total={records.data?.total || 0}
            page={page}
            size={20}
            onPage={setPage}
            sortable={false}
          />
          {selected && (
            <div className="space-y-3 rounded border p-4">
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h4 className="font-medium">
                  {selected.orderId} · <State value={selected.status} />
                </h4>
                <div className="flex gap-2">
                  <Button
                    variant="outline"
                    disabled={action.busy}
                    onClick={() =>
                      void action.run(async () => {
                        const [job, history] = await Promise.all([
                          order855Api.get(selected.partnerCode, selected.id),
                          order855Api.attempts(
                            selected.partnerCode,
                            selected.id
                          ),
                        ])
                        setSelected(job)
                        setAttempts(history)
                        setConfirmed(false)
                        acks.refresh()
                      }, "855详情已刷新")
                    }
                  >
                    刷新详情
                  </Button>
                  <Button variant="outline" onClick={() => setSelected(null)}>
                    关闭详情
                  </Button>
                </div>
              </div>
              <p className="text-sm">{selected.detail}</p>
              {traceEventId && (
                <As2TracePanel
                  key={traceEventId}
                  partner={selected.partnerCode}
                  eventId={traceEventId}
                  attempts={attempts.map((a) => ({
                    eventId: a.eventId,
                    label:
                      new Date(a.startedAt).toLocaleString() +
                      " · " +
                      (labels[a.status] || a.status),
                  }))}
                />
              )}
              <FunctionalAckDetails
                eventId={selected.eventId}
                view={
                  selected.eventId ? acks.data?.[selected.eventId] : undefined
                }
                pending={acks.loading}
                error={acks.error}
              />
              <a
                className="text-sm"
                href={
                  "#/order-sync?partner=" +
                  encodeURIComponent(selected.partnerCode) +
                  "&query=" +
                  encodeURIComponent(selected.purchaseOrder)
                }
              >
                按采购订单号查找原850订单 →
              </a>
              <p className="muted">业务确认：AC；MDN与997功能回执分别核对。</p>
              {selected.eventId && (
                <p className="text-sm break-all">
                  通信记录 ID：<code>{selected.eventId}</code> ·{" "}
                  <a
                    href={
                      "#/messages?partner=" +
                      encodeURIComponent(selected.partnerCode)
                    }
                  >
                    查看通信记录
                  </a>
                </p>
              )}
              <details>
                <summary className="cursor-pointer">原始 JSON</summary>
                <pre className="mt-2 max-h-96 overflow-auto bg-muted p-3 text-xs">
                  {selected.json}
                </pre>
              </details>
              <details open>
                <summary className="cursor-pointer">已冻结的 X12 报文</summary>
                <pre className="mt-2 max-h-96 overflow-auto bg-muted p-3 text-xs">
                  {selected.x12?.replaceAll("~", "~\n").replaceAll("^", "^\n")}
                </pre>
              </details>
              <details>
                <summary className="cursor-pointer">
                  发送尝试（{attempts.length}）
                </summary>
                {attempts.map((attempt) => (
                  <div key={attempt.id} className="border-b py-2 text-sm">
                    <FunctionalAckLabel
                      eventId={attempt.eventId}
                      view={
                        attempt.eventId
                          ? acks.data?.[attempt.eventId]
                          : undefined
                      }
                      pending={acks.loading}
                    />{" "}
                    · <State value={attempt.status} /> ·{" "}
                    {new Date(attempt.startedAt).toLocaleString()}
                    <p>{attempt.detail}</p>
                    <p className="muted">{attempt.reviewNote}</p>
                    {attempt.eventId && <code>{attempt.eventId}</code>}
                  </div>
                ))}
              </details>
              {["READY", "ERROR", "UNCONFIRMED"].includes(selected.status) && (
                <div className="space-y-3 border-t pt-3">
                  {selected.status === "UNCONFIRMED" && (
                    <label className="block space-y-2">
                      <span>对方未收到855的核对说明</span>
                      <Input
                        value={note}
                        maxLength={500}
                        onChange={(e) => setNote(e.target.value)}
                      />
                    </label>
                  )}
                  <label className="flex gap-2">
                    <input
                      type="checkbox"
                      checked={confirmed}
                      onChange={(e) => setConfirmed(e.target.checked)}
                    />
                    我已核对订单和报文，确认向该伙伴发送；结果待核对时已确认对方未收到
                  </label>
                  <Button
                    disabled={
                      action.busy ||
                      !value?.enabled ||
                      !workflowEnabled ||
                      (mode === "records" &&
                        (!workflow?.enabled ||
                          config.loading ||
                          binding.loading ||
                          !!config.error ||
                          !!binding.error)) ||
                      !confirmed ||
                      (selected.status === "UNCONFIRMED" && !note.trim())
                    }
                    onClick={() =>
                      void action.run(async () => {
                        await order855Api.send(
                          selected.partnerCode,
                          selected.id,
                          note
                        )
                        setSelected(
                          await order855Api.get(
                            selected.partnerCode,
                            selected.id
                          )
                        )
                        setConfirmed(false)
                        records.refresh()
                      }, "855已加入发送队列，请刷新查看结果")
                    }
                  >
                    确认发送 855
                  </Button>
                </div>
              )}
            </div>
          )}
        </>
      )}
    </section>
  )
}
