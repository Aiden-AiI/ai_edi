import { useState } from "react"
import type { ColumnDef } from "@tanstack/react-table"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"
import {
  Choice,
  Feedback,
  Field,
  formatTime,
} from "@/components/common/Controls"
import { DataTable } from "@/components/common/DataTable"
import { hasPermission, usePrincipal } from "@/hooks/usePrincipal"
import { useAction, useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import {
  inventoryImapApi,
  type ImapChannelView,
  type ImapQuarantineItem,
} from "@/services/inventory846"

export function InventoryImapPanel() {
  const principal = usePrincipal()
  const canConfig = hasPermission(principal, "PARTNER_CONFIG")
  const canHandle = hasPermission(principal, "EXCEPTION_HANDLE")
  const channels = useRemote("imap-channels", inventoryImapApi.channels)
  const partners = useRemote("imap-partners", partnersApi.list)
  const [qStatus, setQStatus] = useState("OPEN")
  const [qPage, setQPage] = useState(1)
  const [qSize, setQSize] = useState(20)
  const quarantine = useRemote(`imap-q:${qStatus}:${qPage}:${qSize}`, () =>
    inventoryImapApi.quarantine(qStatus, qPage, qSize)
  )
  const action = useAction()

  const [editId, setEditId] = useState("")
  const [name, setName] = useState("")
  const [host, setHost] = useState("")
  const [port, setPort] = useState("993")
  const [sslMode, setSslMode] = useState<"IMAPS" | "STARTTLS" | "PLAIN">("IMAPS")
  const [username, setUsername] = useState("")
  const [password, setPassword] = useState("")
  const [folder, setFolder] = useState("INBOX")
  const [senders, setSenders] = useState("")
  const [rulesText, setRulesText] = useState("")
  const [pollInterval, setPollInterval] = useState("300")
  const [enabled, setEnabled] = useState(true)
  const [assignPartner, setAssignPartner] = useState<Record<string, string>>({})

  const loadForEdit = (ch: ImapChannelView) => {
    setEditId(ch.id)
    setName(ch.name)
    setHost(ch.host)
    setPort(String(ch.port))
    setSslMode(ch.sslMode)
    setUsername(ch.username)
    setPassword("")
    setFolder(ch.folder || "INBOX")
    setSenders((ch.allowedSenders || []).join("\n"))
    setRulesText(
      (ch.subjectRules || [])
        .map((r) => `${r.partnerCode}=${r.subjectRegex}`)
        .join("\n")
    )
    setPollInterval(String(ch.pollIntervalSeconds || 300))
    setEnabled(ch.enabled)
  }

  const resetForm = () => {
    setEditId("")
    setName("")
    setHost("")
    setPort("993")
    setSslMode("IMAPS")
    setUsername("")
    setPassword("")
    setFolder("INBOX")
    setSenders("")
    setRulesText("")
    setPollInterval("300")
    setEnabled(true)
  }

  const saveChannel = () => {
    void action.run(async () => {
      const subjectRules = rulesText
        .split(/\r?\n/)
        .map((l) => l.trim())
        .filter(Boolean)
        .map((line) => {
          const idx = line.indexOf("=")
          if (idx <= 0) {
            throw new Error(`主题路由规则格式应为 PARTNER=REGEX，错误行：${line}`)
          }
          return {
            partnerCode: line.slice(0, idx).trim(),
            subjectRegex: line.slice(idx + 1).trim(),
          }
        })
      await inventoryImapApi.saveChannel({
        id: editId || undefined,
        name: name.trim(),
        host: host.trim(),
        port: Number(port) || 993,
        sslMode,
        username: username.trim(),
        password: password || undefined,
        folder: folder.trim() || "INBOX",
        allowedSenders: senders
          .split(/\r?\n/)
          .map((s) => s.trim())
          .filter(Boolean),
        subjectRules,
        pollIntervalSeconds: Number(pollInterval) || 300,
        enabled,
      })
      resetForm()
      channels.refresh()
    }, "IMAP 邮箱通道已保存")
  }

  const qColumns: ColumnDef<ImapQuarantineItem>[] = [
    {
      accessorKey: "createdAt",
      header: "时间",
      cell: ({ row }) =>
        formatTime(new Date(row.original.createdAt).toISOString()),
    },
    {
      accessorKey: "subject",
      header: "邮件主题 / 发件人",
      cell: ({ row }) => (
        <div>
          <strong>{row.original.subject || "(无主题)"}</strong>
          <div className="muted text-xs">{row.original.sender}</div>
        </div>
      ),
    },
    { accessorKey: "attachmentName", header: "附件" },
    {
      accessorKey: "reasonCode",
      header: "隔离原因",
      cell: ({ row }) => (
        <div>
          <span className="font-mono text-xs">{row.original.reasonCode}</span>
          <div className="muted text-xs">{row.original.detail}</div>
        </div>
      ),
    },
    { accessorKey: "status", header: "状态" },
    {
      id: "ops",
      header: "处置",
      cell: ({ row }) =>
        row.original.status === "OPEN" ? (
          <div className="flex flex-wrap items-center gap-2">
            <select
              aria-label={`指派伙伴 ${row.original.id}`}
              className="rounded border px-2 py-1 text-xs"
              disabled={!canHandle || action.busy}
              value={assignPartner[row.original.id] || ""}
              onChange={(e) =>
                setAssignPartner((prev) => ({
                  ...prev,
                  [row.original.id]: e.target.value,
                }))
              }
            >
              <option value="">选择伙伴</option>
              {(partners.data || []).map((p) => (
                <option key={p.partnerCode} value={p.partnerCode}>
                  {p.partnerCode}
                </option>
              ))}
            </select>
            <Button
              size="sm"
              variant="outline"
              disabled={!canHandle || action.busy || !assignPartner[row.original.id]}
              onClick={() =>
                void action.run(async () => {
                  await inventoryImapApi.assignQuarantine(
                    row.original.id,
                    assignPartner[row.original.id]
                  )
                  quarantine.refresh()
                }, "已指派伙伴并入队 846 转换")
              }
            >
              指派入队
            </Button>
            <Button
              size="sm"
              variant="outline"
              disabled={!canHandle || action.busy}
              onClick={() =>
                void action.run(async () => {
                  await inventoryImapApi.discardQuarantine(
                    row.original.id,
                    "人工确认忽略"
                  )
                  quarantine.refresh()
                }, "已丢弃隔离邮件")
              }
            >
              丢弃
            </Button>
          </div>
        ) : (
          <span className="muted text-xs">
            {row.original.assignedPartner || "已处理"}
          </span>
        ),
    },
  ]

  return (
    <div className="space-y-5">
      <Feedback
        error={channels.error || quarantine.error || action.error}
        notice={action.notice}
      />

      <section className="surface space-y-4" aria-label="846 IMAP 邮箱通道">
        <div className="section-head">
          <div>
            <h3>IMAP 邮箱通道配置</h3>
            <p className="muted text-xs">
              支持加密存储邮箱密码、UID 持久化断点续传与按邮件主题正则路由至对应伙伴的 846 库存流水。
            </p>
          </div>
          {editId && (
            <Button variant="outline" size="sm" onClick={resetForm}>
              取消编辑
            </Button>
          )}
        </div>

        <div className="grid gap-3 md:grid-cols-3">
          <Field label="通道名称">
            <Input
              value={name}
              onChange={(e) => setName(e.target.value)}
              placeholder="如 仓库846库存邮箱"
            />
          </Field>
          <Field label="IMAP 服务器">
            <Input
              value={host}
              onChange={(e) => setHost(e.target.value)}
              placeholder="imap.example.com"
            />
          </Field>
          <Field label="端口">
            <Input value={port} onChange={(e) => setPort(e.target.value)} />
          </Field>
          <Choice
            label="加密模式"
            value={sslMode}
            onChange={(v) => setSslMode(v as "IMAPS" | "STARTTLS" | "PLAIN")}
            options={[
              ["IMAPS", "IMAPS (SSL/TLS)"],
              ["STARTTLS", "STARTTLS"],
              ["PLAIN", "明文 (仅测试)"],
            ]}
          />
          <Field label="账号">
            <Input
              value={username}
              onChange={(e) => setUsername(e.target.value)}
              placeholder="edi-846@example.com"
            />
          </Field>
          <Field label={editId ? "密码（留空则保留原密文）" : "密码"}>
            <Input
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
            />
          </Field>
          <Field label="邮箱文件夹">
            <Input value={folder} onChange={(e) => setFolder(e.target.value)} />
          </Field>
          <Field label="轮询间隔（秒）">
            <Input
              value={pollInterval}
              onChange={(e) => setPollInterval(e.target.value)}
            />
          </Field>
          <Choice
            label="启用状态"
            value={String(enabled)}
            onChange={(v) => setEnabled(v === "true")}
            options={[
              ["true", "启用"],
              ["false", "停用"],
            ]}
          />
        </div>

        <div className="grid gap-3 md:grid-cols-2">
          <Field label="发件人白名单（每行一个邮箱或 @域名）">
            <Textarea
              value={senders}
              onChange={(e) => setSenders(e.target.value)}
              placeholder="@warehouse.example.com"
            />
          </Field>
          <Field label="主题路由规则（每行 PARTNER=REGEX）">
            <Textarea
              value={rulesText}
              onChange={(e) => setRulesText(e.target.value)}
              placeholder="ACME=.*ACME.*846.*"
            />
          </Field>
        </div>

        <Button disabled={!canConfig || action.busy} onClick={saveChannel}>
          {editId ? "保存通道修改" : "新增 IMAP 通道"}
        </Button>

        {(channels.data || []).length > 0 && (
          <div className="space-y-2 pt-2">
            {(channels.data || []).map((ch) => (
              <div
                key={ch.id}
                className="flex flex-wrap items-center justify-between gap-2 rounded border p-3 text-sm"
              >
                <div>
                  <strong>{ch.name}</strong>{" "}
                  <span className="muted text-xs">
                    ({ch.host}:{ch.port} · {ch.sslMode} · {ch.username} ·{" "}
                    {ch.enabled ? "已启用" : "已停用"})
                  </span>
                </div>
                <div className="flex flex-wrap gap-2">
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={!canConfig || action.busy}
                    onClick={() => loadForEdit(ch)}
                  >
                    编辑
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={!canConfig || action.busy}
                    onClick={() =>
                      void action.run(async () => {
                        const r = await inventoryImapApi.testChannel(ch.id)
                        if (!r.success) throw new Error(r.detail)
                      }, "IMAP 连通性测试通过")
                    }
                  >
                    测通
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={!canHandle || action.busy}
                    onClick={() =>
                      void action.run(async () => {
                        const r = await inventoryImapApi.pollChannel(ch.id)
                        quarantine.refresh()
                        if (r.ingestedFiles === 0 && r.quarantinedFiles === 0 && r.detail?.includes("失败")) {
                          throw new Error(r.detail)
                        }
                      }, "已完成一次手动拉取")
                    }
                  >
                    立即拉取
                  </Button>
                  <Button
                    size="sm"
                    variant="outline"
                    disabled={!canConfig || action.busy}
                    onClick={() =>
                      void action.run(async () => {
                        await inventoryImapApi.deleteChannel(ch.id)
                        channels.refresh()
                      }, "通道已删除")
                    }
                  >
                    删除
                  </Button>
                </div>
              </div>
            ))}
          </div>
        )}
      </section>

      <section className="surface space-y-3" aria-label="846 邮件隔离区">
        <div className="section-head">
          <div>
            <h3>未匹配 / 异常邮件隔离区</h3>
            <p className="muted text-xs">
              零命中、多命中或非白名单发件人的邮件附件会落入隔离区，避免误路由至错误交易伙伴。
            </p>
          </div>
          <Choice
            label="隔离状态"
            value={qStatus}
            onChange={(v) => {
              setQStatus(v)
              setQPage(1)
            }}
            options={[
              ["OPEN", "待处理 (OPEN)"],
              ["ASSIGNED", "已指派 (ASSIGNED)"],
              ["DISCARDED", "已丢弃 (DISCARDED)"],
              ["", "全部"],
            ]}
          />
        </div>
        <DataTable
          columns={qColumns}
          rows={quarantine.data?.items || []}
          loading={quarantine.loading}
          page={qPage}
          size={qSize}
          total={quarantine.data?.total || 0}
          onPage={setQPage}
          onSize={(s) => {
            setQSize(s)
            setQPage(1)
          }}
        />
      </section>
    </div>
  )
}
