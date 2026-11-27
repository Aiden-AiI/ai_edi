import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@workspace/ui/components/dialog"
import { Feedback } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { mappingApi } from "@/services/mapping"
import { ordersApi } from "@/services/edi"
import { workflowsApi } from "@/services/workflows"
import { As2Panel } from "../Partners/As2Panel"
import { X12Panel } from "../Partners/X12Panel"
import { WorkflowPortLogs } from "./WorkflowPortLogs"
import {
  Tabs,
  TabsList,
  TabsTrigger,
  TabsContent,
} from "@workspace/ui/components/tabs"
import { WebhookPortPanel } from "./WebhookPortPanel"
import { HttpNodePanel } from "./HttpNodePanel"
import { InventoryMappingPanel } from "./InventoryMappingPanel"
import { MappingPanel } from "./MappingPanel"

function WorkflowPort({
  code,
  workflow,
  node,
  nodeId,
  onSaved,
}: {
  code: string
  workflow: string
  node: string
  nodeId: string
  onSaved: () => void
}) {
  const binding = useRemote(code + workflow + node, () =>
    workflowsApi.list(code)
  )
  const installed = binding.data?.some(
    (entry) =>
      entry.code === workflow && entry.installed && entry.nodes.includes(node)
  )
  const config = useRemote(
    "workflow-port:" + code + workflow + node + installed,
    async () => {
      if (!installed && !(workflow === "810" && node === "MAP")) return null
      if (node === "MAP" && workflow !== "846")
        return {
          kind: "MAP" as const,
          value: await mappingApi.get(code, workflow),
        }
      if (node === "REST" && workflow === "850")
        return { kind: "REST" as const, value: await ordersApi.httpNode(code) }
      return null
    }
  )
  if (binding.error) return <Feedback error={binding.error} />
  if (binding.loading) return <Feedback notice="加载工作流端口…" />
  if (!installed && !(workflow === "810" && node === "MAP"))
    return (
      <Feedback error="该工作流尚未使用此端口，请先发布包含该端口的工作流。" />
    )
  if (node === "WEBHOOK" && ["855", "856", "846", "810"].includes(workflow))
    return (
      <WebhookPortPanel
        partner={code}
        workflow={workflow}
        node={nodeId}
        onSaved={onSaved}
      />
    )
  if (workflow === "846" && ["MAP", "CSV"].includes(node))
    return (
      <InventoryMappingPanel partner={code} port={node} onSaved={onSaved} />
    )
  if (config.data?.kind === "MAP")
    return (
      <MappingPanel
        key={config.data.value.revision}
        partner={code}
        workflow={workflow}
        initial={config.data.value}
        onSaved={() => {
          config.refresh()
          onSaved()
        }}
      />
    )
  if (config.data?.kind === "REST")
    return (
      <HttpNodePanel
        partner={code}
        config={config.data.value}
        onSaved={() => {
          config.refresh()
          onSaved()
        }}
      />
    )
  return (
    <Feedback
      error={config.error}
      notice={
        config.loading ? "加载端口配置…" : "此工作流的端口执行器尚未开放配置。"
      }
    />
  )
}

/** Communication settings belong to the partner; mappings and business endpoints belong to a workflow. */
export function WorkflowNodeConfigurationDialog({
  code,
  workflow,
  node,
  nodeId,
  onClose,
  onSaved,
}: {
  code: string
  workflow: string
  node: string | null
  nodeId?: string
  onClose: () => void
  onSaved: () => void
}) {
  const currentNodeId = nodeId || node || ""
  return (
    <Dialog
      open={node !== null}
      onOpenChange={(open) => {
        if (!open) onClose()
      }}
    >
      <DialogContent
        style={{ maxWidth: "min(1440px, calc(100vw - 48px))" }}
        className="flex max-h-[90dvh] flex-col gap-0 rounded-md p-0 text-sm"
      >
        <DialogHeader className="shrink-0 border-b px-6 py-4">
          <DialogTitle>
            {workflow}工作流 · {node}端口
          </DialogTitle>
          <DialogDescription>
            绑定伙伴：{code} ·{" "}
            {node === "AS2" || node === "X12"
              ? "通信配置供伙伴共用；输入输出按工作流查看"
              : "配置及输入输出按当前工作流管理"}
          </DialogDescription>
        </DialogHeader>
        <div className="min-h-0 overflow-y-auto px-6 py-5">
          {node && (
            <Tabs key={code + workflow + currentNodeId} defaultValue="config">
              <TabsList className="mb-4">
                <TabsTrigger value="config">配置</TabsTrigger>
                <TabsTrigger value="input">输入</TabsTrigger>
                <TabsTrigger value="output">输出</TabsTrigger>
              </TabsList>
              <TabsContent value="config">
                {node === "AS2" ? (
                  <As2Panel code={code} onSaved={onSaved} />
                ) : node === "X12" ? (
                  <X12Panel code={code} onSaved={onSaved} />
                ) : (
                  <WorkflowPort
                    code={code}
                    workflow={workflow}
                    node={node}
                    nodeId={currentNodeId}
                    onSaved={onSaved}
                  />
                )}
              </TabsContent>
              <TabsContent value="input">
                <WorkflowPortLogs
                  partner={code}
                  workflow={workflow}
                  node={currentNodeId}
                  port={node}
                  side="INPUT"
                />
              </TabsContent>
              <TabsContent value="output">
                <WorkflowPortLogs
                  partner={code}
                  workflow={workflow}
                  node={currentNodeId}
                  port={node}
                  side="OUTPUT"
                />
              </TabsContent>
            </Tabs>
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}
