import { useState, type ReactNode } from "react"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@workspace/ui/components/dialog"
import {
  Tabs,
  TabsList,
  TabsTrigger,
  TabsContent,
} from "@workspace/ui/components/tabs"
import { Feedback } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { workflowsApi } from "@/services/workflows"
import { As2Panel } from "./As2Panel"
import { X12Panel } from "./X12Panel"
import { PartnerGuideTab } from "./PartnerGuideTab"
const labels: Record<string, string> = {
  AS2: "AS2 通信联调",
  X12: "X12 端口配置",
}
/** Partner-level configuration contains communication settings shared by its workflows. */
export function PartnerConfigurationTabs({
  code,
  initialNode = "profile",
  profile,
  onSaved,
}: {
  code: string
  initialNode?: string
  profile: ReactNode
  onSaved: () => void
}) {
  const [tab, setTab] = useState(initialNode)
  const flow = useRemote("partner-nodes:" + code, () => workflowsApi.list(code))
  const nodes = [
    ...new Set(
      (flow.data || [])
        .filter((entry) => entry.installed)
        .flatMap((entry) => entry.nodes)
    ),
  ].filter((node) => labels[node])
  const activeTab =
    tab === "profile" || tab === "guide" || nodes.includes(tab)
      ? tab
      : "profile"
  return (
    <Tabs value={activeTab} onValueChange={(value) => setTab(String(value))}>
      <TabsList className="mb-5 flex h-auto max-w-full flex-wrap gap-1">
        <TabsTrigger value="profile">伙伴档案</TabsTrigger>
        {nodes.map((node) => (
          <TabsTrigger key={node} value={node}>
            {labels[node]}
          </TabsTrigger>
        ))}
        <TabsTrigger value="guide">实施指南</TabsTrigger>
      </TabsList>
      <Feedback
        error={flow.error}
        notice={flow.loading ? "加载通信端口…" : undefined}
      />
      <TabsContent value="profile">{profile}</TabsContent>
      {nodes.includes("AS2") && (
        <TabsContent value="AS2">
          <As2Panel code={code} onSaved={onSaved} />
        </TabsContent>
      )}
      {nodes.includes("X12") && (
        <TabsContent value="X12">
          <X12Panel code={code} onSaved={onSaved} />
        </TabsContent>
      )}
      <TabsContent value="guide">
        {activeTab === "guide" && <PartnerGuideTab code={code} />}
      </TabsContent>
      <p className="mt-4 text-xs text-muted-foreground">
        AS2、X12配置供当前伙伴的工作流共用。MAP映射、Webhook及REST配置请进入对应工作流节点。
      </p>
    </Tabs>
  )
}
export function PartnerConfigurationDialog({
  code,
  name,
  node,
  profile,
  onClose,
  onSaved,
}: {
  code: string
  name?: string
  node: string | null
  profile: ReactNode
  onClose: () => void
  onSaved: () => void
}) {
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
          <DialogTitle>交易伙伴配置 · {name || code}</DialogTitle>
          <DialogDescription>{code}</DialogDescription>
        </DialogHeader>
        <div className="min-h-0 overflow-y-auto px-6 py-5">
          {node && (
            <PartnerConfigurationTabs
              key={code + node}
              code={code}
              initialNode={node}
              profile={profile}
              onSaved={onSaved}
            />
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}
