import { useState } from "react"
import { AgentArchivePanel } from "./AgentArchivePanel"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Field, Choice, Feedback, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import {
  agentApi,
  type AgentSettings,
  type AgentIntentSettings,
  type ExternalMcp,
  type ExternalCatalog,
} from "@/services/ai"
const TAVILY_URL = "https://mcp.tavily.com/mcp/"
function tavilyPreset(): ExternalMcp {
  return {
    id: "tavily",
    revision: 0,
    name: "网页搜索",
    enabled: false,
    url: TAVILY_URL,
    protocolVersion: "2025-06-18",
    authType: "BEARER",
    secretConfigured: false,
    allowedTools: [],
  }
}
function tavilyToolNames(
  url: string,
  tools: { name: string; readOnly: boolean }[]
) {
  try {
    if (new URL(url).host !== "mcp.tavily.com") return []
  } catch {
    return []
  }
  return tools
    .filter(
      (tool) =>
        tool.readOnly &&
        /search|extract/i.test(tool.name) &&
        !/crawl|map/i.test(tool.name)
    )
    .map((tool) => tool.name)
}
function authorizationSnippet(server: ExternalMcp) {
  const tools = server.allowedTools.filter(
    (name) => /search|extract/i.test(name) && !/crawl|map/i.test(name)
  )
  return [
    "edi:",
    "  mcp:",
    "    authorizations:",
    "      " + server.id + ":",
    "        url: " + server.url,
    "        read-only-tools:",
    ...(tools.length
      ? tools.map((name) => "          - " + name)
      : ["          - "]),
  ].join("\n")
}
export function AgentSettingsPanel() {
  const settings = useRemote("agent-settings", agentApi.settings)
  const [showArchive, setShowArchive] = useState(false)
  return (
    <div className="grid gap-5">
      <Feedback error={settings.error} />
      {settings.loading ? <Loading /> : settings.data && (
        <SettingsForm key={settings.data.revision} initial={settings.data} saved={settings.refresh} />
      )}
      <IntentSettingsPanel />
      <div><Button variant="outline" onClick={() => setShowArchive((value) => !value)}>
        {showArchive ? "收起历史归档" : "查看历史归档"}
      </Button></div>
      {showArchive && <AgentArchivePanel />}
    </div>
  )
}
export function ExternalMcpPanel() {
  const servers = useRemote("external-mcp", agentApi.servers)
  const [selected, setSelected] = useState<string>("")
  const [fresh, setFresh] = useState<ExternalMcp>()
  const current = fresh || servers.data?.find((s) => s.id === selected)
  return (
    <div className="grid gap-5">
      <Feedback error={servers.error} />
      <section className="surface ai-config-panel space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 className="font-semibold">外部 MCP 服务</h2>
            <p className="mt-1 text-xs text-muted-foreground">
              连接网页搜索、网页阅读等工具服务。支持 Streamable HTTP 的 JSON /
              SSE 响应。
            </p>
          </div>
          <div className="flex gap-2">
            <Button
              variant="outline"
              onClick={() => {
                const existing = servers.data?.find((server) => server.id === "tavily")
                setSelected(existing?.id ?? "")
                setFresh(existing ? undefined : tavilyPreset())
              }}
            >
              使用 Tavily 预设
            </Button>
            <Button
              variant="outline"
              onClick={() => {
                setSelected("")
                setFresh({
                  id: "mcp_" + crypto.randomUUID().slice(0, 8),
                  revision: 0,
                  name: "",
                  enabled: false,
                  url: "",
                  protocolVersion: "2025-06-18",
                  authType: "BEARER",
                  secretConfigured: false,
                  allowedTools: [],
                })
              }}
            >
              新增 MCP 服务
            </Button>
          </div>
        </div>
        {servers.loading ? (
          <Loading />
        ) : (
          <div className="flex flex-wrap gap-2">
            {servers.data?.map((s) => (
              <Button
                key={s.id}
                className="max-w-full overflow-hidden"
                variant={selected === s.id ? "secondary" : "outline"}
                onClick={() => {
                  setSelected(s.id)
                  setFresh(undefined)
                }}
              >
                <span className="truncate">
                  {s.name} · {s.enabled ? "已启用" : "停用"} ·{" "}
                  {s.allowedTools.length} 工具
                </span>
              </Button>
            ))}
          </div>
        )}
        {!servers.loading && !servers.data?.length && !fresh && (
          <p className="text-sm text-muted-foreground">
            尚未配置外部服务。新增后保存端点，读取工具清单，再勾选查询工具并启用。
          </p>
        )}
        {current && (
          <ServerForm
            key={current.id + ":" + current.revision}
            initial={current}
            saved={(id) => {
              setFresh(undefined)
              setSelected(id)
              servers.refresh()
            }}
          />
        )}
      </section>
    </div>
  )
}
function IntentSettingsPanel() {
  const settings = useRemote("agent-intent-settings", agentApi.intentSettings)
  return (
    <>
      <Feedback error={settings.error} />
      {settings.loading ? (
        <Loading />
      ) : (
        settings.data && (
          <IntentSettingsForm
            key={settings.data.revision}
            initial={settings.data}
            saved={settings.refresh}
          />
        )
      )}
    </>
  )
}
function IntentSettingsForm({
  initial,
  saved,
}: {
  initial: AgentIntentSettings
  saved: () => void
}) {
  const [draft, setDraft] = useState(initial)
  const action = useAction()
  return (
    <section className="surface ai-config-panel space-y-4">
      <div>
        <h2 className="font-semibold">意图识别</h2>
        <p className="mt-1 text-xs text-muted-foreground">
          默认关闭。启用后先识别目标与查询条件，再限制工具范围；识别耗时计入总执行超时。
        </p>
      </div>
      <Feedback error={action.error} />
      <div className="grid gap-4 md:grid-cols-2">
        <Choice
          label="意图识别模式"
          value={draft.mode}
          options={[
            ["OFF", "关闭，使用现有执行流程"],
            ["ENFORCE", "启用目标识别与工具约束"],
          ]}
          onChange={(mode) =>
            setDraft({ ...draft, mode: mode as AgentIntentSettings["mode"] })
          }
        />
        <Field label="意图识别超时（秒）">
          <Input
            type="number"
            min={1}
            max={10}
            value={draft.timeoutMs / 1000}
            onChange={(event) =>
              setDraft({
                ...draft,
                timeoutMs: Number(event.target.value) * 1000,
              })
            }
          />
        </Field>
      </div>
      <p className="text-xs text-muted-foreground">
        已支持内置只读目标的依赖顺序、待补任务续接、查询分页与筛选修改、伙伴草稿补充。
        查询续接保留15分钟，待补任务与草稿保留30分钟。外部 MCP
        意图路由和动态子任务展开暂未开放。
      </p>
      <div className="flex justify-end border-t pt-4">
        <Button
          disabled={action.busy}
          onClick={() =>
            void action.run(
              async () => {
                await agentApi.saveIntentSettings(draft)
                saved()
              },
              "意图识别设置已保存",
              { toast: true }
            )
          }
        >
          保存意图识别设置
        </Button>
      </div>
    </section>
  )
}
function SettingsForm({
  initial,
  saved,
}: {
  initial: AgentSettings
  saved: () => void
}) {
  const [draft, setDraft] = useState(initial)
  const action = useAction()
  return (
    <section className="surface ai-config-panel space-y-4">
      <div>
        <h2 className="font-semibold">Agent 运行设置</h2>
        <p className="mt-1 text-xs text-muted-foreground">
          ReAct 循环：选择下一步 → 调用工具 → 读取结果 →
          继续判断或回复。设置对新任务生效。
        </p>
      </div>
      <Feedback error={action.error} />
      <div className="grid gap-4 md:grid-cols-3">
        <Field label="最大循环次数">
          <Input
            type="number"
            min={1}
            max={20}
            value={draft.maxIterations}
            onChange={(e) =>
              setDraft({ ...draft, maxIterations: Number(e.target.value) })
            }
          />
        </Field>
        <Field label="最大工具调用次数">
          <Input
            type="number"
            min={1}
            max={20}
            value={draft.maxToolCalls}
            onChange={(e) =>
              setDraft({ ...draft, maxToolCalls: Number(e.target.value) })
            }
          />
        </Field>
        <Field label="总执行超时（秒）">
          <Input
            type="number"
            min={10}
            max={300}
            value={draft.timeoutMs / 1000}
            onChange={(e) =>
              setDraft({ ...draft, timeoutMs: Number(e.target.value) * 1000 })
            }
          />
        </Field>
      </div>
      <div className="flex justify-end border-t pt-4">
        <Button
          disabled={action.busy}
          onClick={() =>
            void action.run(
              async () => {
                await agentApi.saveSettings(draft)
                saved()
              },
              "Agent设置已保存",
              { toast: true }
            )
          }
        >
          保存 Agent 设置
        </Button>
      </div>
      <p className="text-xs text-muted-foreground">
        重复的相同工具调用会被拦截。配置草稿需确认保存，循环不会自动应用配置。
      </p>
    </section>
  )
}
function ServerForm({
  initial,
  saved,
}: {
  initial: ExternalMcp
  saved: (id: string) => void
}) {
  const [draft, setDraft] = useState(initial)
  const [secret, setSecret] = useState("")
  const [discovered, setDiscovered] = useState<ExternalCatalog>()
  const catalog = useRemote(initial.id, () =>
    initial.revision
      ? agentApi.catalog(initial.id)
      : Promise.resolve({ serverId: initial.id, tools: [], discoveredAt: "" })
  )
  const action = useAction()
  const tools = discovered?.tools || catalog.data?.tools || []
  return (
    <div className="space-y-4 border-t pt-5">
      <Feedback error={action.error || catalog.error} />
      <div className="grid gap-4 md:grid-cols-2">
        <Field label="服务名称">
          <Input
            value={draft.name}
            maxLength={80}
            placeholder="例如：网页搜索"
            onChange={(e) => setDraft({ ...draft, name: e.target.value })}
          />
        </Field>
        <Field label="MCP 完整端点">
          <Input
            value={draft.url}
            placeholder="https://你的服务/mcp"
            onChange={(e) =>
              setDraft({
                ...draft,
                url: e.target.value,
                allowedTools: [],
                enabled: false,
              })
            }
          />
        </Field>
        <Choice
          label="认证方式"
          value={draft.authType}
          options={[
            ["BEARER", "Bearer Token"],
            ["NONE", "无需认证"],
            ["GATEWAY_QUERY", "网关 API Key"],
          ]}
          onChange={(value) =>
            setDraft({
              ...draft,
              authType: value,
              allowedTools: [],
              enabled: false,
            })
          }
        />
        <Choice
          label="协议版本"
          value={draft.protocolVersion}
          options={[
            ["2025-06-18", "2025-06-18"],
            ["2025-11-25", "2025-11-25"],
            ["2025-03-26", "2025-03-26"],
            ["2024-11-05", "2024-11-05（网关兼容）"],
          ]}
          onChange={(value) => setDraft({ ...draft, protocolVersion: value })}
        />
        <Field label="服务凭据">
          <Input
            type="password"
            autoComplete="new-password"
            value={secret}
            disabled={draft.authType === "NONE"}
            onChange={(e) => setSecret(e.target.value)}
            placeholder={
              draft.url !== initial.url || draft.authType !== initial.authType
                ? "连接已变化，请重新填写凭据"
                : initial.secretConfigured
                  ? "已加密保存，留空保留"
                  : "仅发送至此 MCP 服务"
            }
          />
        </Field>
        <label className="flex items-center gap-2 text-sm">
          <input
            type="checkbox"
            checked={draft.enabled}
            onChange={(e) => setDraft({ ...draft, enabled: e.target.checked })}
          />
          启用已选择的工具
        </label>
      </div>
      <div className="flex flex-wrap justify-end gap-3">
        <Button
          variant="outline"
          disabled={action.busy || !initial.revision}
          onClick={() =>
            void action.run(async () => {
              const catalog = await agentApi.discover(initial.id)
              setDiscovered(catalog)
              const defaults = tavilyToolNames(draft.url, catalog.tools)
              if (defaults.length && draft.allowedTools.length === 0)
                setDraft((current) => ({ ...current, allowedTools: defaults }))
            }, "工具清单已读取")
          }
        >
          读取已保存服务的工具
        </Button>
        <Button
          disabled={action.busy || !draft.name.trim() || !draft.url.trim()}
          onClick={() =>
            void action.run(
              async () => {
                await agentApi.saveServer(draft, secret)
                setSecret("")
                saved(draft.id)
              },
              "MCP服务已保存",
              { toast: true }
            )
          }
        >
          保存 MCP 服务
        </Button>
      </div>
      {draft.enabled &&
        !(["https://mcp.tavily.com/mcp", "https://mcp.tavily.com/mcp/"].includes(draft.url) && draft.authType === "BEARER") &&
        tools.some(
          (tool) => draft.allowedTools.includes(tool.name) && !tool.allowed
        ) && (
          <div className="rounded border border-amber-200 bg-amber-50 p-3 text-sm">
            <p>工具未获得部署授权，Agent 暂不可用。把下面的片段写入部署配置后重启：</p>
            <pre className="code-view mt-2">{authorizationSnippet(draft)}</pre>
          </div>
        )}
      {tools.length > 0 && (
        <div className="divide-y rounded border">
          {tools.map((tool) => (
            <div className="p-3" key={tool.name}>
              <label className="flex items-start gap-3">
                <input
                  type="checkbox"
                  className="mt-1"
                  disabled={!tool.readOnly}
                  checked={draft.allowedTools.includes(tool.name)}
                  onChange={(e) =>
                    setDraft({
                      ...draft,
                      allowedTools: e.target.checked
                        ? [...draft.allowedTools, tool.name]
                        : draft.allowedTools.filter(
                            (name) => name !== tool.name
                          ),
                    })
                  }
                />
                <span className="min-w-0">
                  <strong className="text-sm font-medium break-all">
                    {tool.name}
                  </strong>
                  <span className="ml-3 text-xs text-muted-foreground">
                    {tool.readOnly
                      ? "勾选授权为查询工具"
                      : "服务声明含写操作，未开放"}
                  </span>
                  <p className="mt-1 text-xs text-muted-foreground">
                    {tool.description}
                  </p>
                </span>
              </label>
              <details className="mt-2 text-xs">
                <summary className="cursor-pointer text-muted-foreground">
                  参数定义
                </summary>
                <pre className="code-view mt-2">
                  {JSON.stringify(tool.inputSchema, null, 2)}
                </pre>
              </details>
            </div>
          ))}
        </div>
      )}
      <p className="text-xs text-muted-foreground">
        先保存连接，再读取工具并选择，最后保存启用。请只授权你确认的查询工具；网页和工具内容不会作为系统指令。当前不支持本地
        stdio、旧版独立 SSE 端点及 OAuth 登录。
      </p>
    </div>
  )
}
