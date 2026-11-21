import { useState } from "react"
import { Input } from "@workspace/ui/components/input"
import { Button } from "@workspace/ui/components/button"
import {
  Choice,
  Field,
  Feedback,
  Loading,
  formatTime,
} from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { workbenchApi, type LogConnector, type LogResult } from "@/services/ai"
export function LogEvidence({ result }: { result: LogResult }) {
  return (
    <section className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <p>
          {result.status} · {result.detail}
        </p>
        <a target="_blank" rel="noreferrer" href={result.sourceLink}>
          打开 OpenObserve
        </a>
      </div>
      {result.truncated && (
        <p className="text-amber-700">
          日志超过100条，结果已截断，请缩小时间范围。
        </p>
      )}
      <div className="divide-y">
        {result.logs.map((log) => (
          <article key={log.id} className="py-3">
            <p className="text-xs text-muted-foreground">
              {formatTime(log.timestamp)} · {log.service} · {log.level}
              {log.trace && (
                <>
                  {" "}
                  ·{" "}
                  <a href={log.sourceLink} target="_blank" rel="noreferrer">
                    trace {log.trace}
                  </a>
                </>
              )}
            </p>
            <p className="mt-2 text-sm break-words whitespace-pre-wrap">
              {log.summary}
            </p>
          </article>
        ))}
      </div>
    </section>
  )
}
export function LogConnectorPanel() {
  const remote = useRemote("openobserve-config", workbenchApi.connector)
  if (remote.loading) return <Loading />
  return (
    <>
      <Feedback error={remote.error} />
      {remote.data && (
        <ConnectorForm
          key={remote.data.revision}
          initial={remote.data}
          onSaved={remote.refresh}
        />
      )}
    </>
  )
}
function ConnectorForm({
  initial,
  onSaved,
}: {
  initial: LogConnector
  onSaved: () => void
}) {
  const [draft, setDraft] = useState(initial),
    [secret, setSecret] = useState(""),
    [order, setOrder] = useState(""),
    [result, setResult] = useState<LogResult>()
  const action = useAction()
  const set = (name: keyof LogConnector, value: string | boolean) =>
    setDraft((d) => ({ ...d, [name]: value }))
  return (
    <section className="surface ai-config-panel space-y-5">
      <div className="flex items-center justify-between">
        <h2 className="text-base font-semibold">OpenObserve 日志连接</h2>
        <label className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={draft.enabled}
            onChange={(e) => set("enabled", e.target.checked)}
          />
          启用查询
        </label>
      </div>
      <Feedback error={action.error} />
      <div className="grid gap-5 md:grid-cols-2">
        {(
          [
            ["baseUrl", "服务地址"],
            ["organization", "组织"],
            ["stream", "日志 Stream"],
            ["username", "只读账号"],
            ["messageField", "日志正文字段"],
            ["serviceField", "服务名字段"],
            ["traceField", "Trace 字段"],
            ["orderField", "订单号字段（留空全文搜索）"],
          ] as const
        ).map(([key, label]) => (
          <Field key={key} label={label}>
            <Input
              value={draft[key]}
              onChange={(e) => set(key, e.target.value)}
            />
          </Field>
        ))}
        <Choice
          label="鉴权方式"
          value={draft.authType}
          options={[
            ["BASIC", "Basic 只读账号"],
            ["BEARER", "Bearer 服务凭据"],
          ]}
          onChange={(v) => set("authType", v)}
        />
        <Field label="查询凭据">
          <Input
            type="password"
            autoComplete="new-password"
            value={secret}
            onChange={(e) => setSecret(e.target.value)}
            placeholder={
              initial.secretConfigured
                ? "已加密保存，留空保留"
                : "通过此处填写，不要发到AI对话"
            }
          />
        </Field>
      </div>
      <div className="flex items-center justify-end border-t pt-4">
        <Button
          disabled={action.busy}
          onClick={() =>
            void action.run(
              async () => {
                await workbenchApi.saveConnector(draft, secret)
                setSecret("")
                onSaved()
              },
              "OpenObserve连接配置已保存",
              { toast: true }
            )
          }
        >
          保存连接配置
        </Button>
      </div>
      <div className="flex flex-wrap items-center gap-3 border-t pt-4">
        <Input
          className="max-w-sm"
          placeholder="输入订单号测试已保存连接"
          value={order}
          onChange={(e) => setOrder(e.target.value)}
        />
        <Button
          variant="outline"
          disabled={action.busy || !order}
          onClick={() =>
            void action.run(
              async () =>
                setResult(
                  await workbenchApi.logs(
                    order,
                    Date.now() - 86400000,
                    Date.now()
                  )
                ),
              "查询完成"
            )
          }
        >
          测试查询（近24小时）
        </Button>
      </div>
      {result && <LogEvidence result={result} />}
    </section>
  )
}
