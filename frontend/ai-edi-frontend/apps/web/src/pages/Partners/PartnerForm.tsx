import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Field, Feedback, formData } from "@/components/common/Controls"
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
import { useAction } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import type { Partner } from "@/types/edi"
export function PartnerForm({
  partner,
  editing,
  onSave,
  onResourceChanged,
}: {
  partner: Partner
  editing: boolean
  onResourceChanged: () => void
  onSave: (code: string) => void
}) {
  const action = useAction()
  const input = (
    key: keyof Partner,
    label: string,
    type = "text",
    max?: number
  ) => (
    <Field key={key} label={label}>
      <Input
        name={key}
        type={type}
        defaultValue={String(partner[key] ?? "")}
        maxLength={max}
        required={[
          "partnerCode",
          "partnerName",
          "as2Id",
          "selfAs2Id",
          "as2Url",
          "elementSeparator",
          "segmentTerminator",
          "componentSeparator",
        ].includes(key)}
        readOnly={key === "partnerCode" && editing}
        min={type === "number" ? 1000 : undefined}
        max={
          key === "readTimeoutMs"
            ? 3600000
            : key === "connectTimeoutMs"
              ? 600000
              : undefined
        }
      />
    </Field>
  )
  const choice = (
    key: keyof Partner,
    label: string,
    options: string[] | [string, string][]
  ) => (
    <NativeChoice
      name={key}
      label={label}
      value={String(partner[key])}
      options={options.map((o) => (Array.isArray(o) ? o : [o, o]))}
    />
  )
  return (
    <>
      <div className="section-head">
        <div>
          <h2>{editing ? partner.partnerName : "新建交易伙伴"}</h2>
          <p className="muted">AS2 和 X12 参数在各自端口配置中维护</p>
        </div>
        {editing && (
          <a
            href={
              "#/order-sync?partner=" + encodeURIComponent(partner.partnerCode)
            }
          >
            查看订单 →
          </a>
        )}
      </div>
      <Feedback error={action.error} notice={action.notice} />
      <form
        onSubmit={(e) => {
          const d = formData(e),
            body = { ...partner, ...Object.fromEntries(d) } as Partner
          body.mode = "LIVE"
          delete body.id
          if (d.has("compress")) body.compress = d.get("compress") === "true"
          if (d.has("mdnSigned")) body.mdnSigned = d.get("mdnSigned") === "true"
          if (d.has("connectTimeoutMs"))
            body.connectTimeoutMs = Number(d.get("connectTimeoutMs"))
          if (d.has("readTimeoutMs"))
            body.readTimeoutMs = Number(d.get("readTimeoutMs"))
          void action.run(async () => {
            const payload = editing
              ? ({
                  ...(await partnersApi.get(partner.partnerCode)),
                  ...Object.fromEntries(d),
                  mode: "LIVE",
                } as Partner)
              : body
            delete payload.id
            await partnersApi.save(payload, editing)
            onResourceChanged()
            onSave(body.partnerCode)
          }, "伙伴配置已保存", { toast: true })
        }}
      >
        <fieldset disabled={action.busy}>
          <h3 className="section-title">基本档案</h3>
          <div className="form-grid">
            {input("partnerCode", "伙伴编码", "text", 32)}
            {input("partnerName", "伙伴名称", "text", 128)}
            {choice("status", "状态", ["DISABLED", "ENABLED"])}
            {input("platformChannel", "平台渠道", "text", 64)}
          </div>
          {!editing && (
            <>
              <h3 className="section-title mt-6">AS2 传输</h3>
              <div className="form-grid">
                {input("as2Id", "伙伴 AS2 ID", "text", 128)}
                {input("selfAs2Id", "本方 AS2 ID", "text", 128)}
                {input("as2Url", "伙伴接收 URL", "url", 512)}
                {choice("signAlgorithm", "签名算法", [
                  "SHA-256",
                  "SHA-384",
                  "SHA-512",
                ])}
                {choice("encryptAlgorithm", "加密算法", [
                  "AES128_CBC",
                  "AES256_CBC",
                ])}
                {choice("compress", "压缩", [
                  ["true", "开启"],
                  ["false", "关闭"],
                ])}
                {choice("mdnMode", "MDN 模式", ["NONE", "SYNC", "ASYNC"])}
                {choice("mdnSigned", "MDN 签名", [
                  ["true", "要求签名"],
                  ["false", "不要求"],
                ])}
                {input("connectTimeoutMs", "连接超时（毫秒）", "number")}
                {input("readTimeoutMs", "读取超时（毫秒）", "number")}
              </div>
              <h3 className="section-title mt-6">X12 交换头</h3>
              <p className="muted mb-3">
                与伙伴约定ISA / GS标识，不能直接套用AS2
                ID。发送时本方是发送方，接收时角色互换。
              </p>
              <div className="form-grid">
                {input("selfIsaQualifier", "本方 ISA 限定符", "text", 2)}
                {input("selfIsaId", "本方 ISA ID", "text", 15)}
                {input("isaQualifier", "伙伴 ISA 限定符", "text", 2)}
                {input("isaId", "伙伴 ISA ID", "text", 15)}
                {input("selfGsId", "本方 GS ID", "text", 15)}
                {input("gsId", "伙伴 GS ID", "text", 15)}
                {choice("x12Version", "ISA 版本", ["00401"])}
                {choice("gsVersion", "GS 版本", ["004010"])}
                {choice("usageIndicator", "环境", [
                  ["T", "测试 T"],
                  ["P", "生产 P"],
                ])}
                {input("elementSeparator", "元素分隔符", "text", 1)}
                {input("segmentTerminator", "段结束符", "text", 1)}
                {input("componentSeparator", "组件分隔符", "text", 1)}
              </div>
            </>
          )}
          <div className="form-footer">
            <Button type="submit">保存伙伴配置</Button>
          </div>
        </fieldset>
      </form>
    </>
  )
}
