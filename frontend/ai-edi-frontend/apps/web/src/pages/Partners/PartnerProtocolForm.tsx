import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Field,
  Feedback,
  Loading,
  formData,
} from "@/components/common/Controls"
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
import { useRemote, useAction } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import type { Partner } from "@/types/edi"
type Spec = {
  key: keyof Partner
  label: string
  type?: string
  max?: number
  options?: [string, string][]
}
const as2: Spec[] = [
  { key: "as2Id", label: "伙伴 AS2 ID", max: 128 },
  { key: "selfAs2Id", label: "本方 AS2 ID", max: 128 },
  { key: "as2Url", label: "伙伴接收 URL", type: "url", max: 512 },
  {
    key: "signAlgorithm",
    label: "签名算法",
    options: [
      ["SHA-256", "SHA-256"],
      ["SHA-384", "SHA-384"],
      ["SHA-512", "SHA-512"],
    ],
  },
  {
    key: "encryptAlgorithm",
    label: "加密算法",
    options: [
      ["AES128_CBC", "AES-128-CBC"],
      ["AES256_CBC", "AES-256-CBC"],
    ],
  },
  {
    key: "compress",
    label: "压缩",
    options: [
      ["true", "开启"],
      ["false", "关闭"],
    ],
  },
  {
    key: "mdnMode",
    label: "MDN 模式",
    options: [
      ["NONE", "不请求"],
      ["SYNC", "同步"],
      ["ASYNC", "异步"],
    ],
  },
  {
    key: "mdnSigned",
    label: "MDN 签名",
    options: [
      ["true", "要求签名"],
      ["false", "不要求"],
    ],
  },
  { key: "connectTimeoutMs", label: "连接超时（毫秒）", type: "number" },
  { key: "readTimeoutMs", label: "读取超时（毫秒）", type: "number" },
]
const x12: Spec[] = [
  { key: "selfIsaQualifier", label: "本方 ISA 限定符", max: 2 },
  { key: "selfIsaId", label: "本方 ISA ID", max: 15 },
  { key: "isaQualifier", label: "伙伴 ISA 限定符", max: 2 },
  { key: "isaId", label: "伙伴 ISA ID", max: 15 },
  { key: "selfGsId", label: "本方 GS ID", max: 15 },
  { key: "gsId", label: "伙伴 GS ID", max: 15 },
  { key: "x12Version", label: "ISA 版本", options: [["00401", "00401"]] },
  { key: "gsVersion", label: "GS 版本", options: [["004010", "004010"]] },
  {
    key: "usageIndicator",
    label: "环境",
    options: [
      ["T", "测试 T"],
      ["P", "生产 P"],
    ],
  },
  { key: "elementSeparator", label: "元素分隔符", max: 1 },
  { key: "segmentTerminator", label: "段结束符", max: 1 },
  { key: "componentSeparator", label: "组件分隔符", max: 1 },
]
export function mergeProtocol(
  latest: Partner,
  data: FormData,
  scope: "as2" | "x12"
): Partner {
  const result = { ...latest, mode: "LIVE" }
  for (const spec of scope === "as2" ? as2 : x12) {
    if (!data.has(spec.key)) continue
    const v = data.get(spec.key)
    Object.assign(result, {
      [spec.key]: ["compress", "mdnSigned"].includes(spec.key)
        ? v === "true"
        : spec.type === "number"
          ? Number(v)
          : String(v),
    })
  }
  delete result.id
  return result
}
export function PartnerProtocolForm({
  code,
  scope,
  onSaved,
}: {
  code: string
  scope: "as2" | "x12"
  onSaved?: () => void
}) {
  const remote = useRemote(code, () => partnersApi.get(code))
  const action = useAction()
  if (remote.loading) return <Loading />
  if (!remote.data)
    return <Feedback error={remote.error || "无法读取伙伴配置"} />
  const current = remote.data
  return (
    <form
      key={JSON.stringify(current)}
      className="space-y-4"
      onSubmit={(e) => {
        const data = formData(e)
        void action.run(
          async () => {
            const latest = await partnersApi.get(code)
            await partnersApi.save(mergeProtocol(latest, data, scope), true)
            remote.refresh()
            onSaved?.()
          },
          scope === "as2" ? "AS2传输配置已保存" : "X12交换头配置已保存",
          { toast: true }
        )
      }}
    >
      <h3 className="section-title">
        {scope === "as2" ? "AS2传输参数" : "X12交换头"}
      </h3>
      <Feedback error={remote.error || action.error} notice={action.notice} />
      <fieldset disabled={action.busy} className="form-grid">
        {(scope === "as2" ? as2 : x12).map((spec) =>
          spec.options ? (
            <NativeChoice
              key={spec.key}
              name={spec.key}
              label={spec.label}
              value={String(current[spec.key] ?? "")}
              options={spec.options}
            />
          ) : (
            <Field key={spec.key} label={spec.label}>
              <Input
                name={spec.key}
                type={spec.type || "text"}
                defaultValue={String(current[spec.key] ?? "")}
                maxLength={spec.max}
                min={spec.type === "number" ? 1000 : undefined}
                max={
                  spec.key === "connectTimeoutMs"
                    ? 600000
                    : spec.key === "readTimeoutMs"
                      ? 3600000
                      : undefined
                }
                required={scope === "as2" || (!!spec.max && spec.max === 1)}
              />
            </Field>
          )
        )}
      </fieldset>
      <div className="form-footer">
        <p>
          {scope === "as2"
            ? "修改仅作用于当前伙伴的AS2传输参数。"
            : "ISA / GS标识按双方约定配置，与AS2 ID独立。"}
        </p>
        <Button type="submit" disabled={action.busy}>
          保存{scope === "as2" ? " AS2 传输参数" : " X12 交换头"}
        </Button>
      </div>
    </form>
  )
}
