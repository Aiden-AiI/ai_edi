import { useEffect, useState } from "react"
import {
  ReactFlow,
  Background,
  Controls,
  MarkerType,
  Handle,
  Position,
  applyNodeChanges,
  type Node,
  type NodeChange,
  type Connection,
} from "@xyflow/react"
import "@xyflow/react/dist/style.css"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Choice, Feedback } from "@/components/common/Controls"
import { EdiStatusBadge } from "@/components/edi/EdiStatusBadge"
import { useAction } from "@/hooks/useRemote"
import { ordersApi } from "@/services/edi"
import { workflowsApi, workflowDesignApi } from "@/services/workflows"
import type {
  WorkflowDefinition,
  WorkflowGraph,
  WorkflowDesign,
} from "@/services/workflows"
import { WorkflowNodeConfigurationDialog } from "./WorkflowNodeConfiguration"

const ports = [
  ["WEBHOOK", "Webhook", "接收内部系统JSON或库存CSV文件"],
  ["CSV", "CSV", "流式转换CSV文件为XML"],
  ["REST", "REST", "向内部 HTTP 接口推送数据"],
  ["X12", "X12", "共用交换头、控制号、信封及997回执配置"],
  ["AS2", "AS2", "加密签名收发及 MDN 验证"],
  ["MAP", "MAP", "配置字段与业务模型映射"],
]
const templates: Record<string, [string, string][]> = {
  "846": [
    ["WEBHOOK", "接收库存CSV"],
    ["CSV", "CSV转XML"],
    ["MAP", "846库存业务映射"],
    ["X12", "生成完整846与997"],
    ["AS2", "发送合作伙伴"],
  ],
  "850": [
    ["AS2", "接收报文"],
    ["X12", "解析 X12"],
    ["MAP", "订单映射"],
    ["REST", "推送内部系统"],
  ],
  "856": [
    ["WEBHOOK", "接收ASN发货通知"],
    ["MAP", "856包裹与商品映射"],
    ["X12", "生成856与997"],
    ["AS2", "回传合作伙伴"],
  ],
  "855": [
    ["WEBHOOK", "接收订单确认"],
    ["MAP", "855业务映射"],
    ["X12", "X12信封与997"],
    ["AS2", "回传合作伙伴"],
  ],
}
function template(code: string, name?: string): WorkflowGraph {
  const stages = templates[code] || []
  return {
    name:
      name ||
      (code === "850"
        ? "850 订单接收"
        : code === "855"
          ? "855 订单确认"
          : code === "856"
            ? "856 发货通知"
            : code + " 工作流"),
    documentType: code,
    schemaVersion: 2,
    nodes: stages.map(([port, label], i) => ({
      id: port,
      port,
      label,
      x: i * 245,
      y: 60,
      direction:
        port === "X12" ? (code === "850" ? "DECODE" : "ENCODE") : undefined,
    })),
    edges: stages
      .slice(1)
      .map(([port], i) => ({ source: stages[i][0], target: port })),
  }
}
function PortNode({
  data,
}: {
  data: {
    port: string
    label: string
    selected: boolean
    editing: boolean
    choose: () => void
  }
}) {
  return (
    <>
      <Handle
        type="target"
        position={Position.Left}
        isConnectable={data.editing}
      />
      <button
        className={"flow-stage " + (data.selected ? "selected" : "")}
        onClick={data.choose}
        aria-label={data.port + " · " + data.label}
        aria-pressed={data.selected}
      >
        <small>{data.port}</small>
        <strong>{data.label}</strong>
      </button>
      <Handle
        type="source"
        position={Position.Right}
        isConnectable={data.editing}
      />
    </>
  )
}
const nodeTypes = { port: PortNode }
export function WorkflowEditor({
  partner,
  code,
  definition,
  seed,
  refresh,
  onDirtyChange,
}: {
  partner: string
  code: string
  definition?: WorkflowDefinition
  seed: WorkflowDesign | null
  refresh: () => void
  onDirtyChange: (dirty: boolean) => void
}) {
  const initial = seed?.draft || template(code, definition?.name)
  const [graph, setGraph] = useState(initial)
  const [saved, setSaved] = useState(initial)
  const [published, setPublished] = useState(
    seed?.published ||
      (definition?.installed ? template(code, definition.name) : null)
  )
  const [revision, setRevision] = useState(seed?.revision || 0)
  const [editing, setEditing] = useState(!definition?.installed)
  const [selected, setSelected] = useState(initial.nodes[0]?.id || "")
  const [configNode, setConfigNode] = useState<string | null>(null)
  const [configNodeId, setConfigNodeId] = useState("WEBHOOK")
  const [selectedEdge, setSelectedEdge] = useState("")
  const [from, setFrom] = useState("")
  const [to, setTo] = useState("")
  const [validation, setValidation] = useState<{
    executable: boolean
    detail: string
  } | null>(null)
  const action = useAction()
  const dirty = JSON.stringify(graph) !== JSON.stringify(saved)
  useEffect(() => {
    onDirtyChange(dirty)
    const warn = (event: BeforeUnloadEvent) => {
      if (dirty) {
        event.preventDefault()
        event.returnValue = ""
      }
    }
    window.addEventListener("beforeunload", warn)
    return () => window.removeEventListener("beforeunload", warn)
  }, [dirty, onDirtyChange])
  const shown = editing ? graph : published || saved
  const selectedNode = shown.nodes.find((n) => n.id === selected)
  const change = (next: WorkflowGraph) => {
    setGraph(next)
    setValidation(null)
  }
  const nodes: Node[] = shown.nodes.map((n) => ({
    id: n.id,
    type: "port",
    position: { x: n.x, y: n.y },
    data: {
      port: n.port,
      label: n.label,
      selected: n.id === selected,
      editing,
      choose: () => {
        setSelected(n.id)
        if (!editing && definition?.installed) {
          setConfigNodeId(n.id)
          setConfigNode(n.port)
        }
      },
    },
    style: { width: 205, height: 74 },
    initialWidth: 205,
    initialHeight: 74,
  }))
  const edges = shown.edges.map((e) => ({
    id: e.source + ":" + e.target,
    selected: selectedEdge === e.source + ":" + e.target,
    ...e,
    markerEnd: { type: MarkerType.ArrowClosed },
  }))
  const connect = (connection: Connection) => {
    if (
      !editing ||
      action.busy ||
      !connection.source ||
      !connection.target ||
      connection.source === connection.target ||
      graph.edges.some(
        (e) => e.source === connection.source && e.target === connection.target
      )
    )
      return
    change({
      ...graph,
      edges: [
        ...graph.edges,
        { source: connection.source, target: connection.target },
      ],
    })
  }
  const onNodesChange = (changes: NodeChange[]) => {
    if (
      !editing ||
      action.busy ||
      !changes.some(
        (change) => change.type === "position" || change.type === "remove"
      )
    )
      return
    const updated = applyNodeChanges(changes, nodes)
    const next = {
      ...graph,
      nodes: graph.nodes
        .filter((n) => updated.some((u) => u.id === n.id))
        .map((n) => {
          const u = updated.find((u) => u.id === n.id)!
          return { ...n, x: u.position.x, y: u.position.y }
        }),
      edges: graph.edges.filter(
        (e) =>
          updated.some((n) => n.id === e.source) &&
          updated.some((n) => n.id === e.target)
      ),
    }
    if (JSON.stringify(next) !== JSON.stringify(graph)) change(next)
  }
  const save = async () => {
    const result = await workflowDesignApi.save(partner, code, revision, graph)
    setSaved(result.draft)
    setRevision(result.revision)
    refresh()
    return result
  }
  const portConfigAvailable =
    (definition?.installed &&
      published?.nodes.some((n) => n.port === selectedNode?.port)) ||
    (code === "810" &&
      graph.documentType === "810" &&
      !published &&
      revision > 0 &&
      !dirty &&
      selectedNode?.port === "MAP" &&
      saved.nodes.filter((n) => n.port === "MAP").length === 1 &&
      saved.nodes.some((n) => n.id === selectedNode.id && n.port === "MAP"))
  return (
    <section className="space-y-4">
      <div className="section-head">
        <div>
          <h2>{shown.name}工作流</h2>
          <p className="muted">
            {editing
              ? "拖动节点调整位置，从节点两侧的圆点连接端口；也可在右侧添加连线。"
              : "当前运行链路 · 点击端口配置，或编辑组装工作流。"}
          </p>
        </div>
        <a
          href={
            "#/" +
              (code === "846"
                ? "inventory"
                : code === "855"
                  ? "confirmations"
                  : code === "856"
                    ? "shipments"
                    : code === "810"
                      ? "invoices"
                      : "order-sync") +
              "?partner=" +
              encodeURIComponent(partner)
          }
        >
          {code === "846"
            ? "查看库存同步 →"
            : code === "855"
              ? "查看订单确认 →"
              : code === "856"
                ? "查看856发货记录 →"
                : code === "810"
                  ? "查看810发票记录 →"
                  : "查看订单 →"}
        </a>
      </div>
      <Feedback error={action.error} notice={action.notice} />
      <div className="workflow-command-bar">
        <div className="workflow-state-summary">
          {definition?.installed ? (
            <EdiStatusBadge
              status={definition.enabled ? "ENABLED" : "DISABLED"}
            />
          ) : (
            <span className="workflow-draft-state">尚未投入运行</span>
          )}
          <dl className="workflow-revisions" aria-label="工作流版本">
            {definition?.installed && (
              <div>
                <dt>运行版本</dt>
                <dd>{definition.revision}</dd>
              </div>
            )}
            {editing && (
              <div>
                <dt>草稿版本</dt>
                <dd>{revision > 0 ? revision : "新建"}</dd>
              </div>
            )}
          </dl>
          {dirty && <span className="workflow-unsaved">有未保存修改</span>}
        </div>
        <div className="workflow-command-actions">
          {definition?.installed && (
            <Button
              variant="outline"
              disabled={action.busy}
              onClick={() =>
                void action.run(async () => {
                  if (code === "855")
                    await workflowsApi.update855(
                      partner,
                      !definition.enabled,
                      definition.revision
                    )
                  else if (code === "846")
                    await workflowsApi.update846(
                      partner,
                      !definition.enabled,
                      definition.revision
                    )
                  else if (code === "856")
                    await workflowsApi.update856(
                      partner,
                      !definition.enabled,
                      definition.revision
                    )
                  else if (code === "810")
                    await workflowsApi.update810(
                      partner,
                      !definition.enabled,
                      definition.revision
                    )
                  else
                    await ordersApi.saveWorkflow(
                      partner,
                      !definition.enabled,
                      definition.revision
                    )
                  refresh()
                }, "工作流状态已更新")
              }
            >
              {definition.enabled ? "暂停工作流" : "启用工作流"}
            </Button>
          )}
          {!editing ? (
            <Button onClick={() => setEditing(true)}>编辑工作流</Button>
          ) : (
            <>
              <Button
                variant="outline"
                disabled={action.busy}
                onClick={() =>
                  void action.run(save, "草稿已保存，运行链路保持原版本")
                }
              >
                保存草稿
              </Button>
              <Button
                variant="outline"
                disabled={action.busy}
                onClick={() =>
                  void action.run(async () => {
                    setValidation(
                      await workflowDesignApi.validate(partner, code, graph)
                    )
                  }, "链路校验完成")
                }
              >
                校验链路
              </Button>
              <Button
                disabled={action.busy || !validation?.executable}
                onClick={() =>
                  void action.run(async () => {
                    const current = await save()
                    const result = await workflowDesignApi.publish(
                      partner,
                      code,
                      current.revision
                    )
                    setSaved(result.draft)
                    setGraph(result.draft)
                    setPublished(result.published)
                    setRevision(result.revision)
                    setEditing(false)
                    refresh()
                  }, "工作流已发布，端口接收及自动发送仍由端口配置控制")
                }
              >
                发布工作流
              </Button>
              {published && (
                <Button
                  variant="ghost"
                  disabled={action.busy}
                  onClick={() => {
                    if (
                      !dirty ||
                      window.confirm("放弃未保存的修改，返回运行链路？")
                    ) {
                      setGraph(saved)
                      setEditing(false)
                      setValidation(null)
                    }
                  }}
                >
                  返回运行链路
                </Button>
              )}
            </>
          )}
        </div>
      </div>
      {validation && (
        <p
          role="status"
          className={
            validation.executable
              ? "text-sm text-emerald-700"
              : "text-sm text-amber-700"
          }
        >
          {validation.detail}
        </p>
      )}
      {editing && (
        <div className="space-y-3 rounded border p-3">
          <div className="grid gap-3 sm:grid-cols-2">
            <label className="space-y-1">
              <span>工作流名称</span>
              <Input
                value={graph.name}
                maxLength={80}
                disabled={action.busy}
                onChange={(e) => change({ ...graph, name: e.target.value })}
              />
            </label>
            <label className="space-y-1">
              <span>单据类型</span>
              <Input
                value={graph.documentType}
                maxLength={32}
                disabled={action.busy || ["850", "855", "856", "810"].includes(code)}
                onChange={(e) =>
                  change({ ...graph, documentType: e.target.value })
                }
              />
            </label>
          </div>
          <div className="toolbar">
            <span className="font-medium">端口库</span>
            {ports.map(([port, label, help]) => (
              <Button
                key={port}
                variant="outline"
                disabled={action.busy || graph.nodes.length >= 32}
                title={help}
                onClick={() => {
                  const id = port + "_" + crypto.randomUUID().slice(0, 8)
                  change({
                    ...graph,
                    nodes: [
                      ...graph.nodes,
                      { id, port, label, x: graph.nodes.length * 70, y: 200 },
                    ],
                  })
                  setSelected(id)
                }}
              >
                添加 {label}
              </Button>
            ))}
          </div>
          <div className="toolbar">
            <Button
              variant="ghost"
              disabled={action.busy || !templates[code]}
              onClick={() => {
                if (!dirty || window.confirm("使用模板替换当前画布？")) {
                  change(template(code, graph.name))
                  setSelected(templates[code]?.[0]?.[0] || "")
                }
              }}
            >
              载入{code}模板
            </Button>
            <Button
              variant="ghost"
              disabled={action.busy}
              onClick={() => {
                if (
                  !graph.nodes.length ||
                  window.confirm("清空当前草稿画布？运行版本保持不变。")
                ) {
                  change({ ...graph, nodes: [], edges: [] })
                  setSelected("")
                }
              }}
            >
              清空画布
            </Button>
          </div>
        </div>
      )}
      <div className="grid gap-4 xl:grid-cols-[minmax(0,1fr)_300px]">
        <div className="flow-canvas min-w-0" style={{ height: 440 }}>
          <ReactFlow
            nodes={nodes}
            edges={edges}
            nodeTypes={nodeTypes}
            fitView
            nodesDraggable={editing && !action.busy}
            nodesConnectable={editing && !action.busy}
            onNodesChange={onNodesChange}
            onConnect={connect}
            onEdgesChange={(changes) => {
              if (!editing || action.busy) return
              for (const change of changes)
                if (change.type === "select")
                  setSelectedEdge(change.selected ? change.id : "")
              const removed = changes
                .filter((change) => change.type === "remove")
                .map((change) => change.id)
              if (removed.length)
                change({
                  ...graph,
                  edges: graph.edges.filter(
                    (edge) => !removed.includes(edge.source + ":" + edge.target)
                  ),
                })
            }}
            onEdgesDelete={(removed) => {
              if (editing && !action.busy)
                change({
                  ...graph,
                  edges: graph.edges.filter(
                    (e) =>
                      !removed.some(
                        (r) => r.source === e.source && r.target === e.target
                      )
                  ),
                })
            }}
            onNodeClick={(_, n) => {
              setSelected(n.id)
              if (!editing && definition?.installed) {
                setConfigNodeId(n.id)
                setConfigNode(
                  shown.nodes.find((node) => node.id === n.id)?.port || null
                )
              }
            }}
            deleteKeyCode={editing ? "Backspace" : null}
            proOptions={{ hideAttribution: true }}
            minZoom={0.25}
            maxZoom={1.5}
            ariaLabelConfig={{
              "controls.ariaLabel": "画布视图控制",
              "controls.zoomIn.ariaLabel": "放大画布",
              "controls.zoomOut.ariaLabel": "缩小画布",
              "controls.fitView.ariaLabel": "适应画布",
              "controls.interactive.ariaLabel": "切换画布交互",
            }}
          >
            <Background gap={20} size={1} />
            <Controls
              showInteractive={false}
              orientation="horizontal"
              aria-label="画布视图控制"
            />
          </ReactFlow>
        </div>
        <aside
          className="space-y-3 rounded border p-4"
          aria-label="节点与连线配置"
        >
          <h3 className="font-medium">
            {selectedNode ? selectedNode.port + " · 节点配置" : "选择节点"}
          </h3>
          {selectedNode && (
            <>
              {selectedNode.port === "X12" && (
                <label className="block space-y-1">
                  <span>X12转换方向</span>
                  <select
                    aria-label="X12转换方向"
                    className="h-9 w-full rounded border px-2"
                    disabled={!editing}
                    value={
                      selectedNode.direction ||
                      (code === "850" ? "DECODE" : "ENCODE")
                    }
                    onChange={(e) =>
                      change({
                        ...graph,
                        nodes: graph.nodes.map((n) =>
                          n.id === selectedNode.id
                            ? {
                                ...n,
                                direction: e.target.value as
                                  "DECODE" | "ENCODE",
                              }
                            : n
                        ),
                      })
                    }
                  >
                    <option value="DECODE">X12 → XML 段模型（接收解析）</option>
                    <option value="ENCODE">
                      XML/JSON 段模型 → X12（发送生成）
                    </option>
                  </select>
                </label>
              )}

              {editing ? (
                <label className="block space-y-1">
                  <span>节点名称</span>
                  <Input
                    value={selectedNode.label}
                    maxLength={80}
                    disabled={action.busy}
                    onChange={(e) =>
                      change({
                        ...graph,
                        nodes: graph.nodes.map((n) =>
                          n.id === selected
                            ? { ...n, label: e.target.value }
                            : n
                        ),
                      })
                    }
                  />
                </label>
              ) : (
                <p>{selectedNode.label}</p>
              )}
              <p className="muted">
                {ports.find(([port]) => port === selectedNode.port)?.[2]}
              </p>
              <Button
                variant="outline"
                disabled={!portConfigAvailable || action.busy}
                onClick={() => {
                  setConfigNodeId(selectedNode.id)
                  setConfigNode(selectedNode.port)
                }}
              >
                配置
                {selectedNode.port === "WEBHOOK"
                  ? "Webhook"
                  : selectedNode.port}
                端口
              </Button>
              <p className="muted">
                {code === "810"
                  ? "先保存包含一个MAP端口的810草稿，即可编辑映射并预览转换；草稿映射不会启用发布或发送。来源支持JSON/XML，X12报文需先解析为段模型。"
                  : "AS2/X12通信配置按伙伴共用，MAP业务规则按单据类型管理。只有运行链路中的端口可配置。"}
              </p>
              {editing && (
                <Button
                  variant="outline"
                  disabled={action.busy}
                  onClick={() => {
                    change({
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
              )}
            </>
          )}
          {editing && (
            <div className="space-y-3 border-t pt-3">
              <h3 className="font-medium">连线</h3>
              <Choice
                label="起点"
                value={from}
                options={[
                  ["", "选择起点"],
                  ...graph.nodes.map(
                    (n) => [n.id, n.label] as [string, string]
                  ),
                ]}
                onChange={setFrom}
              />
              <Choice
                label="终点"
                value={to}
                options={[
                  ["", "选择终点"],
                  ...graph.nodes.map(
                    (n) => [n.id, n.label] as [string, string]
                  ),
                ]}
                onChange={setTo}
              />
              <Button
                variant="outline"
                disabled={action.busy || !from || !to || from === to}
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
              {graph.edges.map((edge) => (
                <div
                  key={edge.source + ":" + edge.target}
                  className="flex items-center justify-between gap-2 text-xs"
                >
                  <span>
                    {graph.nodes.find((n) => n.id === edge.source)?.label} →{" "}
                    {graph.nodes.find((n) => n.id === edge.target)?.label}
                  </span>
                  <Button
                    size="sm"
                    variant="ghost"
                    disabled={action.busy}
                    aria-label={"移除连线 " + edge.source + " " + edge.target}
                    onClick={() =>
                      change({
                        ...graph,
                        edges: graph.edges.filter((e) => e !== edge),
                      })
                    }
                  >
                    移除
                  </Button>
                </div>
              ))}
            </div>
          )}
        </aside>
      </div>
      <p className="muted">
        发布前校验连线和单据执行器。当前支持850订单接收、855订单确认、856发货通知、810发票和846库存同步；其他流程可组装保存，需接入对应单据执行器后发布。保存草稿不会改变运行链路或触发业务发送。
      </p>
      <WorkflowNodeConfigurationDialog
        code={partner}
        workflow={code}
        node={configNode}
        nodeId={configNodeId}
        onClose={() => setConfigNode(null)}
        onSaved={refresh}
      />
    </section>
  )
}
