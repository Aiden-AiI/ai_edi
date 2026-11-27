import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Tabs, TabsContent } from "@workspace/ui/components/tabs"
import { Field, Feedback, formData } from "@/components/common/Controls"
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import { useRemote, useAction } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import type { DocumentRule } from "@/types/edi"
export function PartnerResources({
  code,
  onResourceChanged,
  kind,
}: {
  code: string
  kind: "certs" | "rules"
  onResourceChanged: () => void
}) {
  const certs = useRemote(code, () => partnersApi.certificates(code)),
    rules = useRemote(code, () => partnersApi.rules(code)),
    action = useAction()
  return (
    <Tabs defaultValue={kind} className="mt-6">
      <h3 className="section-title">
        {kind === "certs" ? "伙伴证书" : "文档规则"}
      </h3>
      <Feedback
        error={action.error || (kind === "certs" ? certs.error : rules.error)}
        notice={action.notice}
      />
      <TabsContent value="certs">
        <div className="mb-3 rounded border border-blue-200 bg-blue-50/70 p-3 text-xs text-slate-700">
          <strong>零停机证书轮转向导：</strong>
          1. 上传新证书并选择 <code>PARALLEL</code>（新旧证书并行验签） → 2. 通知伙伴切换新证书发送 → 3. 在通信策略中将 <code>ACTIVE</code> 切换为新证书 → 4. 停用或替换旧证书。
        </div>
        <div className="my-4 space-y-3">
          {certs.data?.map((c) => (
            <article className="rounded border p-3" key={c.fingerprintSha256}>
              <strong>{c.subjectDn}</strong>{" "}
              <EdiStatusBadge status={c.status} />
              <p className="muted">
                {c.notBefore} → {c.notAfter}
              </p>
              <code className="text-xs break-all">{c.fingerprintSha256}</code>
            </article>
          ))}
        </div>
        <form
          className="toolbar"
          onSubmit={(e) => {
            const d = formData(e)
            void action.run(async () => {
              await partnersApi.uploadCertificate(code, d)
              certs.refresh()
              onResourceChanged()
            }, "伙伴证书已上传，请在通信策略中选择对应公钥")
          }}
        >
          <Field label="X.509 公钥证书（最大64KB）">
            <Input
              name="file"
              type="file"
              accept=".pem,.cer,.crt,.der"
              required
            />
          </Field>
          <NativeChoice
            name="status"
            label="证书状态"
            options={[
              ["ACTIVE", "ACTIVE"],
              ["PARALLEL", "PARALLEL"],
            ]}
          />
          <Button type="submit" disabled={action.busy}>
            上传公钥
          </Button>
        </form>
      </TabsContent>
      <TabsContent value="rules">
        <ul className="my-4 space-y-2">
          {rules.data?.map((r) => (
            <li key={r.docType + r.ruleKey}>
              <strong>
                {r.docType} · {r.ruleKey}
              </strong>
              ：{r.ruleValue} <span className="muted">{r.remark}</span>
            </li>
          ))}
        </ul>
        <form
          onSubmit={(e) => {
            const d = formData(e)
            void action.run(async () => {
              await partnersApi.saveRule(
                code,
                Object.fromEntries(d) as unknown as DocumentRule
              )
              rules.refresh()
            }, "文档规则已保存", { toast: true })
          }}
        >
          <div className="form-grid">
            <NativeChoice
              label="文档类型"
              name="docType"
              options={["850", "855", "856", "846", "810", "997"].map((v) => [
                v,
                v,
              ])}
            />
            {["ruleKey", "ruleValue", "remark"].map((k, i) => (
              <Field key={k} label={["规则键", "规则值", "备注"][i]}>
                <Input
                  name={k}
                  required={i < 2}
                  maxLength={i === 0 ? 64 : i === 1 ? 512 : 256}
                  pattern={i === 0 ? "[A-Z][A-Z0-9_]*" : undefined}
                />
              </Field>
            ))}
          </div>
          <Button type="submit" className="mt-4" disabled={action.busy}>
            保存规则
          </Button>
        </form>
      </TabsContent>
    </Tabs>
  )
}
