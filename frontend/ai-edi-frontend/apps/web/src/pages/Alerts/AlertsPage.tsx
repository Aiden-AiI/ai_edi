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
import { useAction, useRemote } from "@/hooks/useRemote"
import {
  opsApi,
  type AlertCategory,
  type AlertChannelView,
  type AlertDelivery,
  type AlertRule,
  type AlertSeverity,
  type CertificateExpiryItem,
} from "@/services/ops"

const CATEGORY_OPTIONS: [AlertCategory, string][] = [
  ["EXCEPTION", "EXCEPTION（统一异常告警）"],
  ["CERT_EXPIRY", "CERT_EXPIRY（证书到期预警）"],
  ["GATE846", "GATE846（846 质量闸门）"],
  ["SLA", "SLA（时效 SLA 预警）"],
]

const SEVERITY_OPTIONS: [AlertSeverity, string][] = [
  ["INFO", "INFO（提示及以上）"],
  ["WARN", "WARN（警告及严重）"],
  ["CRITICAL", "CRITICAL（仅严重）"],
]

const BUCKET_STYLES: Record<string, string> = {
  EXPIRED: "bg-rose-600 text-white border-rose-700",
  "1D": "bg-rose-50 text-rose-700 border-rose-200",
  "7D": "bg-amber-50 text-amber-800 border-amber-200",
  "30D": "bg-sky-50 text-sky-800 border-sky-200",
  OK: "bg-emerald-50 text-emerald-700 border-emerald-200",
}

function formatEpoch(ms: number | null | undefined): string {
  if (!ms || Number.isNaN(ms)) return "—"
  return formatTime(new Date(ms).toISOString())
}

