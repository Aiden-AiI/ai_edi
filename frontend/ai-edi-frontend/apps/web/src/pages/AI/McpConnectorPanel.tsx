import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Field, Feedback, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { LogEvidence } from "./LogConnectorPanel"
import { type LogResult } from "@/services/ai"
import { mcpApi, type McpConnector } from "@/services/ai"
export function McpConnectorPanel() {
  const remote = useRemote("mcp-connector", mcpApi.get)
  return remote.loading ? (
    <Loading />
  ) : (
    <>
      <Feedback error={remote.error} />
      {remote.data && (
        <Form
          key={remote.data.revision}
          initial={remote.data}
          saved={remote.refresh}
        />
      )}
    </>
  )
}
function Form({
  initial,
  saved,
}: {
  initial: McpConnector
  saved: () => void
}) {
  const [order, setOrder] = useState(""),
    [logs, setLogs] = useState<LogResult>()
  const [draft, setDraft] = useState(initial),
    [secret, setSecret] = useState(""),
    [tools, setTools] =
      useState<{ name: string; description: string; allowed: boolean }[]>()
  const action = useAction()
  return (
    <section className="surface ai-config-panel space-y-5">
      <div className="flex justify-between">
        <h2 className="font-semibold">MCP 网关连接</h2>
        <label className="flex items-center gap-2">
          <input
            type="checkbox"
            checked={draft.enabled}
            onChange={(e) => setDraft({ ...draft, enabled: e.target.checked })}
          />
          启用只读工具
        </label>
      </div>
      <Feedback error={action.error} />
      <div className="grid gap-4 md:grid-cols-2">
        {(
          [
            ["baseUrl", "网关基础地址"],
            ["gatewayId", "Gateway ID"],
            ["protocolVersion", "MCP 协议版本"],
          ] as const
        ).map(([key, label]) => (
          <Field key={key} label={label}>
            <Input
              value={draft[key]}
              onChange={(e) => setDraft({ ...draft, [key]: e.target.value })}
            />
          </Field>
        ))}
        <Field label="网关 API Key">
          <Input
            type="password"
            autoComplete="new-password"
            value={secret}
            onChange={(e) => setSecret(e.target.value)}
            placeholder={
              initial.secretConfigured
                ? "已加密保存，留空保留"
                : "仅在此填写，不发送给模型"
            }
          />
        </Field>
      </div>
      <div className="flex justify-end gap-3 border-t pt-4">
        <Button
          variant="outline"
          disabled={action.busy || !initial.enabled}
          onClick={() =>
            void action.run(
              async () => setTools(await mcpApi.tools()),
              "只读工具已读取"
            )
          }
        >
          测试并读取工具
        </Button>
        <Button
          disabled={action.busy}
          onClick={() =>
            void action.run(
              async () => {
                await mcpApi.save(draft, secret)
                saved()
              },
              "MCP连接配置已保存",
              { toast: true }
            )
          }
        >
          保存网关配置
        </Button>
      </div>
      <div className="flex flex-wrap items-center gap-3 border-t pt-4">
        <Input
          className="max-w-sm"
          aria-label="网关测试订单号"
          placeholder="输入订单号验证网关转发"
          value={order}
          onChange={(e) => setOrder(e.target.value)}
        />
        <Button
          variant="outline"
          disabled={action.busy || !initial.enabled || !order.trim()}
          onClick={() =>
            void action.run(
              async () =>
                setLogs(
                  await mcpApi.logs(order, Date.now() - 86400000, Date.now())
                ),
              "网关只读查询完成"
            )
          }
        >
          验证订单日志工具
        </Button>
      </div>
      {logs && <LogEvidence result={logs} />}
      {tools && (
        <div className="divide-y">
          {tools.map((t) => (
            <div key={t.name} className="py-3">
              <strong>{t.name}</strong>
              <span className="ml-3 text-xs">
                {t.allowed ? "允许只读调用" : "未开放给助手"}
              </span>
              <p className="mt-2 text-sm text-muted-foreground">
                {t.description}
              </p>
            </div>
          ))}
        </div>
      )}
      <p className="text-xs text-muted-foreground">
        仅开放
        edi_search_order、edi_search_order_logs。模型无法指定URL、SQL或任意工具名称。
      </p>
    </section>
  )
}
