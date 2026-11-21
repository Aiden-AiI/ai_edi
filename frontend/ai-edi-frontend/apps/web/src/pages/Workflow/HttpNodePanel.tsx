import { useRef, useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Field, Feedback, formData } from "@/components/common/Controls"
import { NativeChoice } from "@/pages/OrderSync/OrderSyncPage"
import { useAction, useRemote } from "@/hooks/useRemote"
import { ordersApi, httpPresetsApi } from "@/services/edi"
import type { HttpNodeConfig, HttpPreset } from "@/types/edi"
function HttpNodeForm({
  partner,
  config,
  onSaved,
  formRef,
}: {
  partner: string
  config: HttpNodeConfig
  onSaved: () => void
  formRef: React.RefObject<HTMLFormElement | null>
}) {
  const action = useAction()
  const [auth, setAuth] = useState(config.authType)
  return (
    <form
      ref={formRef}
      className="space-y-5"
      onSubmit={(e) => {
        const d = formData(e)
        void action.run(async () => {
          const headers = JSON.parse(
            String(d.get("headers") || "{}")
          ) as Record<string, string>
          if (
            !headers ||
            Array.isArray(headers) ||
            typeof headers !== "object" ||
            Object.values(headers).some((v) => typeof v !== "string")
          )
            throw new Error("请求头须为JSON对象，键值均为字符串")
          await ordersApi.saveHttpNode(partner, {
            ...config,
            url: String(d.get("url")),
            method: String(d.get("method")),
            bodyMode: String(d.get("bodyMode")),
            authType: auth,
            authHeader: String(d.get("authHeader") || ""),
            username: String(d.get("username") || ""),
            secret: String(d.get("secret") || ""),
            headers,
            timeoutMs: Number(d.get("timeoutMs")),
            successMode: String(d.get("successMode")),
            enabled: d.get("enabled") === "true",
            autoPush: d.get("autoPush") === "true",
          })
          onSaved()
        }, "REST 节点配置已保存", { toast: true })
      }}
    >
      <Feedback error={action.error} notice={action.notice} />
      <fieldset disabled={action.busy} className="space-y-5">
        <div className="form-grid">
          <div className="col-span-full">
            <Field label="接口完整 URL">
              <Input name="url" type="url" defaultValue={config.url} required />
            </Field>
          </div>
          <NativeChoice
            name="method"
            label="请求方法"
            value={config.method}
            options={[
              ["POST", "POST"],
              ["PUT", "PUT"],
              ["PATCH", "PATCH"],
            ]}
          />
          <NativeChoice
            name="bodyMode"
            label="请求体格式"
            value={config.bodyMode}
            options={[
              ["OBJECT", "单个订单对象"],
              ["ARRAY", "订单数组（单条也使用数组）"],
            ]}
          />
          <Field label="请求超时（毫秒）">
            <Input
              name="timeoutMs"
              type="number"
              min={1000}
              max={120000}
              defaultValue={config.timeoutMs}
              required
            />
          </Field>
          <NativeChoice
            name="enabled"
            label="接口推送"
            value={String(config.enabled)}
            options={[
              ["false", "停用"],
              ["true", "启用"],
            ]}
          />
          <NativeChoice
            name="autoPush"
            label="推送方式"
            value={String(config.autoPush)}
            options={[
              ["false", "手动确认推送"],
              ["true", "自动推送"],
            ]}
          />
        </div>
        <h3 className="section-title">鉴权</h3>
        <div className="form-grid">
          <Field label="鉴权方式">
            <select
              className="h-10 w-full rounded-md border bg-background px-3"
              aria-label="鉴权方式"
              name="authType"
              value={auth}
              onChange={(e) => setAuth(e.target.value)}
            >
              <option value="NONE">无鉴权</option>
              <option value="HEADER">自定义请求头 / API Key</option>
              <option value="BEARER">Bearer Token</option>
              <option value="BASIC">Basic 用户名与密码</option>
            </select>
          </Field>
          {auth === "HEADER" && (
            <Field label="鉴权请求头名称">
              <Input
                name="authHeader"
                defaultValue={config.authHeader || "token"}
                placeholder="token / X-API-Key"
                required
              />
            </Field>
          )}
          {auth === "BASIC" && (
            <Field label="用户名">
              <Input
                name="username"
                defaultValue={config.username}
                required
                autoComplete="off"
              />
            </Field>
          )}
          {auth !== "NONE" && (
            <Field label={auth === "BASIC" ? "密码" : "凭证"}>
              <Input
                name="secret"
                type="password"
                autoComplete="new-password"
                placeholder={
                  config.secretConfigured && auth === config.authType
                    ? "已加密保存，留空保留"
                    : "请输入凭证"
                }
              />
            </Field>
          )}
        </div>
        <Field label="其他请求头（JSON对象）">
          <textarea
            name="headers"
            className="min-h-24 w-full rounded-md border bg-background p-3 font-mono text-sm"
            defaultValue={JSON.stringify(config.headers || {}, null, 2)}
            placeholder={'{"X-Source": "EDI"}'}
          />
        </Field>
        <NativeChoice
          name="successMode"
          label="成功响应判定"
          value={config.successMode}
          options={[
            ["JSON_FIELDS", "HTTP 2xx 且 success=true、errCode=0"],
            ["HTTP_STATUS", "仅按 HTTP 2xx 判定成功"],
          ]}
        />
        <div className="form-footer">
          <p>凭证加密保存且不回显，请填在凭证字段。</p>
          <Button type="submit" disabled={action.busy}>
            保存 REST 配置
          </Button>
        </div>
      </fieldset>
    </form>
  )
}