export function AlertsPage() {
  const certs = useRemote("ops-certs", opsApi.certificateExpiry)
  const channels = useRemote("ops-channels", opsApi.alertChannels)
  const rules = useRemote("ops-rules", opsApi.alertRules)
  const [deliveryPage, setDeliveryPage] = useState(1)
  const deliveries = useRemote(`ops-deliveries-${deliveryPage}`, () =>
    opsApi.alertDeliveries(deliveryPage, 20)
  )

  const channelAction = useAction()
  const ruleAction = useAction()
  const scanAction = useAction()

  const [editingChannelId, setEditingChannelId] = useState("")
  const [channelName, setChannelName] = useState("")
  const [webhookUrl, setWebhookUrl] = useState("")
  const [secret, setSecret] = useState("")
  const [channelEnabled, setChannelEnabled] = useState(true)

  const [editingRuleId, setEditingRuleId] = useState("")
  const [ruleName, setRuleName] = useState("")
  const [rulePartner, setRulePartner] = useState("*")
  const [ruleDocType, setRuleDocType] = useState("*")
  const [ruleCategory, setRuleCategory] = useState<AlertCategory>("EXCEPTION")
  const [ruleSeverity, setRuleSeverity] = useState<AlertSeverity>("WARN")
  const [ruleChannelId, setRuleChannelId] = useState("")
  const [ruleDedupSeconds, setRuleDedupSeconds] = useState("600")
  const [ruleEnabled, setRuleEnabled] = useState(true)

  const [notice, setNotice] = useState("")

  const resetChannelForm = () => {
    setEditingChannelId("")
    setChannelName("")
    setWebhookUrl("")
    setSecret("")
    setChannelEnabled(true)
  }

  const resetRuleForm = () => {
    setEditingRuleId("")
    setRuleName("")
    setRulePartner("*")
    setRuleDocType("*")
    setRuleCategory("EXCEPTION")
    setRuleSeverity("WARN")
    setRuleDedupSeconds("600")
    setRuleEnabled(true)
  }

  const saveChannel = () =>
    void channelAction.run(async () => {
      setNotice("")
      if (!channelName.trim()) {
        throw new Error("请填写告警通道名称")
      }
      if (!editingChannelId && !webhookUrl.trim()) {
        throw new Error("新建告警通道必须填写钉钉 Webhook 地址")
      }
      const saved = await opsApi.saveAlertChannel({
        id: editingChannelId || undefined,
        name: channelName.trim(),
        channelType: "DINGTALK_ROBOT",
        enabled: channelEnabled,
        webhookUrl: webhookUrl.trim() || undefined,
        secret: secret.trim() || undefined,
      })
      resetChannelForm()
      setNotice(`已保存告警通道 ${saved.name}（脱敏地址：${saved.webhookMasked}）`)
      channels.refresh()
    }, "告警通道已保存")

  const testChannel = (ch: AlertChannelView) =>
    void channelAction.run(async () => {
      setNotice("")
      const res = await opsApi.testAlertChannel(ch.id)
      setNotice(
        res.success
          ? `测试告警已成功发送至「${ch.name}」`
          : `通道「${ch.name}」测试发送失败：${res.detail}`
      )
      deliveries.refresh()
    }, "通道测试已完成")

  const removeChannel = (id: string) =>
    void channelAction.run(async () => {
      setNotice("")
      await opsApi.deleteAlertChannel(id)
      if (editingChannelId === id) resetChannelForm()
      setNotice("告警通道已删除")
      channels.refresh()
    }, "告警通道已删除")

  const saveRule = () =>
    void ruleAction.run(async () => {
      setNotice("")
      const targetChannel =
        ruleChannelId || (channels.data && channels.data[0]?.id) || ""
      if (!ruleName.trim()) {
        throw new Error("请填写告警规则名称")
      }
      if (!targetChannel) {
        throw new Error("请先配置并选择一个钉钉告警通道")
      }
      const saved = await opsApi.saveAlertRule({
        id: editingRuleId || undefined,
        name: ruleName.trim(),
        partnerCode: rulePartner.trim() || "*",
        docType: ruleDocType.trim() || "*",
        eventCategory: ruleCategory,
        minSeverity: ruleSeverity,
        channelId: targetChannel,
        dedupWindowSeconds: Number(ruleDedupSeconds || 600),
        enabled: ruleEnabled,
      })
      resetRuleForm()
      setNotice(
        `已保存规则「${saved.name}」（去重窗口 ${saved.dedupWindowSeconds} 秒）`
      )
      rules.refresh()
    }, "告警规则已保存")

  const removeRule = (id: string) =>
    void ruleAction.run(async () => {
      setNotice("")
      await opsApi.deleteAlertRule(id)
      if (editingRuleId === id) resetRuleForm()
      setNotice("告警规则已删除")
      rules.refresh()
    }, "告警规则已删除")

  const runCertScan = () =>
    void scanAction.run(async () => {
      setNotice("")
      const res = await opsApi.triggerCertificateScan()
      setNotice(
        `已完成证书巡检：扫描 ${res.totalCertificates} 张证书，触发 ${res.alertsTriggered} 条预警`
      )
      certs.refresh()
      deliveries.refresh()
    }, "证书巡检已完成")

  const certColumns: ColumnDef<CertificateExpiryItem>[] = [
    {
      accessorKey: "alertBucket",
      header: "预警档位",
      cell: ({ getValue }) => {
        const b = String(getValue() || "OK")
        return (
          <span
            className={`inline-block rounded border px-1.5 py-0.5 text-[11px] font-semibold ${
              BUCKET_STYLES[b] || BUCKET_STYLES.OK
            }`}
          >
            {b}
          </span>
        )
      },
    },
    {
      accessorKey: "ownerType",
      header: "证书归属",
      cell: ({ row }) =>
        row.original.ownerType === "SELF"
          ? "本方 AS2 私钥"
          : `伙伴公钥 (${row.original.partnerCode})`,
    },
    {
      accessorKey: "subjectName",
      header: "证书主体",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue() || "—")}</span>
      ),
    },
    {
      accessorKey: "daysRemaining",
      header: "剩余天数",
      cell: ({ getValue }) => {
        const days = Number(getValue())
        return (
          <span className={days < 0 ? "font-semibold text-rose-600" : ""}>
            {days < 0 ? `已过期 ${Math.abs(days)} 天` : `${days} 天`}
          </span>
        )
      },
    },
    {
      accessorKey: "expiresAt",
      header: "到期时间",
      cell: ({ getValue }) => formatTime(String(getValue() || "")),
    },
    {
      accessorKey: "certStatus",
      header: "状态",
    },
  ]

  const deliveryColumns: ColumnDef<AlertDelivery>[] = [
    {
      accessorKey: "createdAt",
      header: "时间",
      cell: ({ getValue }) => formatEpoch(Number(getValue() || 0)),
    },
    {
      accessorKey: "status",
      header: "投递结果",
      cell: ({ row }) => (
        <div className="flex items-center gap-1.5">
          <span
            className={`inline-block rounded border px-1.5 py-0.5 text-[11px] font-medium ${
              row.original.status === "SENT"
                ? "bg-emerald-50 text-emerald-700 border-emerald-200"
                : "bg-rose-50 text-rose-700 border-rose-200"
            }`}
          >
            {row.original.status}
          </span>
          {row.original.suppressedCount > 0 ? (
            <span className="rounded border border-amber-200 bg-amber-50 px-1.5 py-0.5 text-[11px] text-amber-800">
              已合并 {row.original.suppressedCount} 次
            </span>
          ) : null}
        </div>
      ),
    },
    {
      accessorKey: "severity",
      header: "级别",
    },
    {
      accessorKey: "title",
      header: "告警标题",
    },
    {
      accessorKey: "dedupKey",
      header: "去重键",
      cell: ({ getValue }) => (
        <span className="font-mono text-xs">{String(getValue())}</span>
      ),
    },
    {
      accessorKey: "errorDetail",
      header: "回执说明",
      cell: ({ getValue }) => (
        <span className="text-xs text-muted-foreground">
          {String(getValue() || "—")}
        </span>
      ),
    },
  ]

  const channelOptions: [string, string][] = (channels.data || []).map((c) => [
    c.id,
    `${c.name}${c.enabled ? "" : " (已停用)"}`,
  ])
  const selectedChannelId =
    ruleChannelId || (channelOptions.length > 0 ? channelOptions[0][0] : "")

  const activeError =
    certs.error ||
    channels.error ||
    rules.error ||
    deliveries.error ||
    channelAction.error ||
    ruleAction.error ||
    scanAction.error

  return (
    <div className="space-y-6">
      <div className="workspace-heading flex flex-wrap items-start justify-between gap-4">
        <div>
          <span className="eyebrow">OPS ALERTS · DINGTALK & CERT EXPIRY</span>
          <h1>告警与证书</h1>
          <p className="workspace-description">
            配置钉钉群机器人加密通道与 10 分钟防轰炸合并规则，监控本方及全部交易伙伴 AS2 证书 30/7/1 天到期态势。
          </p>
        </div>
        <div className="heading-actions flex items-center gap-2">
          <Button
            type="button"
            variant="outline"
            onClick={() => {
              certs.refresh()
              channels.refresh()
              rules.refresh()
              deliveries.refresh()
            }}
          >
            刷新
          </Button>
          <Button
            type="button"
            disabled={scanAction.busy}
            onClick={runCertScan}
          >
            {scanAction.busy ? "扫描中..." : "立即扫描并触发预警"}
          </Button>
        </div>
      </div>

      <Feedback error={activeError} notice={notice} />

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>证书到期巡检看板</h2>
          <span className="muted text-xs">
            每天 08:00 自动巡检；支持 30D / 7D / 1D / EXPIRED 分档提醒
          </span>
        </div>
        {certs.data ? (
          <div className="grid gap-3 sm:grid-cols-5">
            <div className="rounded border p-3 text-xs">
              <span className="muted block">扫描证书总数</span>
              <strong className="text-lg">{certs.data.totalCertificates}</strong>
            </div>
            <div className="rounded border border-rose-200 bg-rose-50 p-3 text-xs">
              <span className="text-rose-700 block">已过期 (EXPIRED)</span>
              <strong className="text-lg text-rose-700">
                {certs.data.expiredCount}
              </strong>
            </div>
            <div className="rounded border border-rose-200 p-3 text-xs">
              <span className="text-rose-700 block">1 天内到期 (1D)</span>
              <strong className="text-lg">{certs.data.within1dCount}</strong>
            </div>
            <div className="rounded border border-amber-200 bg-amber-50 p-3 text-xs">
              <span className="text-amber-800 block">7 天内到期 (7D)</span>
              <strong className="text-lg text-amber-800">
                {certs.data.within7dCount}
              </strong>
            </div>
            <div className="rounded border border-sky-200 bg-sky-50 p-3 text-xs">
              <span className="text-sky-800 block">30 天内到期 (30D)</span>
              <strong className="text-lg text-sky-800">
                {certs.data.within30dCount}
              </strong>
            </div>
          </div>
        ) : null}

        <DataTable
          label="证书列表"
          rows={certs.data?.items || []}
          columns={certColumns}
          loading={certs.loading}
        />
      </section>

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>钉钉机器人告警通道</h2>
          <span className="muted text-xs">
            Webhook 与加签密钥采用 AES-GCM 加密持久化，列表返回严格脱敏
          </span>
        </div>
        <div className="grid gap-3 md:grid-cols-4">
          <Field label="通道名称">
            <Input
              value={channelName}
              onChange={(e) => setChannelName(e.target.value)}
              placeholder="如：核心 EDI 运维群"
            />
          </Field>
          <Field label="钉钉 Webhook 地址">
            <Input
              value={webhookUrl}
              onChange={(e) => setWebhookUrl(e.target.value)}
              placeholder={
                editingChannelId
                  ? "留空则保留现有 Webhook 地址"
                  : "https://oapi.dingtalk.com/robot/send?access_token=..."
              }
            />
          </Field>
          <Field label="加签密钥">
            <Input
              type="password"
              value={secret}
              onChange={(e) => setSecret(e.target.value)}
              placeholder="SEC 开头密钥（编辑留空保持原密钥）"
            />
          </Field>
          <div className="flex items-end gap-2">
            <label className="flex items-center gap-1.5 text-xs pb-2">
              <input
                type="checkbox"
                checked={channelEnabled}
                onChange={(e) => setChannelEnabled(e.target.checked)}
              />
              <span>启用</span>
            </label>
            <Button
              type="button"
              disabled={channelAction.busy}
              onClick={saveChannel}
            >
              {editingChannelId ? "更新通道" : "保存告警通道"}
            </Button>
            {editingChannelId ? (
              <Button type="button" variant="ghost" onClick={resetChannelForm}>
                取消
              </Button>
            ) : null}
          </div>
        </div>

        {(channels.data || []).length > 0 ? (
          <div className="space-y-2">
            {(channels.data || []).map((ch) => (
              <div
                key={ch.id}
                className="flex flex-wrap items-center justify-between gap-2 rounded border p-3 text-xs"
              >
                <div className="space-y-0.5">
                  <div className="font-semibold">
                    {ch.name} ·{" "}
                    <span className={ch.enabled ? "text-emerald-700" : "text-muted-foreground"}>
                      {ch.enabled ? "已启用" : "已停用"}
                    </span>
                  </div>
                  <div className="font-mono text-muted-foreground">
                    {ch.webhookMasked || "—"} ·{" "}
                    {ch.secretConfigured ? "加签密钥已加密配置" : "无加签密钥"}
                  </div>
                </div>
                <div className="flex items-center gap-2">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={channelAction.busy}
                    onClick={() => testChannel(ch)}
                  >
                    发送测试
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    onClick={() => {
                      setEditingChannelId(ch.id)
                      setChannelName(ch.name)
                      setWebhookUrl("")
                      setSecret("")
                      setChannelEnabled(ch.enabled)
                    }}
                  >
                    编辑
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    disabled={channelAction.busy}
                    onClick={() => removeChannel(ch.id)}
                  >
                    删除
                  </Button>
                </div>
              </div>
            ))}
          </div>
        ) : null}
      </section>

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>告警订阅与合并防轰炸规则</h2>
          <span className="muted text-xs">
            默认同一规则与去重键在 600 秒（10 分钟）内仅外发 1 条，其余计入合并计数
          </span>
        </div>
        <div className="grid gap-3 md:grid-cols-4">
          <Field label="规则名称">
            <Input
              value={ruleName}
              onChange={(e) => setRuleName(e.target.value)}
              placeholder="如：全伙伴异常提醒"
            />
          </Field>
          <Field label="匹配伙伴">
            <Input
              value={rulePartner}
              onChange={(e) => setRulePartner(e.target.value)}
              placeholder="* 表示全部伙伴"
            />
          </Field>
          <Field label="匹配单据">
            <Input
              value={ruleDocType}
              onChange={(e) => setRuleDocType(e.target.value)}
              placeholder="* 表示全部单据"
            />
          </Field>
          <Choice
            label="事件类别"
            value={ruleCategory}
            options={CATEGORY_OPTIONS}
            onChange={(v) => setRuleCategory(v as AlertCategory)}
          />
          <Choice
            label="最低级别"
            value={ruleSeverity}
            options={SEVERITY_OPTIONS}
            onChange={(v) => setRuleSeverity(v as AlertSeverity)}
          />
          <Choice
            label="投递通道"
            value={selectedChannelId}
            options={
              channelOptions.length > 0 ? channelOptions : [["", "暂无可用通道"]]
            }
            onChange={setRuleChannelId}
          />
          <Field label="合并窗口（秒）">
            <Input
              type="number"
              min={0}
              max={86400}
              value={ruleDedupSeconds}
              onChange={(e) => setRuleDedupSeconds(e.target.value)}
            />
          </Field>
          <div className="flex items-end gap-2">
            <label className="flex items-center gap-1.5 text-xs pb-2">
              <input
                type="checkbox"
                checked={ruleEnabled}
                onChange={(e) => setRuleEnabled(e.target.checked)}
              />
              <span>启用</span>
            </label>
            <Button
              type="button"
              disabled={ruleAction.busy}
              onClick={saveRule}
            >
              {editingRuleId ? "更新规则" : "保存告警规则"}
            </Button>
          </div>
        </div>

        {(rules.data || []).length > 0 ? (
          <div className="space-y-2">
            {(rules.data || []).map((rule: AlertRule) => (
              <div
                key={rule.id}
                className="flex flex-wrap items-center justify-between gap-2 rounded border p-2.5 text-xs"
              >
                <div>
                  <strong>{rule.name}</strong> · {rule.eventCategory} ≥{" "}
                  {rule.minSeverity} · 伙伴={rule.partnerCode} · 单据=
                  {rule.docType} · 合并={rule.dedupWindowSeconds}s ·{" "}
                  {rule.enabled ? "已启用" : "已停用"}
                </div>
                <div className="flex gap-1.5">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    onClick={() => {
                      setEditingRuleId(rule.id)
                      setRuleName(rule.name)
                      setRulePartner(rule.partnerCode)
                      setRuleDocType(rule.docType)
                      setRuleCategory(rule.eventCategory)
                      setRuleSeverity(rule.minSeverity)
                      setRuleChannelId(rule.channelId)
                      setRuleDedupSeconds(String(rule.dedupWindowSeconds))
                      setRuleEnabled(rule.enabled)
                    }}
                  >
                    编辑
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    disabled={ruleAction.busy}
                    onClick={() => removeRule(rule.id)}
                  >
                    删除
                  </Button>
                </div>
              </div>
            ))}
          </div>
        ) : null}
      </section>

      <section className="surface space-y-4">
        <div className="section-head">
          <h2>告警投递与合并审计</h2>
        </div>
        <DataTable
          label="投递审计"
          rows={deliveries.data?.items || []}
          columns={deliveryColumns}
          loading={deliveries.loading}
          total={deliveries.data?.total ?? 0}
          page={deliveryPage}
          size={20}
          onPage={setDeliveryPage}
        />
      </section>
    </div>
  )
}
