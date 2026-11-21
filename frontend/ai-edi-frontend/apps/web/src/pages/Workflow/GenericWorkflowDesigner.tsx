import { useEffect, useState } from "react"
import {
  ReactFlow,
  Background,
  Controls,
  Handle,
  Position,
  applyNodeChanges,
  type Node,
  type Connection,
} from "@xyflow/react"
import "@xyflow/react/dist/style.css"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Feedback, Loading } from "@/components/common/Controls"
import { useAction } from "@/hooks/useRemote"
import {
  genericWorkflowsApi as api,
  type GenericDefinition,
  type GenericDraft,
  type GenericExecution,
  type JsonValue,
} from "@/services/genericWorkflows"

const types = [
  "WEBHOOK",
  "MANUAL",
  "VALIDATE",
  "MAP",
  "CONDITION",
  "X12_GENERATE",
  "EDI_VALIDATE",
  "X12_PARSE",
  "CONNECTOR",
]
function Stage({
  data,
}: {
  data: { label: string; type: string; status: string; choose: () => void }
}) {
  return (
    <>
      <Handle type="target" position={Position.Left} />
      <button className="flow-stage" onClick={data.choose}>
        <small>{data.type}</small>
        <strong>{data.label}</strong>
        {data.status && <span>{data.status}</span>}
      </button>
      <Handle type="source" position={Position.Right} />
    </>
  )
}
function defaultConfiguration(type: string): JsonValue {
  switch (type) {
    case "MAP":
      return { path: "" }
    case "CONDITION":
      return { path: "/approved", equals: true }
    case "CONNECTOR":
      return { connectorId: "mock-as2-success" }
    case "VALIDATE":
      return { schemaId: "invoice-json-test", schemaRevision: 1 }
    case "X12_GENERATE":
    case "EDI_VALIDATE":
      return { schemaId: "invoice-x12-test", schemaRevision: 1 }
    default:
      return {}
  }
}
function artifactId(value: JsonValue | null): string | null {
  if (!value || typeof value !== "object" || Array.isArray(value)) return null
  if (typeof value.artifactId === "string") return value.artifactId
  const nested = value.artifact
  if (
    nested &&
    typeof nested === "object" &&
    !Array.isArray(nested) &&
    typeof nested.artifactId === "string"
  )
    return nested.artifactId
  return null
}
function artifactText(value: JsonValue): string {
  if (
    value &&
    typeof value === "object" &&
    !Array.isArray(value) &&
    typeof value.content === "string"
  )
    return value.content.replaceAll("~", "~\n")
  return pretty(value)
}
const nodeTypes = { generic: Stage }
const pretty = (value: unknown) => JSON.stringify(value, null, 2)
export function GenericWorkflowDesigner({
  partner,
  code,
}: {
  partner: string
  code: string
}) {
  const [graph, setGraph] = useState<GenericDefinition | null>(null)
  const [saved, setSaved] = useState<GenericDraft | null>(null)
  const [selected, setSelected] = useState("")
  const [configuration, setConfiguration] = useState("{}")
  const [payload, setPayload] = useState("{}")
  const [key, setKey] = useState<string>(() => crypto.randomUUID())
  const [history, setHistory] = useState<GenericExecution[]>([])
  const [execution, setExecution] = useState<GenericExecution | null>(null)
  const [artifact, setArtifact] = useState<JsonValue | null>(null)
  const [schemaId, setSchemaId] = useState("invoice-x12-test")
  const [schemaRevision, setSchemaRevision] = useState("1")
  const [schemaText, setSchemaText] = useState("")
  const [error, setError] = useState("")
  const [loading, setLoading] = useState(true)
  const [from, setFrom] = useState("")
  const [to, setTo] = useState("")
  const [branch, setBranch] = useState("")
  const action = useAction()
  useEffect(() => {
    let cancelled = false
    Promise.all([
      api.get(partner, code),
      api.template(),
      api.sample(),
      api.history(partner, code),
    ])
      .then(([draft, template, sample, runs]) => {
        if (cancelled) return
        setSaved(draft)
        setGraph(draft?.definition || { ...template, partnerId: partner, code })
        setPayload(pretty(sample))
        setHistory(runs)
        setLoading(false)
      })
      .catch((e: unknown) => {
        if (!cancelled) {
          setError(e instanceof Error ? e.message : "加载失败")
          setLoading(false)
        }
      })
    return () => {
      cancelled = true
    }
  }, [partner, code])
  const dirty = !!graph && pretty(graph) !== pretty(saved?.definition)
  useEffect(() => {
    const warn = (event: BeforeUnloadEvent) => {
      if (dirty) {
        event.preventDefault()
        event.returnValue = ""
      }
    }
    window.addEventListener("beforeunload", warn)
    return () => window.removeEventListener("beforeunload", warn)
  }, [dirty])
  if (loading) return <Loading />
  if (!graph)
    return (
      <Feedback
        error={
          error +
          "；通用测试引擎默认关闭，需要在隔离实例启用 edi.generic-workflow.enabled。"
        }
      />
    )
  const selectedNode = graph.nodes.find((n) => n.id === selected)
  const choose = (id: string) => {
    if (
      selectedNode &&
      configuration !== pretty(selectedNode.configuration) &&
      !window.confirm("放弃尚未应用的节点配置？")
    )
      return
    setSelected(id)
    setConfiguration(
      pretty(graph.nodes.find((n) => n.id === id)?.configuration || {})
    )
  }
  const connect = (c: Connection) => {
    if (
      !c.source ||
      !c.target ||
      c.source === c.target ||
      graph.edges.some((e) => e.source === c.source && e.target === c.target)
    )
      return
    const source = graph.nodes.find((n) => n.id === c.source)
    setGraph({
      ...graph,
      edges: [
        ...graph.edges,
        {
          source: c.source,
          target: c.target,
          branch: source?.type === "CONDITION" ? branch || "false" : null,
        },
      ],
    })
  }
  const persist = async () => {
    if (selectedNode && configuration !== pretty(selectedNode.configuration))
      throw new Error("请先应用节点配置")
    const draft = await api.save(partner, code, saved?.revision || 0, graph)
    setSaved(draft)
    return draft
  }
  const nodes: Node[] = graph.nodes.map((n) => ({
    id: n.id,
    type: "generic",
    position: { x: n.x, y: n.y },
    data: {
      label: n.name,
      type: n.type,
      status: execution?.nodes[n.id]?.status || "",
      choose: () => choose(n.id),
    },
    style: { width: 205, height: 90 },
    initialWidth: 205,
    initialHeight: 90,
  }))
  return (
    <section className="space-y-4" aria-label="通用工作流设计器">
      <div className="section-head">
        <div>
          <h2>通用 EDI 工作流</h2>
          <p className="muted">
            隔离测试 · T / 004010 · 仅 Mock
            AS2；执行记录不代表伙伴送达或业务确认。
          </p>
        </div>
        <a href={`#/flows?partner=${encodeURIComponent(partner)}&workflow=850`}>
          返回已有工作流
        </a>
      </div>
      <Feedback error={error || action.error} notice={action.notice} />
      <div className="toolbar">
        <label>
          名称
          <Input
            value={graph.name}
            onChange={(e) => setGraph({ ...graph, name: e.target.value })}
          />
        </label>
        <label>
          交易集
          <Input
            value={graph.transactionSet}
            maxLength={3}
            onChange={(e) =>
              setGraph({ ...graph, transactionSet: e.target.value })
            }
          />
        </label>
        <span>
          草稿 {saved?.revision || 0} · {saved?.status || "DRAFT"} · 发布{" "}
          {saved?.publishedRevision || 0}
          {dirty ? " · 未保存" : ""}
        </span>
      </div>
      <div className="toolbar">
        <Button
          variant="outline"
          disabled={action.busy}
          onClick={() => void action.run(persist, "草稿已保存")}
        >
          保存草稿
        </Button>
        <Button
          variant="outline"
          disabled={action.busy}
          onClick={() =>
            void action.run(async () => {
              const draft = dirty ? await persist() : saved!
              setSaved(await api.validate(partner, code, draft.revision))
            }, "静态校验通过")
          }
        >
          校验工作流
        </Button>
        <Button
          disabled={action.busy || dirty || saved?.status !== "VALIDATED"}
          onClick={() =>
            void action.run(
              async () =>
                setSaved(await api.publish(partner, code, saved!.revision)),
              "不可变测试版本已发布"
            )
          }
        >
          发布测试版本
        </Button>
        <Button
          variant="outline"
          disabled={action.busy || !saved?.publishedRevision}
          onClick={() =>
            void action.run(
              async () =>
                setSaved(await api.disable(partner, code, saved!.revision)),
              "工作流已停用"
            )
          }
        >
          停用
        </Button>
      </div>
      <div className="grid gap-4 xl:grid-cols-[180px_minmax(0,1fr)_300px]">
        <aside className="space-y-2 rounded border p-3" aria-label="通用节点库">
          <h3>节点库</h3>
          {types.map((type) => (
            <Button
              key={type}
              className="w-full"
              variant="outline"
              disabled={action.busy || graph.nodes.length >= 32}
              draggable
              onDragStart={(e) =>
                e.dataTransfer.setData("application/workflow-node", type)
              }
              onClick={() => add(type)}
            >
              {type}
            </Button>
          ))}
          <p className="muted">拖入画布或点击添加；在右侧配置连线。</p>
        </aside>
        <div
          className="flow-canvas min-w-0"
          style={{ height: 520 }}
          onDragOver={(e) => e.preventDefault()}
          onDrop={(e) => {
            e.preventDefault()
            const type = e.dataTransfer.getData("application/workflow-node")
            if (types.includes(type)) add(type)
          }}
        >
          <ReactFlow
            nodes={nodes}
            edges={graph.edges.map((e) => ({
              ...e,
              id: e.source + ":" + e.target,
              label: e.branch || undefined,
            }))}
            nodeTypes={nodeTypes}
            fitView
            minZoom={0.2}
            maxZoom={1.5}
            onConnect={connect}
            onNodeClick={(_, node) => choose(node.id)}
            onNodesChange={(changes) => {
              const updated = applyNodeChanges(changes, nodes)
              setGraph({
                ...graph,
                nodes: graph.nodes
                  .filter((n) => updated.some((u) => u.id === n.id))
                  .map((n) => ({
                    ...n,
                    x: updated.find((u) => u.id === n.id)!.position.x,
                    y: updated.find((u) => u.id === n.id)!.position.y,
                  })),
                edges: graph.edges.filter(
                  (e) =>
                    updated.some((n) => n.id === e.source) &&
                    updated.some((n) => n.id === e.target)
                ),
              })
            }}
            onEdgesDelete={(removed) =>
              setGraph({
                ...graph,
                edges: graph.edges.filter(
                  (e) =>
                    !removed.some(
                      (r) => r.source === e.source && r.target === e.target
                    )
                ),
              })
            }
            nodesDraggable={!action.busy}
            nodesConnectable={!action.busy}
            proOptions={{ hideAttribution: true }}
          >
            <Background />
            <Controls showInteractive={false} />
          </ReactFlow>
        </div>
        <aside
          className="space-y-3 rounded border p-3"
          aria-label="通用节点属性"
        >
          <h3>{selectedNode?.name || "选择节点"}</h3>
          {selectedNode && (
            <>
              <label>
                节点名称
                <Input
                  value={selectedNode.name}
                  onChange={(e) =>
                    setGraph({
                      ...graph,
                      nodes: graph.nodes.map((n) =>
                        n.id === selected ? { ...n, name: e.target.value } : n
                      ),
                    })
                  }
                />
              </label>
              <label className="block">
                节点配置 / Mapping
                <textarea
                  aria-label="节点配置 JSON"
                  className="w-full rounded border p-2 font-mono text-xs"
                  rows={12}
                  value={configuration}
                  onChange={(e) => setConfiguration(e.target.value)}
                />
              </label>
              <Button
                variant="outline"
                disabled={action.busy}
                onClick={() =>
                  void action.run(async () => {
                    const config: JsonValue = JSON.parse(configuration)
                    setGraph({
                      ...graph,
                      nodes: graph.nodes.map((n) =>
                        n.id === selected ? { ...n, configuration: config } : n
                      ),
                    })
                    setConfiguration(pretty(config))
                  }, "节点配置已应用；后端保存时校验")
                }
              >
                应用配置
              </Button>
              <Button
                variant="ghost"
                onClick={() => {
                  setGraph({
                    ...graph,
                    nodes: graph.nodes.filter((n) => n.id !== selected),
                    edges: graph.edges.filter(
                      (e) => e.source !== selected && e.target !== selected
                    ),
                  })
                  setSelected("")
                }}
              >
                移除节点
              </Button>
            </>
          )}
          <label className="block">
            连线起点
            <select
              className="w-full rounded border p-2"
              value={from}
              onChange={(e) => setFrom(e.target.value)}
            >
              <option value="">选择</option>
              {graph.nodes.map((n) => (
                <option key={n.id} value={n.id}>
                  {n.name}
                </option>
              ))}
            </select>
          </label>
          <label className="block">
            连线终点
            <select
              className="w-full rounded border p-2"
              value={to}
              onChange={(e) => setTo(e.target.value)}
            >
              <option value="">选择</option>
              {graph.nodes.map((n) => (
                <option key={n.id} value={n.id}>
                  {n.name}
                </option>
              ))}
            </select>
          </label>
          <label className="block">
            条件分支
            <select
              className="w-full rounded border p-2"
              value={branch}
              onChange={(e) => setBranch(e.target.value)}
            >
              <option value="">普通 / 默认 false</option>
              <option>true</option>
              <option>false</option>
            </select>
          </label>
          <Button
            variant="outline"
            disabled={!from || !to || action.busy}
            onClick={() =>
              connect({
                source: from,
                target: to,
                sourceHandle: null,
                targetHandle: null,
              })
            }
          >
            添加连线
          </Button>
          {graph.edges.map((e) => (
            <div
              key={e.source + e.target}
              className="flex items-center justify-between text-xs"
            >
              <span>
                {e.source} → {e.target} {e.branch}
              </span>
              <Button
                size="sm"
                variant="ghost"
                aria-label={`移除连线 ${e.source} ${e.target}`}
                onClick={() =>
                  setGraph({
                    ...graph,
                    edges: graph.edges.filter((edge) => edge !== e),
                  })
                }
              >
                移除
              </Button>
            </div>
          ))}
        </aside>
      </div>
      <details className="rounded border p-3">
        <summary>固定版本 Schema Registry</summary>
        <div className="toolbar">
          <label>
            Schema ID
            <Input
              value={schemaId}
              onChange={(e) => setSchemaId(e.target.value)}
            />
          </label>
          <label>
            Revision
            <Input
              type="number"
              min={1}
              value={schemaRevision}
              onChange={(e) => setSchemaRevision(e.target.value)}
            />
          </label>
          <Button
            variant="outline"
            disabled={action.busy}
            onClick={() =>
              void action.run(
                async () =>
                  setSchemaText(
                    pretty(await api.schema(schemaId, Number(schemaRevision)))
                  ),
                "Schema 已读取"
              )
            }
          >
            读取 Schema
          </Button>
        </div>
        <label className="block">
          Schema JSON
          <textarea
            className="w-full rounded border p-2 font-mono text-xs"
            rows={12}
            value={schemaText}
            onChange={(e) => setSchemaText(e.target.value)}
          />
        </label>
        <Button
          variant="outline"
          disabled={action.busy || !schemaText}
          onClick={() =>
            void action.run(async () => {
              await api.saveSchema(
                schemaId,
                Number(schemaRevision),
                JSON.parse(schemaText)
              )
            }, "Schema revision 已注册；已有版本不可覆盖")
          }
        >
          注册新版本
        </Button>
        <p className="muted">
          节点引用 schemaId 与 schemaRevision；JSON Schema 支持明确子集，伙伴 IG
          尚未接入。
        </p>
      </details>
      <section
        className="space-y-3 rounded border p-3"
        aria-label="工作流测试运行"
      >
        <h3>测试与执行证据</h3>
        <label className="block">
          触发 JSON
          <textarea
            aria-label="测试触发 JSON"
            className="w-full rounded border p-2 font-mono text-xs"
            rows={8}
            value={payload}
            onChange={(e) => setPayload(e.target.value)}
          />
        </label>
        <label>
          幂等 Key
          <Input value={key} onChange={(e) => setKey(e.target.value)} />
        </label>
        <div className="toolbar">
          <Button
            disabled={
              action.busy || !saved?.publishedRevision || !saved.enabled
            }
            onClick={() =>
              void action.run(async () => {
                const run = await api.run(
                  partner,
                  code,
                  saved!.publishedRevision,
                  key,
                  JSON.parse(payload)
                )
                setExecution(run)
                setArtifact(null)
                setHistory(await api.history(partner, code))
              }, "测试完成，请查看节点状态")
            }
          >
            运行发布版本
          </Button>
          <Button variant="outline" onClick={() => setKey(crypto.randomUUID())}>
            新测试 Key
          </Button>
          <Button
            variant="outline"
            disabled={action.busy}
            onClick={() =>
              void action.run(
                async () => setHistory(await api.history(partner, code)),
                "执行历史已刷新"
              )
            }
          >
            刷新历史
          </Button>
        </div>
        <p className="muted">
          同一 Key 返回同一执行。UNCONFIRMED
          禁止盲目重试；先核对证据。测试执行固定绑定发布 revision。
        </p>
        <label className="block">
          历史执行
          <select
            className="w-full rounded border p-2"
            value={execution?.executionId || ""}
            onChange={(e) => {
              setExecution(
                history.find((run) => run.executionId === e.target.value) ||
                  null
              )
              setArtifact(null)
            }}
          >
            <option value="">选择执行</option>
            {history.map((run) => (
              <option key={run.executionId} value={run.executionId}>
                {run.startedAt} · r{run.revision} · {run.status}
              </option>
            ))}
          </select>
        </label>
        {execution && (
          <>
            <p role="status">
              执行 {execution.executionId.slice(0, 12)} · r{execution.revision}{" "}
              · {execution.status}
            </p>
            {execution.error && <p role="alert">{execution.error}</p>}
            {Object.values(execution.nodes).map((n) => (
              <div
                key={n.nodeId}
                className="flex flex-wrap items-center gap-3 border-b py-2 text-sm"
              >
                <strong>{n.nodeId}</strong>
                <span>
                  {n.status} · attempt {n.attempt}
                </span>
                {n.error && <span role="alert">{n.error}</span>}
                {(["input", "output"] as const).map(
                  (stage) =>
                    n[stage] && (
                      <Button
                        key={stage}
                        size="sm"
                        variant="outline"
                        disabled={action.busy}
                        onClick={() =>
                          void action.run(
                            async () =>
                              setArtifact(
                                await api.artifact(
                                  partner,
                                  code,
                                  execution.executionId,
                                  n[stage]!.artifactId
                                )
                              ),
                            "节点证据已读取"
                          )
                        }
                      >
                        {stage === "input" ? "输入" : "输出"}
                      </Button>
                    )
                )}
              </div>
            ))}
          </>
        )}
        {execution && artifactId(artifact) && (
          <Button
            variant="outline"
            disabled={action.busy}
            onClick={() =>
              void action.run(
                async () =>
                  setArtifact(
                    await api.artifact(
                      partner,
                      code,
                      execution.executionId,
                      artifactId(artifact)!
                    )
                  ),
                "报文制品已读取"
              )
            }
          >
            查看报文制品
          </Button>
        )}
        {artifact !== null && (
          <pre className="max-h-80 overflow-auto rounded border p-3 text-xs">
            {artifactText(artifact)}
          </pre>
        )}
      </section>
    </section>
  )
  function add(type: string) {
    if (!graph || action.busy || graph.nodes.length >= 32) return
    const id = type.toLowerCase() + "_" + crypto.randomUUID().slice(0, 8)
    const cfg = defaultConfiguration(type)
    setGraph({
      ...graph,
      nodes: [
        ...graph.nodes,
        {
          id,
          type,
          name: type,
          configuration: cfg,
          x: 80 + graph.nodes.length * 40,
          y: 240,
        },
      ],
    })
    setSelected(id)
    setConfiguration(pretty(cfg))
  }
}
