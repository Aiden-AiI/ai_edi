import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Textarea } from "@workspace/ui/components/textarea"
import {
  Confirmation,
  Feedback,
  Field,
  JsonViewer,
  formData,
  formatTime,
} from "@/components/common/Controls"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import {
  FunctionalAckLabel,
  useFunctionalAcks,
} from "@/components/edi/FunctionalAck"
import { hasPermission, usePrincipal } from "@/hooks/usePrincipal"
import { useAction, useRemote } from "@/hooks/useRemote"
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
import { as2Api, partnersApi } from "@/services/edi"
import type { Partner, Policy, Readiness, TestMessage } from "@/types/edi"
import { PartnerForm } from "./PartnerForm"
import { PartnerResources } from "./PartnerResources"

const STEPS = [
  { num: 1, title: "1. 基础档案与标识" },
  { num: 2, title: "2. 证书与通信策略" },
  { num: 3, title: "3. 连通就绪度检查" },
  { num: 4, title: "4. 测试发送与回执" },
] as const

const ACCEPTED_SEND_STATUSES = ["MDN_VERIFIED", "WAITING_MDN", "SENT_NO_MDN"]

export function PartnerOnboardingWizard({
  initialPartner,
  emptyDraft,
  onPartnerChanged,
  onFinished,
}: {
  initialPartner: Partner | null
  emptyDraft: Partner
  onPartnerChanged: () => void
  onFinished: (partnerCode: string) => void
}) {
  const principal = usePrincipal()
  const canConfig = hasPermission(principal, "PARTNER_CONFIG")
  const canHandle = hasPermission(principal, "EXCEPTION_HANDLE")
  const [step, setStep] = useState<number>(initialPartner ? 2 : 1)
  const [code, setCode] = useState<string>(initialPartner?.partnerCode || "")
  const [readiness, setReadiness] = useState<Readiness | null>(null)
  const [sample, setSample] = useState<TestMessage | null>(null)
  const [sendStatus, setSendStatus] = useState<string>("")
  const action = useAction()

  const partnerDetail = useRemote(
    code ? `wizard-partner:${code}` : "wizard-partner:none",
    () => (code ? partnersApi.get(code) : Promise.resolve(null))
  )
  const certs = useRemote(
    code ? `wizard-certs:${code}` : "wizard-certs:none",
    () => (code ? partnersApi.certificates(code) : Promise.resolve([]))
  )
  const policy = useRemote(
    code ? `wizard-policy:${code}` : "wizard-policy:none",
    () => (code ? as2Api.policy(code) : Promise.resolve(null))
  )
  const events = useRemote(
    code && step === 4 ? `wizard-events:${code}` : "wizard-events:none",
    () => (code && step === 4 ? as2Api.events(code) : Promise.resolve([]))
  )

  const latestOutIds = (events.data || [])
    .filter((e) => e.direction === "OUT")
    .slice(0, 5)
    .map((e) => e.id)
  const acks = useFunctionalAcks(latestOutIds, step === 4 && !!code)

  const checkReadiness = (targetCode = code) => {
    if (!targetCode) return
    void action.run(async () => {
      const res = await as2Api.readiness(targetCode)
      setReadiness(res)
    }, "已完成连通性就绪度检查")
  }

  const goToStep = (next: number) => {
    if (next > 1 && !code) return
    setStep(next)
    if (next === 1 && code) {
      partnerDetail.refresh()
    }
    if (next === 2 && code) {
      certs.refresh()
      policy.refresh()
    }
    if (next === 3 && code) {
      checkReadiness(code)
    }
    if (next === 4 && code) {
      events.refresh()
    }
  }

  const currentPartner = partnerDetail.data || initialPartner || emptyDraft
  const activeCerts = (certs.data || []).filter((c) => c.status === "ACTIVE")
  const hasSavedPolicy = !!(policy.data && policy.data.certificateFingerprint)
  const latestEvents = (events.data || []).slice(0, 5)

  return (
    <div className="space-y-5">
      <nav aria-label="伙伴接入向导步骤" className="grid gap-2 sm:grid-cols-4">
        {STEPS.map((s) => {
          const disabled = s.num > 1 && !code
          const active = step === s.num
          const completed =
            (s.num === 1 && !!code) ||
            (s.num === 2 && activeCerts.length > 0 && hasSavedPolicy) ||
            (s.num === 3 && !!readiness?.ready) ||
            (s.num === 4 && ACCEPTED_SEND_STATUSES.includes(sendStatus))
          return (
            <button
              key={s.num}
              type="button"
              disabled={disabled}
              onClick={() => goToStep(s.num)}
              className={`rounded border px-3 py-2 text-left text-xs transition-colors ${
                active
                  ? "border-primary bg-primary/10 font-semibold text-primary"
                  : disabled
                    ? "cursor-not-allowed opacity-50"
                    : "hover:bg-muted/50"
              }`}
            >
              <div className="flex items-center justify-between gap-2">
                <span>{s.title}</span>
                {completed && (
                  <span className="text-[11px] text-emerald-700">✓</span>
                )}
              </div>
            </button>
          )
        })}
      </nav>

      <Feedback
        error={
          action.error ||
          partnerDetail.error ||
          certs.error ||
          policy.error ||
          events.error
        }
        notice={action.notice}
      />

      {step === 1 && (
        <div className="space-y-4">
          <PartnerForm
            key={
              code
                ? `${code}:${partnerDetail.data ? JSON.stringify(partnerDetail.data) : "loading"}`
                : "new"
            }
            partner={currentPartner}
            editing={!!code}
            onResourceChanged={() => {
              setReadiness(null)
              onPartnerChanged()
              if (code) partnerDetail.refresh()
            }}
            onSave={(savedCode) => {
              setReadiness(null)
              setSendStatus("")
              setCode(savedCode)
              if (savedCode === code) partnerDetail.refresh()
              onPartnerChanged()
              setStep(2)
            }}
          />
          {code && (
            <div className="flex justify-end">
              <Button variant="outline" onClick={() => goToStep(2)}>
                跳过保存，进入第 2 步：证书与通信策略 →
              </Button>
            </div>
          )}
        </div>
      )}

      {step === 2 && code && (
        <div className="space-y-4">
          <PartnerResources
            code={code}
            kind="certs"
            onResourceChanged={() => {
              setReadiness(null)
              certs.refresh()
              onPartnerChanged()
            }}
          />
          <form
            key={
              JSON.stringify(policy.data ?? null) +
              JSON.stringify(activeCerts.map((c) => c.fingerprintSha256))
            }
            className="space-y-3 rounded border p-4"
            onSubmit={(e) => {
              const d = formData(e)
              const nextPolicy: Policy = {
                certificateFingerprint: String(
                  d.get("certificateFingerprint") || ""
                ),
                compressBeforeSigning: d.get("compressBeforeSigning") === "true",
                sendSigned: d.get("sendSigned") === "true",
                sendEncrypted: d.get("sendEncrypted") === "true",
                requireSigned: d.get("requireSigned") === "true",
                requireEncrypted: d.get("requireEncrypted") === "true",
                allowedCidrs: String(d.get("allowedCidrs") || "")
                  .split(/\r?\n/)
                  .map((s) => s.trim())
                  .filter(Boolean),
                allowedAsyncMdnUrls: policy.data?.allowedAsyncMdnUrls ?? [],
                maxInboundBytes: policy.data?.maxInboundBytes ?? null,
                outboundHttpAuth: policy.data?.outboundHttpAuth ?? {
                  type: "NONE",
                  username: "",
                  secret: "",
                },
                inboundHttpAuth: policy.data?.inboundHttpAuth ?? {
                  type: "NONE",
                  username: "",
                  secret: "",
                },
              }
              void action.run(async () => {
                await as2Api.savePolicy(code, nextPolicy)
                setReadiness(null)
                policy.refresh()
                onPartnerChanged()
              }, "AS2 通信策略已保存")
            }}
          >
            <div>
              <h3 className="text-sm font-semibold">{code} · AS2 通信策略</h3>
              <p className="muted text-xs">
                选定 ACTIVE 公钥证书、接收 IP 白名单与签名加密策略，第 3 步就绪度校验依赖此配置
              </p>
            </div>
            <div className="form-grid">
              <NativeChoice
                label="伙伴公钥（ACTIVE）"
                name="certificateFingerprint"
                value={
                  policy.data?.certificateFingerprint ||
                  activeCerts[0]?.fingerprintSha256 ||
                  ""
                }
                options={[
                  ["", "请选择已上传证书"],
                  ...activeCerts.map(
                    (c) =>
                      [
                        c.fingerprintSha256,
                        `${c.subjectDn} · ${c.fingerprintSha256.slice(0, 12)}`,
                      ] as [string, string]
                  ),
                ]}
              />
              <NativeChoice
                label="压缩顺序"
                name="compressBeforeSigning"
                value={String(policy.data?.compressBeforeSigning ?? true)}
                options={[
                  ["true", "先压缩，再签名加密"],
                  ["false", "先签名，再压缩加密"],
                ]}
              />
              {(
                [
                  ["sendSigned", "发送时签名"],
                  ["sendEncrypted", "发送时加密"],
                  ["requireSigned", "接收必须验签"],
                  ["requireEncrypted", "接收必须加密"],
                ] as const
              ).map(([k, label]) => (
                <NativeChoice
                  key={k}
                  label={label}
                  name={k}
                  value={String(policy.data?.[k] ?? true)}
                  options={[
                    ["true", "是"],
                    ["false", "否"],
                  ]}
                />
              ))}
            </div>
            <Field
              label="接收 IP 白名单（每行一个 IP / CIDR）"
              hint="生产环境默认拒绝空名单，请填写伙伴出站 IP 或网关代理 CIDR"
            >
              <Textarea
                name="allowedCidrs"
                defaultValue={(policy.data?.allowedCidrs || []).join("\n")}
                placeholder="例如：203.0.113.10/32"
              />
            </Field>
            <div className="flex justify-end">
              <Button
                type="submit"
                variant="outline"
                disabled={!canConfig || action.busy}
              >
                保存 AS2 通信策略
              </Button>
            </div>
          </form>
          <div className="flex items-center justify-between border-t pt-4">
            <Button variant="outline" onClick={() => goToStep(1)}>
              ← 上一步：基础档案
            </Button>
            <Button onClick={() => goToStep(3)}>
              下一步：连通性就绪度检查 →
            </Button>
          </div>
        </div>
      )}

      {step === 3 && code && (
        <div className="space-y-4 rounded border p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="text-sm font-semibold">
                {code} · 连通性就绪度检查（Readiness）
              </h3>
              <p className="muted text-xs">
                核对本方 AS2 身份/私钥、伙伴启用状态、接收地址、签名加密策略与有效公钥证书
              </p>
            </div>
            <Button
              variant="outline"
              disabled={action.busy}
              onClick={() => checkReadiness(code)}
            >
              重新检查就绪度
            </Button>
          </div>

          {currentPartner.status !== "ENABLED" && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded border border-amber-200 bg-amber-50 p-3 text-xs text-amber-900">
              <span>当前伙伴状态为 {currentPartner.status}，启用后方可通过 AS2 就绪度校验与发起发送。</span>
              <Button
                size="sm"
                variant="outline"
                disabled={!canConfig || action.busy}
                onClick={() =>
                  void action.run(async () => {
                    const latest = await partnersApi.get(code)
                    await partnersApi.save({ ...latest, status: "ENABLED" }, true)
                    partnerDetail.refresh()
                    onPartnerChanged()
                    const res = await as2Api.readiness(code)
                    setReadiness(res)
                  }, "已启用伙伴并完成就绪度复检")
                }
              >
                启用伙伴并复检
              </Button>
            </div>
          )}

          {!hasSavedPolicy && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded border border-amber-200 bg-amber-50 p-3 text-xs text-amber-900">
              <span>尚未保存 AS2 通信策略，请先完成公钥绑定与白名单配置。</span>
              <Button size="sm" variant="outline" onClick={() => goToStep(2)}>
                返回第 2 步配置策略
              </Button>
            </div>
          )}

          {readiness && (
            <div
              className={`rounded border p-3 text-xs ${
                readiness.ready
                  ? "border-emerald-200 bg-emerald-50 text-emerald-900"
                  : "border-amber-200 bg-amber-50 text-amber-900"
              }`}
            >
              <strong>{readiness.ready ? "已就绪（READY）" : "未就绪（NOT READY）"}：</strong>
              <span>{readiness.message}</span>
            </div>
          )}

          <div className="flex items-center justify-between border-t pt-4">
            <Button variant="outline" onClick={() => goToStep(2)}>
              ← 上一步：证书与通信策略
            </Button>
            <Button onClick={() => goToStep(4)}>
              下一步：生成测试 X12 并连通测试 →
            </Button>
          </div>
        </div>
      )}

      {step === 4 && code && (
        <div className="space-y-4 rounded border p-4">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <div>
              <h3 className="text-sm font-semibold">
                {code} · 一键生成测试 X12 并发送连通测试
              </h3>
              <p className="muted text-xs">
                自动生成测试 850（T 标识，不产生业务订单），发送后检查 MDN 与 997 回执状态
              </p>
            </div>
            <Button
              variant="outline"
              disabled={action.busy}
              onClick={() =>
                void action.run(async () => {
                  const res = await as2Api.sample(code, "OUTBOUND")
                  setSample(res)
                }, "已生成出站测试 850 报文")
              }
            >
              一键生成测试 X12
            </Button>
          </div>

          {!readiness?.ready && (
            <div className="flex flex-wrap items-center justify-between gap-2 rounded border border-amber-200 bg-amber-50 p-3 text-xs text-amber-900">
              <span>尚未通过第 3 步连通性就绪度检查（READY），当前禁止发起测试发送。</span>
              <Button size="sm" variant="outline" onClick={() => goToStep(3)}>
                返回第 3 步检查就绪度
              </Button>
            </div>
          )}

          {sample && (
            <div className="space-y-3 rounded border bg-muted/20 p-3 text-xs">
              <div>
                <strong>发送/接收标识：</strong>
                <span className="font-mono">
                  {sample.senderId} → {sample.receiverId}
                </span>{" "}
                · 控制号 <span className="font-mono">{sample.controlNumber}</span>
              </div>
              <details>
                <summary className="cursor-pointer">查看生成的测试 X12 原文</summary>
                <JsonViewer value={sample.content} />
              </details>
              <form
                className="space-y-3 border-t pt-3"
                onSubmit={(e) => {
                  const d = formData(e)
                  d.set("confirmed", "true")
                  d.set(
                    "file",
                    new File([sample.content], sample.filename, {
                      type: "application/edi-x12",
                    })
                  )
                  void action.run(async () => {
                    const res = await as2Api.send(code, d)
                    setSendStatus(res.status)
                    events.refresh()
                    if (!ACCEPTED_SEND_STATUSES.includes(res.status)) {
                      throw new Error(
                        res.status === "UNCONFIRMED"
                          ? "未取得有效成功 MDN（UNCONFIRMED），请核对下方事件与知行之桥记录，严禁自动重发"
                          : `测试发送失败（状态：${res.status}），请检查配置或回执记录，避免盲目重发`
                      )
                    }
                  }, "测试报文已发送，请核对下方 MDN 与 997 状态")
                }}
              >
                <Confirmation text="确认向该伙伴 AS2 地址发送此测试报文并验证 MDN / 997 回执" />
                <div className="flex flex-wrap gap-2">
                  <Button
                    type="submit"
                    disabled={!canHandle || action.busy || !readiness?.ready}
                  >
                    发送连通测试并检查回执
                  </Button>
                  {sendStatus && (
                    <span className="inline-flex items-center gap-2">
                      本次发送结果：
                      <EdiStatusBadge status={sendStatus} />
                    </span>
                  )}
                </div>
              </form>
            </div>
          )}

          {latestEvents.length > 0 && (
            <div className="space-y-2 text-xs">
              <strong>最近收发与 997 回执结果</strong>
              {latestEvents.map((ev) => (
                <div
                  key={ev.id}
                  className="flex flex-wrap items-center justify-between gap-2 rounded border p-2"
                >
                  <div className="flex flex-wrap items-center gap-2">
                    <EdiStatusBadge status={ev.status} />
                    <span className="font-mono">{ev.messageId || ev.id}</span>
                    {ev.direction === "OUT" && (
                      <FunctionalAckLabel
                        eventId={ev.id}
                        view={acks.data?.[ev.id]}
                        pending={acks.loading}
                      />
                    )}
                  </div>
                  <span className="muted">{formatTime(ev.timestamp)}</span>
                </div>
              ))}
            </div>
          )}

          <div className="flex items-center justify-between border-t pt-4">
            <Button variant="outline" onClick={() => goToStep(3)}>
              ← 上一步：就绪度检查
            </Button>
            <Button onClick={() => onFinished(code)}>完成接入并打开伙伴详情</Button>
          </div>
        </div>
      )}
    </div>
  )
}
