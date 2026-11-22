import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Feedback, Field } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import {
  governanceApi,
  type AiOutboundMode,
  type RedactionPreviewResult,
  type UpdateDataGovernanceRequest,
} from "@/services/governance"

const OUTBOUND_MODES: { value: AiOutboundMode; label: string; hint: string }[] = [
  {
    value: "LOCAL_ONLY",
    label: "仅限本地模型（LOCAL_ONLY）",
    hint: "严禁业务与诊断摘要外发公网端点，仅允许环回/内网 Ollama 等本地模型。",
  },
  {
    value: "REDACTED_ONLY",
    label: "脱敏摘要白名单（REDACTED_ONLY · 推荐）",
    hint: "按字段白名单与 PII 规则强制脱敏后再发给模型，禁止原始 X12/CSV 载荷外发。",
  },
  {
    value: "FULL_SANITIZED",
    label: "全量凭据脱敏（FULL_SANITIZED）",
    hint: "仍强制清除密码/密钥/Token 等凭据及勾选的 PII 字段，保留完整诊断上下文。",
  },
]

export function DataGovernanceSection({
  canEdit,
  onSaved,
}: {
  canEdit: boolean
  onSaved?: () => void
}) {
  const remote = useRemote("gov-data-policy", governanceApi.dataPolicy)
  const saveAction = useAction()
  const previewAction = useAction()

  const [draft, setDraft] = useState<UpdateDataGovernanceRequest | null>(null)
  const [fieldsInput, setFieldsInput] = useState<string | null>(null)
  const [sampleText, setSampleText] = useState(
    "Partner contact alice@example.com phone 13800138000 tax_id=12-3456789 bank_account=6222021234567890"
  )
  const [preview, setPreview] = useState<RedactionPreviewResult | null>(null)
  const [notice, setNotice] = useState("")

  const loaded = remote.data?.policy
  const current: UpdateDataGovernanceRequest | null =
    draft ||
    (loaded
      ? {
          revision: loaded.revision,
          hotRetentionDays: loaded.hotRetentionDays,
          coldArchiveDays: loaded.coldArchiveDays,
          auditRetentionDays: loaded.auditRetentionDays,
          aiOutboundMode: loaded.aiOutboundMode,
          maskEmail: loaded.maskEmail,
          maskPhone: loaded.maskPhone,
          maskTaxId: loaded.maskTaxId,
          maskBankAccount: loaded.maskBankAccount,
          allowRawPayloadToAi: loaded.allowRawPayloadToAi,
          allowExternalWebSearch: loaded.allowExternalWebSearch,
          allowedAiFields: loaded.allowedAiFields,
        }
      : null)

  const normalizedDraft = (): UpdateDataGovernanceRequest => {
    if (!current) {
      throw new Error("数据治理策略尚未加载")
    }
    const rawFields =
      fieldsInput !== null ? fieldsInput : current.allowedAiFields.join(", ")
    const parsedFields = rawFields
      .split(/[,，\s]+/)
      .map((s) => s.trim())
      .filter(Boolean)
    return {
      ...current,
      revision: loaded?.revision ?? current.revision,
      allowedAiFields:
        parsedFields.length > 0 ? parsedFields : current.allowedAiFields,
    }
  }

  const updateDraft = (patch: Partial<UpdateDataGovernanceRequest>) => {
    if (!current) return
    setNotice("")
    setDraft({ ...current, ...patch })
  }

  const savePolicy = () =>
    void saveAction.run(async () => {
      setNotice("")
      const payload = normalizedDraft()
      const res = await governanceApi.saveDataPolicy(payload)
      setDraft(null)
      setFieldsInput(null)
      setNotice(
        `数据治理策略已更新（版本 v${res.policy.revision}，AI 外发模式：${res.policy.aiOutboundMode}）`
      )
      remote.refresh()
      onSaved?.()
    }, "数据治理策略已保存")

  const runPreview = () =>
    void previewAction.run(async () => {
      const payload = current ? normalizedDraft() : undefined
      const result = await governanceApi.previewRedaction(sampleText, payload)
      setPreview(result)
    }, "脱敏试算完成")

  return (
    <section className="surface space-y-4">
      <div className="section-head">
        <div>
          <h2>数据治理策略（保留周期、PII 脱敏与 AI 外发合规）</h2>
          <p className="muted">
            统一管控热数据/冷归档/审计保留天数，以及向 AI 模型外发数据时的脱敏与白名单约束（AI 关闭时确定性规则始终独立生效）。
          </p>
        </div>
        {loaded && (
          <span className="text-xs text-muted-foreground">
            当前版本 v{loaded.revision} · 最近更新：{loaded.updatedBy || "system"}
          </span>
        )}
      </div>

      <Feedback error={remote.error || saveAction.error || previewAction.error} notice={notice} />

      {remote.data?.archive && (
        <div className="rounded-md border bg-muted/30 px-3 py-2 text-xs text-muted-foreground">
          归档引擎状态：
          {remote.data.archive.available
            ? `${remote.data.archive.enabled ? "自动归档已开启" : "自动归档未启用"}（当前执行热保留 ${remote.data.archive.hotDays} 天 / 清理预览 ${remote.data.archive.previewDays} 天）`
            : "归档引擎待初始化"}
        </div>
      )}

      {current && (
        <>
          <div className="grid gap-3 md:grid-cols-3">
            <Field label="热数据保留（天）">
              <Input
                type="number"
                min={1}
                max={3650}
                disabled={!canEdit || saveAction.busy}
                value={current.hotRetentionDays}
                onChange={(e) =>
                  updateDraft({ hotRetentionDays: Number(e.target.value) || 1 })
                }
              />
            </Field>
            <Field label="冷归档保留（天）">
              <Input
                type="number"
                min={2}
                max={36500}
                disabled={!canEdit || saveAction.busy}
                value={current.coldArchiveDays}
                onChange={(e) =>
                  updateDraft({ coldArchiveDays: Number(e.target.value) || 2 })
                }
              />
            </Field>
            <Field label="安全审计保留（天）">
              <Input
                type="number"
                min={30}
                max={36500}
                disabled={!canEdit || saveAction.busy}
                value={current.auditRetentionDays}
                onChange={(e) =>
                  updateDraft({ auditRetentionDays: Number(e.target.value) || 30 })
                }
              />
            </Field>
          </div>

          <div className="space-y-2 rounded-md border p-3">
            <div className="text-sm font-medium">AI 数据外发合规模式</div>
            <div className="grid gap-2 md:grid-cols-3">
              {OUTBOUND_MODES.map((opt) => (
                <label
                  key={opt.value}
                  className="flex cursor-pointer flex-col gap-1 rounded border p-2.5 text-xs"
                >
                  <span className="flex items-center gap-2 font-medium text-foreground">
                    <input
                      type="radio"
                      name="aiOutboundMode"
                      value={opt.value}
                      checked={current.aiOutboundMode === opt.value}
                      disabled={!canEdit || saveAction.busy}
                      onChange={() => updateDraft({ aiOutboundMode: opt.value })}
                    />
                    {opt.label}
                  </span>
                  <span className="text-muted-foreground">{opt.hint}</span>
                </label>
              ))}
            </div>

            <div className="grid gap-2 pt-2 text-xs sm:grid-cols-2 lg:grid-cols-3">
              {[
                ["maskEmail", "邮箱自动脱敏"],
                ["maskPhone", "手机号/电话脱敏"],
                ["maskTaxId", "税号（Tax ID / EIN）脱敏"],
                ["maskBankAccount", "银行账号/IBAN 脱敏"],
                ["allowRawPayloadToAi", "允许向 AI 传递原始 EDI 报文段"],
                ["allowExternalWebSearch", "允许用户勾选外部网页搜索 MCP"],
              ].map(([key, label]) => (
                <label key={key} className="flex items-center gap-2">
                  <input
                    type="checkbox"
                    checked={Boolean(
                      current[key as keyof UpdateDataGovernanceRequest]
                    )}
                    disabled={!canEdit || saveAction.busy}
                    onChange={(e) =>
                      updateDraft({
                        [key]: e.target.checked,
                      } as Partial<UpdateDataGovernanceRequest>)
                    }
                  />
                  {label}
                </label>
              ))}
            </div>

            <Field label="AI 允许外发字段白名单（逗号分隔）">
              <Input
                value={
                  fieldsInput !== null
                    ? fieldsInput
                    : current.allowedAiFields.join(", ")
                }
                disabled={!canEdit || saveAction.busy}
                onChange={(e) => setFieldsInput(e.target.value)}
              />
            </Field>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <Button
              type="button"
              disabled={!canEdit || saveAction.busy}
              onClick={savePolicy}
            >
              {canEdit ? "保存数据治理策略" : "仅 ADMIN 可修改策略"}
            </Button>
            {draft && (
              <Button
                type="button"
                variant="outline"
                disabled={saveAction.busy}
                onClick={() => {
                  setDraft(null)
                  setFieldsInput(null)
                  setNotice("")
                }}
              >
                放弃未保存修改
              </Button>
            )}
          </div>

          <div className="space-y-2 rounded-md border border-dashed p-3">
            <div className="flex items-center justify-between gap-2">
              <span className="text-xs font-medium">脱敏规则即时试算预览</span>
              <Button
                type="button"
                variant="outline"
                size="sm"
                disabled={previewAction.busy}
                onClick={runPreview}
              >
                试算脱敏效果
              </Button>
            </div>
            <textarea
              aria-label="脱敏试算输入文本"
              rows={2}
              className="w-full rounded-md border bg-background px-3 py-2 font-mono text-xs"
              value={sampleText}
              onChange={(e) => setSampleText(e.target.value)}
            />
            {preview && (
              <div className="rounded bg-muted/50 p-2 text-xs">
                <div className="font-medium">
                  命中脱敏项 {preview.maskedFieldCount} 处（规则：
                  {preview.appliedRules.length > 0
                    ? preview.appliedRules.join(", ")
                    : "无"}
                  ）
                </div>
                <pre className="mt-1 whitespace-pre-wrap break-all font-mono">
                  {preview.sanitizedText}
                </pre>
              </div>
            )}
          </div>
        </>
      )}
    </section>
  )
}