export function HttpNodePanel({
  partner,
  config,
  onSaved,
}: {
  partner: string
  config: HttpNodeConfig
  onSaved: () => void
}) {
  const presets = useRemote("http-presets", httpPresetsApi.list)
  const action = useAction()
  const formRef = useRef<HTMLFormElement>(null)
  const [draft, setDraft] = useState(config)
  const [revision, setRevision] = useState(0)
  const [name, setName] = useState("")
  const [selectedPreset, setSelectedPreset] = useState("")
  const apply = (preset: HttpPreset) => {
    const {
      url,
      method,
      bodyMode,
      authType,
      authHeader,
      timeoutMs,
      successMode,
    } = preset
    setDraft({
      ...draft,
      url,
      method,
      bodyMode,
      authType,
      authHeader,
      timeoutMs,
      successMode,
    })
    setRevision((n) => n + 1)
  }
  return (
    <div className="space-y-5">
      <section className="space-y-3 rounded-md border bg-muted/20 p-4">
        <div className="grid items-end gap-3 md:grid-cols-[minmax(220px,1fr)_minmax(180px,1fr)_auto]">
          <Field label="接口快捷选项">
            <select
              aria-label="接口快捷选项"
              className="h-10 w-full rounded-md border bg-background px-3"
              value={selectedPreset}
              onChange={(e) => {
                const id = e.target.value
                setSelectedPreset(id)
                const preset = presets.data?.find((p) => p.id === id)
                if (preset) apply(preset)
              }}
            >
              <option value="">自定义接口</option>
              {(presets.data || []).map((p) => (
                <option key={p.id} value={p.id}>
                  {p.name}
                  {p.builtin ? "（内置）" : ""}
                </option>
              ))}
            </select>
          </Field>
          <Field label="常用接口名称">
            <Input
              value={name}
              maxLength={80}
              onChange={(e) => setName(e.target.value)}
              placeholder="例如：OMS测试环境"
            />
          </Field>
          <Button
            type="button"
            variant="outline"
            disabled={action.busy || !name.trim()}
            onClick={() =>
              void action.run(async () => {
                if (!formRef.current) throw new Error("接口配置尚未加载")
                const d = new FormData(formRef.current)
                const saved = await httpPresetsApi.save({
                  name: name.trim(),
                  url: String(d.get("url") || ""),
                  method: String(d.get("method")),
                  bodyMode: String(d.get("bodyMode")),
                  authType: String(d.get("authType") || draft.authType),
                  authHeader: String(d.get("authHeader") || ""),
                  timeoutMs: Number(d.get("timeoutMs")),
                  successMode: String(d.get("successMode")),
                })
                presets.refresh()
                setSelectedPreset(saved.id)
                setName("")
              }, "常用接口已保存，可在其他伙伴中选择", { toast: true })
            }
          >
            保存为快捷选项
          </Button>
        </div>
        <p className="text-xs text-muted-foreground">
          快捷选项保存地址与协议参数，不包含凭证、账号、自定义请求头或推送开关。选择后需保存
          REST 配置才会生效；同名常用接口会更新。
        </p>
        <Feedback
          error={presets.error || action.error}
          notice={action.notice}
        />
      </section>
      <HttpNodeForm
        key={revision}
        partner={partner}
        config={draft}
        formRef={formRef}
        onSaved={onSaved}
      />
    </div>
  )
}
