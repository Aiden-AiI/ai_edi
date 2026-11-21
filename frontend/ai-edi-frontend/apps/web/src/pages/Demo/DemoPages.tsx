import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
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
import { demo } from "@/data/demo"
import type { DemoMessage, DemoOrder, DemoInventory } from "@/data/demo"
import { DataTable } from "@/components/common/DataTable"
import { Choice, Field, JsonViewer } from "@/components/common/Controls"
import {
  EdiStatusBadge,
  TransactionTypeBadge,
} from "@/components/edi/EdiStatusBadge"
import { lazy, Suspense } from "react"
const MessageTrend = lazy(() =>
  import("@/components/charts/MessageTrend").then((m) => ({
    default: m.MessageTrend,
  }))
)
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
type Notice = (s: string) => void
const pname = (id: string) => demo.partners.find((p) => p.id === id)?.name || id
export function DemoNotice() {
  return (
    <div className="demo-notice">
      交互演示 · 本页使用原型数据，不调用模型、不改变生产配置。真实数据请查看{" "}
      <a href="#/order-sync">订单同步</a>、<a href="#/partners">伙伴通信</a> 和{" "}
      <a href="#/flows">工作流</a>。
    </div>
  )
}
function DemoAction({
  children,
  notice,
  message,
}: {
  children: React.ReactNode
  notice: Notice
  message?: string
}) {
  return (
    <Button
      variant="outline"
      size="sm"
      onClick={() =>
        notice((message || String(children)) + "（模拟，未调用后端）")
      }
    >
      {children}
    </Button>
  )
}
export function DemoPages({
  page,
  notice,
  initialOrder,
  clearInitial,
}: {
  page: string
  notice: Notice
  initialOrder?: string
  clearInitial?: () => void
}) {
  const [detail, setDetail] = useState("")
  const find = (ref: string) => {
    if (ref.startsWith("INV-")) location.hash = "#/inventory"
    else if (ref === "orders") location.hash = "#/orders"
    else setDetail(ref)
  }
  return (
    <div className="page-stack">
      <DemoNotice />
      {page === "dashboard" ? (
        <Dashboard onOpen={find} />
      ) : page === "messages" ? (
        <section className="surface">
          <MessageTable onOpen={find} notice={notice} />
        </section>
      ) : page === "orders" ? (
        <OrderList onOpen={find} />
      ) : page === "inventory" ? (
        <Inventory notice={notice} />
      ) : page === "settings" ? (
        <Settings notice={notice} />
      ) : (
        <AiPage onOpen={find} />
      )}
      <Sheet
        open={!!detail || !!initialOrder}
        onOpenChange={(v) => {
          if (!v) {
            setDetail("")
            clearInitial?.()
          }
        }}
      >
        <SheetContent className="w-full overflow-y-auto sm:max-w-2xl">
          <SheetHeader>
            <SheetTitle>{detail || initialOrder} · 演示详情</SheetTitle>
            <SheetDescription>此面板不执行真实业务操作</SheetDescription>
          </SheetHeader>
          <div className="p-5">
            <DemoDetail detail={detail || initialOrder || ""} notice={notice} />
          </div>
        </SheetContent>
      </Sheet>
    </div>
  )
}
function Dashboard({ onOpen }: { onOpen: (s: string) => void }) {
  const total = demo.partners.reduce((a, p) => a + p.today.in + p.today.out, 0)
  return (
    <>
      <div className="metrics">
        {[
          ["今日报文", total.toLocaleString(), "接收 / 发送"],
          ["997 拒收", "3", "均来自 Contoso 855"],
          ["等待 MDN", "12", "最长等待4分钟"],
          ["超时未回855", "2", "按伙伴约定时限"],
          ["影子比对一致率", "99.6%", "与知行之桥逐字段比对"],
        ].map(([label, value, detail]) => (
          <div className="surface metric" key={label}>
            <span>{label}</span>
            <strong>{value}</strong>
            <small className="muted">{detail}</small>
          </div>
        ))}
      </div>
      <div className="two-cols dashboard-overview">
        <section className="surface">
          <div className="section-head">
            <h2>报文传输趋势</h2>
            <span className="muted">演示日 · 按小时统计</span>
          </div>
          <Suspense fallback={<p className="empty">加载趋势图…</p>}>
            <MessageTrend />
          </Suspense>
        </section>
        <section className="surface findings">
          <div className="section-head">
            <h2>待处理事项</h2>
            <a href="#/ai">全部7条 →</a>
          </div>
          <Findings onOpen={onOpen} limit={4} />
        </section>
      </div>
      <section className="surface">
        <div className="section-head">
          <h2>报文记录</h2>
          <a href="#/messages">报文追踪 →</a>
        </div>
        <MessageTable onOpen={onOpen} />
      </section>
      <section className="surface">
        <h2 className="section-title">伙伴概况</h2>
        <div className="form-grid mt-4">
          {demo.partners.map((p) => (
            <div className="rounded border p-3" key={p.id}>
              <strong>{p.name}</strong>{" "}
              <EdiStatusBadge
                status={
                  p.status === "err"
                    ? "ERROR"
                    : p.status === "warn"
                      ? "WARNING"
                      : "OK"
                }
              />
              <p className="muted">
                {p.as2Id} · 接收 {p.today.in} / 发送 {p.today.out}
              </p>
              {p.docs.map((d) => (
                <TransactionTypeBadge key={d} code={d} />
              ))}
            </div>
          ))}
        </div>
      </section>
    </>
  )
}
function Findings({
  onOpen,
  limit = 7,
}: {
  onOpen: (s: string) => void
  limit?: number
}) {
  return (
    <div className="findings">
      {demo.findings.slice(0, limit).map((f) => (
        <article key={f.title}>
          <EdiStatusBadge
            text={f.kind}
            status={
              f.level === "danger"
                ? "ERROR"
                : f.level === "warn"
                  ? "WARNING"
                  : "INFO"
            }
          />
          <h3 className="mt-2">{f.title}</h3>
          <p>{f.text}</p>
          <Button variant="outline" size="sm" onClick={() => onOpen(f.ref)}>
            {f.action}
          </Button>
        </article>
      ))}
    </div>
  )
}
function MessageTable({
  onOpen,
  notice,
}: {
  onOpen: (s: string) => void
  notice?: Notice
}) {
  const [partner, setPartner] = useState(""),
    [doc, setDoc] = useState(""),
    [level, setLevel] = useState(""),
    [query, setQuery] = useState(""),
    [page, setPage] = useState(1),
    [size, setSize] = useState(10),
    [selected, setSelected] = useState<string[]>([])
  const rows = demo.messages.filter(
    (m) =>
      (!partner || m.partner === partner) &&
      (!doc || m.doc === doc) &&
      (!level || m.level === level) &&
      (!query || (m.po + m.ctrl).toLowerCase().includes(query.toLowerCase()))
  )
  const reset = () => setPage(1)
  const columns: ColumnDef<DemoMessage>[] = [
    {
      id: "select",
      header: "选择",
      enableSorting: false,
      cell: ({ row }) => (
        <input
          aria-label={"选择 " + row.original.id}
          type="checkbox"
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
    { accessorKey: "time", header: "时间" },
    {
      accessorKey: "partner",
      header: "伙伴",
      cell: ({ row }) => pname(row.original.partner),
    },
    {
      accessorKey: "dir",
      header: "方向",
      cell: ({ row }) => (row.original.dir === "in" ? "接收" : "发送"),
    },
    {
      accessorKey: "doc",
      header: "单据",
      cell: ({ row }) => <TransactionTypeBadge code={row.original.doc} />,
    },
    {
      accessorKey: "po",
      header: "PO号",
      cell: ({ row }) => (
        <button className="text-link" onClick={() => onOpen(row.original.id)}>
          {row.original.po}
        </button>
      ),
    },
    { accessorKey: "ctrl", header: "ISA控制号" },
    { accessorKey: "size", header: "大小" },
    { accessorKey: "mdn", header: "MDN" },
    { accessorKey: "ack", header: "997" },
    {
      accessorKey: "status",
      header: "状态",
      cell: ({ row }) => (
        <EdiStatusBadge
          status={
            row.original.level === "danger"
              ? "ERROR"
              : row.original.level === "warn"
                ? "WARNING"
                : "OK"
          }
          text={row.original.status}
        />
      ),
    },
    {
      id: "actions",
      header: "操作",
      cell: ({ row }) => (
        <button className="text-link" onClick={() => onOpen(row.original.id)}>
          查看详情
        </button>
      ),
    },
  ]
  return (
    <>
      <div className="toolbar">
        <Choice
          label="交易伙伴"
          value={partner}
          onChange={(v) => {
            setPartner(v)
            reset()
          }}
          options={[
            ["", "全部伙伴"],
            ...demo.partners.map((p) => [p.id, p.name] as [string, string]),
          ]}
        />
        <Choice
          label="单据类型"
          value={doc}
          onChange={(v) => {
            setDoc(v)
            reset()
          }}
          options={[
            ["", "全部单据"],
            ...Object.entries(demo.docNames).map(
              ([c, n]) => [c, c + " " + n] as [string, string]
            ),
          ]}
        />
        <Choice
          label="处理状态"
          value={level}
          onChange={(v) => {
            setLevel(v)
            reset()
          }}
          options={[
            ["", "全部状态"],
            ["danger", "失败"],
            ["warn", "待处理"],
            ["ok", "成功"],
          ]}
        />
        <Field label="订单 / 控制号">
          <Input
            type="search"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value)
              reset()
            }}
            placeholder="PO号 / 控制号"
          />
        </Field>
        {notice && <DemoAction notice={notice}>按筛选导出 CSV</DemoAction>}
      </div>
      {selected.length > 0 && (
        <p className="muted mt-3">已选择 {selected.length} 条演示报文</p>
      )}
      <DataTable
        rows={rows.slice((page - 1) * size, page * size)}
        columns={columns}
        total={rows.length}
        page={page}
        size={size}
        onPage={setPage}
        onSize={(s) => {
          setSize(s)
          reset()
        }}
        label="EDI 报文列表"
      />
      <p className="muted mt-3">
        原型展示90天保留与50MB以上仅下载的策略；实际文件存储配置以服务器配置为准。
      </p>
    </>
  )
}
function OrderList({ onOpen }: { onOpen: (s: string) => void }) {
  const [partner, setPartner] = useState(""),
    [issue, setIssue] = useState(""),
    [page, setPage] = useState(1),
    [size, setSize] = useState(10)
  const rows = demo.orders.filter(
    (o) => (!partner || o.partner === partner) && (!issue || !!o.issue)
  )
  const cols: ColumnDef<DemoOrder>[] = [
    {
      accessorKey: "po",
      header: "订单",
      cell: ({ row }) => (
        <button className="text-link" onClick={() => onOpen(row.original.po)}>
          {row.original.po}
        </button>
      ),
    },
    {
      accessorKey: "partner",
      header: "伙伴",
      cell: ({ row }) => pname(row.original.partner),
    },
    { accessorKey: "date", header: "接收时间" },
    { accessorKey: "lines", header: "商品行数" },
    { accessorKey: "amount", header: "金额" },
    {
      id: "chain",
      header: "单据链路",
      cell: ({ row }) => (
        <div className="steps">
          {Object.entries(row.original.chain).map(([d, v]) => (
            <span key={d}>
              {d} · {v?.[1] || "未生成"}
            </span>
          ))}
        </div>
      ),
    },
    {
      id: "issue",
      header: "异常信息",
      cell: ({ row }) => row.original.issue?.text || "—",
    },
    {
      id: "actions",
      header: "操作",
      cell: ({ row }) => (
        <button className="text-link" onClick={() => onOpen(row.original.po)}>
          查看链路
        </button>
      ),
    },
  ]
  return (
    <section className="surface">
      <div className="toolbar">
        <Choice
          label="伙伴"
          value={partner}
          onChange={(v) => {
            setPartner(v)
            setPage(1)
          }}
          options={[
            ["", "全部伙伴"],
            ...demo.partners.map((p) => [p.id, p.name] as [string, string]),
          ]}
        />
        <Choice
          label="订单状态"
          value={issue}
          onChange={(v) => {
            setIssue(v)
            setPage(1)
          }}
          options={[
            ["", "全部订单"],
            ["1", "只看异常"],
          ]}
        />
      </div>
      <DataTable
        rows={rows.slice((page - 1) * size, page * size)}
        columns={cols}
        total={rows.length}
        page={page}
        size={size}
        onPage={setPage}
        onSize={setSize}
        label="订单业务链路"
      />
    </section>
  )
}
export function EdiSegmentViewer({ lines }: { lines: string[][] }) {
  return (
    <pre className="code-view">
      {lines.map(([cls, text, note], i) => (
        <span
          className={"edi-segment " + (cls === "err" ? "segment-error" : "")}
          key={i}
        >
          <strong>{text.split("*")[0]}</strong>
          {text.slice(text.indexOf("*"))}~
          {note && <em className="block">↳ {note}</em>}
        </span>
      ))}
    </pre>
  )
}
function AiAnalysisPanel({
  message,
  notice,
}: {
  message: DemoMessage
  notice: Notice
}) {
  return (
    <section className="partner-binding">
      <h3>AI 分析 · 演示</h3>
      {message.doc === "855" ? (
        <>
          <p>
            <strong>原因：</strong>
            ACK05预计交货日期是2026-10-06，004010要求20261006。
          </p>
          <p>
            <strong>证据：</strong>997 AK3 /
            AK4和映射发布记录。15:20发布的855映射v14遗漏日期转换，Contoso的3份855被拒收；其他伙伴v13未受影响。
          </p>
          <p>
            <strong>建议：</strong>ACK05加入 yyyy-MM-dd → yyyyMMdd
            转换，或回退v13；核对后重发PO-4471902 / 4471918 / 4471923。
          </p>
          <div className="toolbar mt-3">
            <DemoAction notice={notice}>生成映射修改草稿 v15</DemoAction>
            <DemoAction notice={notice}>回退到 v13</DemoAction>
          </div>
        </>
      ) : message.doc === "846" ? (
        <>
          <p>库存清零SKU占比1.8%，平时0.6%，已拦截。</p>
          <a href="#/inventory">查看库存检查结果 →</a>
        </>
      ) : (
        <>
          <p>
            YT-CX300单价$23.10，90天均价$37.40，低38%，其余13行正常。等待确认促销价。
          </p>
          <div className="toolbar mt-3">
            <DemoAction notice={notice}>确认价格并推送</DemoAction>
            <DemoAction notice={notice}>标记为价格错误</DemoAction>
          </div>
        </>
      )}
    </section>
  )
}
function MessageDetail({
  message,
  notice,
}: {
  message: DemoMessage
  notice: Notice
}) {
  const p = demo.partners.find((p) => p.id === message.partner)!
  const lines =
    demo.x12[message.id as keyof typeof demo.x12] || demo.x12["M-260930-10479"]
  return (
    <>
      <Tabs defaultValue="overview">
        <TabsList variant="line">
          <TabsTrigger value="overview">概要</TabsTrigger>
          <TabsTrigger value="raw">Raw EDI</TabsTrigger>
          <TabsTrigger value="ack">MDN / 997</TabsTrigger>
          <TabsTrigger value="logs">处理日志</TabsTrigger>
          <TabsTrigger value="ai">AI 分析</TabsTrigger>
        </TabsList>
        <TabsContent value="overview">
          <dl className="identity-list">
            {[
              ["编号", message.id],
              ["伙伴", p.name + " · " + p.as2Id],
              [
                "方向",
                message.dir === "in"
                  ? p.as2Id + " → " + demo.self.as2Id
                  : demo.self.as2Id + " → " + p.as2Id,
              ],
              ["单据", message.doc],
              ["PO号", message.po],
              [
                "ISA / GS / ST",
                message.ctrl + " / " + Number(message.ctrl) + " / 0001",
              ],
              [
                "AS2 Message-ID",
                "<" + message.id.toLowerCase() + "@edi.yt-example.com>",
              ],
              ["签名 / 加密", p.sign + " / " + p.encrypt],
              ["状态", message.status],
            ].map(([k, v]) => (
              <div key={k}>
                <dt>{k}</dt>
                <dd>{v}</dd>
              </div>
            ))}
          </dl>
          {message.ai && <AiAnalysisPanel message={message} notice={notice} />}
        </TabsContent>
        <TabsContent value="raw">
          <div className="section-head mt-3">
            <span className="muted">X12 004010 · 分隔符 * ~ &gt;</span>
            <DemoAction notice={notice}>下载原始报文</DemoAction>
          </div>
          <EdiSegmentViewer lines={lines} />
        </TabsContent>
        <TabsContent value="ack">
          <h3 className="section-title mt-4">AS2 MDN</h3>
          <p>
            {p.mdn} · {message.mdn}
          </p>
          <p className="muted">MIC sha-256, 9f2c…a1e7 · 一致（演示）</p>
          <h3 className="section-title mt-4">997 功能确认</h3>
          {message.ack.startsWith("拒收") ? (
            <EdiSegmentViewer
              lines={[
                "ST*997*0412",
                "AK1*PR*187",
                "AK2*855*0001",
                "AK3*ACK*4**8",
                "AK4*5*373*8*2026-10-06",
                "AK5*R*5",
                "AK9*R*1*1*0",
                "SE*9*0412",
              ].map((s) => [s.startsWith("AK4") ? "err" : "", s])}
            />
          ) : (
            <p>{message.ack}</p>
          )}
        </TabsContent>
        <TabsContent value="logs">
          <ol className="timeline">
            {(message.dir === "in"
              ? [
                  "AS2接收，解密验签通过",
                  "X12解析通过，回同步MDN",
                  "推送平台 POST /orders 返回201",
                ]
              : [
                  "从平台取得订单数据",
                  "映射855 v14生成X12",
                  "AS2发送，收到签名MDN",
                ]
            )
              .concat(
                message.ack.startsWith("拒收")
                  ? ["+00:41 收到997 AK5*R，单据被拒收"]
                  : []
              )
              .map((t) => (
                <li key={t}>
                  {message.time} · {t}（演示）
                </li>
              ))}
          </ol>
        </TabsContent>
        <TabsContent value="ai">
          <AiAnalysisPanel message={message} notice={notice} />
        </TabsContent>
      </Tabs>
      <div className="mt-5">
        <DemoAction
          notice={notice}
          message="加入重发队列，发送前重新生成控制号"
        >
          重新发送
        </DemoAction>
      </div>
    </>
  )
}
function DemoDetail({ detail, notice }: { detail: string; notice: Notice }) {
  const m = demo.messages.find((m) => m.id === detail)
  if (m) return <MessageDetail message={m} notice={notice} />
  const order = demo.orders.find((o) => o.po === detail)
  if (order)
    return (
      <>
        <p>平台订单 SO-{order.po.replace(/\D/g, "").slice(-6)}</p>
        <p>
          {order.lines} 行商品 · {order.amount}
        </p>
        <ol className="timeline">
          {Object.entries(order.chain).map(([doc, state]) => (
            <li key={doc}>
              <TransactionTypeBadge code={doc} />{" "}
              {state?.join(" · ") || "未生成"}
            </li>
          ))}
        </ol>
        {order.issue && (
          <section className="partner-binding">
            <h3>单据核对 · 演示</h3>
            <p>{order.issue.text}</p>
            {order.po === "FB-2026-55102" ? (
              <>
                <p>
                  YT-AX200订购600、发货600；YT-BX110订购600、发货580，差20件。出库单OUT-88213也为580，属实际短装；855未声明缺货。
                </p>
                <DemoAction notice={notice}>生成更正855草稿</DemoAction>
              </>
            ) : order.po === "PO-4471923" ? (
              <MessageDetail message={demo.messages[0]} notice={notice} />
            ) : (
              <div className="toolbar">
                <DemoAction notice={notice}>确认价格并推送</DemoAction>
                <DemoAction notice={notice}>标记为价格错误</DemoAction>
              </div>
            )}
          </section>
        )}
      </>
    )
  if (detail === "mapping")
    return (
      <>
        <h3>商品匹配 · 演示候选</h3>
        {[
          ["UPC 812345009921", "AX200 PRO 12PK", "YT-AX200-P12", "96%"],
          ["UPC 812345009938", "BX110 BLK", "YT-BX110-BK", "91%"],
          ["VP NW-55821", "DX500 KIT W/ CASE", "YT-DX500-K", "64%"],
        ].map(([id, desc, sku, c]) => (
          <article key={id} className="my-3 border p-3">
            <strong>{id}</strong>
            <p>
              {desc} → {sku} · {c}
            </p>
            <DemoAction notice={notice}>
              {c === "64%" ? "手动选择 SKU" : "确认匹配"}
            </DemoAction>
          </article>
        ))}
        <p className="muted">依据UPC、描述与历史对照；低于80%不预选。</p>
      </>
    )
  const p = demo.partners.find((p) => p.id === detail)
  if (p)
    return (
      <Tabs defaultValue="cert">
        <TabsList>
          <TabsTrigger value="as2">AS2</TabsTrigger>
          <TabsTrigger value="x12">X12</TabsTrigger>
          <TabsTrigger value="cert">证书</TabsTrigger>
          <TabsTrigger value="rules">规则</TabsTrigger>
        </TabsList>
        <TabsContent value="as2">
          <JsonViewer
            value={{
              as2Id: p.as2Id,
              self: demo.self,
              url: p.url,
              sign: p.sign,
              encrypt: p.encrypt,
              mdn: p.mdn,
            }}
          />
          <DemoAction notice={notice}>发送测试报文</DemoAction>
        </TabsContent>
        <TabsContent value="x12">
          <JsonViewer
            value={{
              isaQualifier: p.isaQual,
              isaId: p.isaId,
              gsId: p.gsId,
              version: "004010",
              usage: "P",
            }}
          />
        </TabsContent>
        <TabsContent value="cert">
          <JsonViewer value={p.cert} />
          <div className="toolbar">
            <DemoAction notice={notice}>上传新证书（并行期）</DemoAction>
            <DemoAction notice={notice}>下载本方公钥</DemoAction>
          </div>
        </TabsContent>
        <TabsContent value="rules">
          <p>
            855回复时限 {p.id === "CTS" ? 24 : 48}
            小时；856发货后2小时，层级S/O/P/I，SSCC-18；846每天
            {p.id === "FBK" ? "15:30" : "14:00"}
            ，清零上限1.2%；850单价偏离30%暂停。
          </p>
          <a href="#/ai">对比实施指南差异</a>
        </TabsContent>
        <DemoAction notice={notice}>保存演示伙伴</DemoAction>
      </Tabs>
    )
  return <p>暂无演示详情。</p>
}
function Inventory({ notice }: { notice: Notice }) {
  const [page, setPage] = useState(1),
    [size, setSize] = useState(10)
  const rows = [
    ["SKU数", "312,480", "312,902", "−0.1%"],
    ["库存总量", "48,210,330", "51,904,112", "−7.1%"],
    ["库存为0的SKU", "5,712（1.8%）", "1,902（0.6%）", "超出阈值1.2%"],
    ["变化超过90%", "5,064", "—", "需关注"],
    ["文件大小", "187.4MB", "186.9MB", "正常"],
  ]
  const cols: ColumnDef<DemoInventory>[] = [
    { accessorKey: "id", header: "批次" },
    {
      accessorKey: "partner",
      header: "伙伴",
      cell: ({ row }) => pname(row.original.partner),
    },
    { accessorKey: "time", header: "开始时间" },
    { accessorKey: "skus", header: "SKU数" },
    { accessorKey: "size", header: "文件大小" },
    {
      accessorKey: "status",
      header: "状态",
      cell: ({ row }) => (
        <EdiStatusBadge
          status={row.original.level === "warn" ? "WARNING" : "OK"}
          text={row.original.status}
        />
      ),
    },
  ]
  return (
    <>
      <section className="surface">
        <div className="section-head">
          <h2>Fabrikam · 当前库存批次</h2>
          <DemoAction notice={notice}>手动触发库存同步</DemoAction>
        </div>
        <div className="steps">
          {[
            "取数1,250页",
            "X12生成完成",
            "发送前检查未通过",
            "AS2待发送",
            "MDN待确认",
          ].map((s, i) => (
            <span className={i === 2 ? "active" : ""} key={s}>
              {i + 1} · {s}
            </span>
          ))}
        </div>
      </section>
      <div className="two-cols">
        <section className="surface">
          <h2 className="section-title">与上一份文件对比</h2>
          <DataTable
            rows={rows}
            columns={["指标", "本次", "上一份", "判定"].map((h, i) => ({
              id: String(i),
              header: h,
              accessorFn: (row: string[]) => row[i],
            }))}
            label="库存文件差异"
          />
          <p className="muted">演示阈值按伙伴单据规则配置。</p>
        </section>
        <section className="surface space-y-3">
          <h2 className="section-title">AI 分析 · 演示</h2>
          <p>
            5,712个清零SKU中，4,980来自WH-SZ02，上次该仓仅1,120。15:12–15:26接口超时312次，被当作0处理；其他仓库正常。
          </p>
          <p className="muted">
            依据逐SKU差异与接口日志。建议恢复后重跑，或该仓沿用上次数量。
          </p>
          <DemoAction notice={notice}>重新取数（WH-SZ02沿用上次）</DemoAction>
          <DemoAction notice={notice}>仍然发送</DemoAction>
        </section>
      </div>
      <section className="surface">
        <h2 className="section-title">最近库存同步</h2>
        <DataTable
          rows={demo.inventory.slice((page - 1) * size, page * size)}
          columns={cols}
          total={demo.inventory.length}
          page={page}
          size={size}
          onPage={setPage}
          onSize={setSize}
          label="库存同步记录"
        />
      </section>
    </>
  )
}
function Settings({ notice }: { notice: Notice }) {
  const fields = (data: string[][]) => (
    <div className="form-grid">
      {data.map(([label, value]) => (
        <Field label={label} key={label}>
          <Input defaultValue={value} />
        </Field>
      ))}
    </div>
  )
  return (
    <section className="surface">
      <Tabs defaultValue="self">
        <TabsList variant="line">
          {[
            ["self", "本方信息"],
            ["platform", "分销平台接口"],
            ["alert", "告警通知"],
            ["ai", "AI模型"],
            ["users", "用户权限"],
          ].map(([v, l]) => (
            <TabsTrigger key={v} value={v}>
              {l}
            </TabsTrigger>
          ))}
        </TabsList>
        <TabsContent value="self">
          <div className="mt-5 space-y-4">
            {fields([
              ["公司名称", demo.self.name],
              ["AS2 ID", demo.self.as2Id],
              ["接收 URL", demo.self.url],
              ["签名/解密私钥", "YTSUPPLY_2025.pfx · 到期2028-06-30"],
              ["私钥存储", "密钥库文件（数据库只保存引用）"],
            ])}
            <DemoAction notice={notice}>导入私钥</DemoAction>
          </div>
        </TabsContent>
        <TabsContent value="platform">
          <div className="mt-5 space-y-4">
            {fields([
              ["平台地址", "https://dist-platform.internal/api"],
              ["Client ID", "ai-edi"],
              ["回调", "https://edi.yt-example.com/api/platform/events"],
              ["分页大小", "250"],
            ])}
            <NativeChoice
              name="auth"
              label="认证方式"
              options={[["oauth", "OAuth2 客户端凭证"]]}
            />
            <DemoAction notice={notice}>测试连接</DemoAction>
          </div>
        </TabsContent>
        <TabsContent value="alert">
          <DataTable
            label="告警路由"
            rows={[
              ["997拒收、MDN失败", "企业微信+邮件", "EDI值班群"],
              ["846检查未通过", "企业微信", "值班群、库存组"],
              ["超时未回855", "每日核对日报", "订单组"],
              ["证书60天内到期", "邮件", "EDI管理员"],
              ["影子比对不一致", "钉钉", "开发组"],
            ]}
            columns={["事件", "通知渠道", "接收人"].map((h, i) => ({
              id: String(i),
              header: h,
              accessorFn: (row: string[]) => row[i],
            }))}
          />
        </TabsContent>
        <TabsContent value="ai">
          <div className="mt-5 space-y-4">
            <NativeChoice
              name="model"
              label="模型服务"
              options={[
                ["private", "私有部署"],
                ["external", "外部API"],
              ]}
            />
            {fields([
              ["模型地址", "http://llm.internal:8000/v1"],
              ["发送数据", "结构化摘要、差异和错误上下文（不发送整份报文）"],
              ["脱敏字段", "单价、金额、收货地址、联系人"],
              ["执行方式", "全部需人工确认"],
              ["诊断保留", "180天"],
            ])}
          </div>
        </TabsContent>
        <TabsContent value="users">
          <DataTable
            label="用户与权限"
            rows={[
              ["张工", "EDI管理员", "全部，包括伙伴、证书和映射发布"],
              ["李敏", "运营", "查看报文、确认建议、重新发送"],
              ["王磊", "只读", "查看报文和订单链路"],
            ]}
            columns={["用户", "角色", "权限"].map((h, i) => ({
              id: String(i),
              header: h,
              accessorFn: (row: string[]) => row[i],
            }))}
          />
        </TabsContent>
      </Tabs>
    </section>
  )
}
function AiPage({ onOpen }: { onOpen: (s: string) => void }) {
  const [chat, setChat] = useState([
      ["user", "PO 4471923 为什么还没确认？"],
      [
        "bot",
        "Contoso的855被997拒收：ACK05日期2026-10-06应为20261006。映射v14影响3张订单。依据documents、ack997与mapping.releases（演示）。",
      ],
    ]),
    [q, setQ] = useState("")
  const ask = (question: string) => {
    if (!question.trim()) return
    const answer = /856/.test(question)
      ? "PO-778120尚未发856，平台SO-778120待拣货无出库单，发货后2小时需发856。"
      : /855/.test(question)
        ? "上周Contoso有2张超时未回855：PO-4471650已71小时、4471702已50小时，平台均待审核。"
        : /证书|到期/.test(question)
          ? "Fabrikam 2026-11-11到期，剩42天；Contoso 2027-03-18，Northwind 2027-11-02。"
          : /拒收|997/.test(question)
            ? "今天3份997拒收，都是Contoso855，ACK05日期格式错误，与15:20映射v14有关。"
            : "原型仅内置示例回答，正式版本需要只读查询与模型服务。"
    setChat((c) => [
      ...c,
      ["user", question],
      ["bot", answer + "（本地演示，未执行查询）"],
    ])
    setQ("")
  }
  return (
    <div className="two-cols">
      <section className="surface">
        <div className="section-head">
          <h2>查询与诊断</h2>
          <a href="#/onboarding">对话接入伙伴 →</a>
        </div>
        <div className="chat-log" role="log" aria-live="polite">
          {chat.map(([who, text], i) => (
            <div key={i} className={"chat-message " + who}>
              <small className="muted">
                {who === "user" ? "你" : "演示助手"}
              </small>
              <p>{text}</p>
            </div>
          ))}
        </div>
        <div className="toolbar">
          {[
            "PO-778120发856了没",
            "上周哪些订单没回855",
            "哪个伙伴证书先到期",
            "今天有哪些997拒收",
          ].map((s) => (
            <Button size="sm" variant="outline" key={s} onClick={() => ask(s)}>
              {s}
            </Button>
          ))}
        </div>
        <form
          className="toolbar mt-4"
          onSubmit={(e) => {
            e.preventDefault()
            ask(q)
          }}
        >
          <Input
            aria-label="询问AI助手"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            placeholder="输入示例问题"
          />
          <Button type="submit">发送</Button>
        </form>
      </section>
      <section className="surface">
        <h2 className="section-title">待处理 AI 发现</h2>
        <Findings onOpen={onOpen} />
      </section>
    </div>
  )
}
