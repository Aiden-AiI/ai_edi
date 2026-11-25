import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Choice, Feedback, Loading } from "@/components/common/Controls"
import { useRemote } from "@/hooks/useRemote"
import { partnersApi } from "@/services/edi"
import { workflowsApi, workflowDesignApi } from "@/services/workflows"
import type { WorkflowDefinition } from "@/services/workflows"
import { WorkflowEditor } from "./WorkflowEditor"
import { GenericWorkflowDesigner } from "./GenericWorkflowDesigner"
import { PageHeader } from "@/components/layout/PageHeader"

function Workspace({
  partner,
  code,
  definition,
  refresh,
  onDirtyChange,
}: {
  partner: string
  code: string
  definition?: WorkflowDefinition
  refresh: () => void
  onDirtyChange: (dirty: boolean) => void
}) {
  const design = useRemote(partner + ":" + code, () =>
    workflowDesignApi.get(partner, code)
  )
  if (design.loading) return <Loading />
  if (design.error) return <Feedback error={design.error} />
  return (
    <WorkflowEditor
      key={partner + ":" + code}
      partner={partner}
      code={code}
      definition={definition}
      seed={design.data || null}
      refresh={refresh}
      onDirtyChange={onDirtyChange}
    />
  )
}
export function WorkflowPage({
  partner,
  initialWorkflow = "850",
}: {
  partner: string
  initialWorkflow?: string
}) {
  const list = useRemote("workflow-partners", partnersApi.list)
  const catalog = useRemote(partner, () =>
    partner ? workflowsApi.list(partner) : Promise.resolve([])
  )
  const [dirty, setDirty] = useState(false)
  const [creating, setCreating] = useState(false)
  const [newCode, setNewCode] = useState("")
  const [error, setError] = useState("")
  const navigate = (code: string, partnerCode = partner) => {
    if (dirty && !window.confirm("工作流有未保存修改，放弃修改并切换？")) return
    setDirty(false)
    location.hash =
      "/flows?" +
      new URLSearchParams({ partner: partnerCode, workflow: code }).toString()
  }
  const options: [string, string][] = (catalog.data || []).map((entry) => [
    entry.code,
    entry.name + (entry.installed ? "" : " · 未发布"),
  ])
  if (!options.some(([code]) => code === initialWorkflow))
    options.push([initialWorkflow, initialWorkflow + " · 新草稿"])
  const definition = catalog.data?.find(
    (entry) => entry.code === initialWorkflow
  )
  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="ORCHESTRATION · VISUAL WORKFLOWS"
        title="工作流"
        description="按交易伙伴可视化编排 850 / 855 / 856 / 846 协议端口与字段映射节点，并安全发布配置。"
      />
      <section className="surface space-y-4">
      <div className="toolbar">
        <Choice
          label="绑定交易伙伴"
          value={partner}
          options={[
            ["", "请选择交易伙伴"],
            ...(list.data || []).map(
              (p) =>
                [p.partnerCode, p.partnerName + " · " + p.partnerCode] as [
                  string,
                  string,
                ]
            ),
          ]}
          onChange={(value) => navigate(initialWorkflow, value)}
        />
        <Choice
          label="工作流类型"
          value={initialWorkflow}
          options={options}
          onChange={(value) => navigate(value)}
        />
        <Button
          variant="outline"
          disabled={!partner}
          onClick={() => setCreating(!creating)}
        >
          新建工作流
        </Button>
        <Button
          variant="outline"
          disabled={!partner}
          onClick={() => navigate("generic-invoice")}
        >
          通用工作流测试
        </Button>
        <Button variant="outline" onClick={catalog.refresh}>
          刷新工作流状态
        </Button>
      </div>
      <Feedback error={list.error || catalog.error || error} />
      {creating && (
        <form
          className="toolbar rounded border p-4"
          onSubmit={(e) => {
            e.preventDefault()
            if (!/^[A-Za-z0-9_-]{1,32}$/.test(newCode)) {
              setError("工作流编号须为1至32位字母、数字、下划线或短横线")
              return
            }
            if (catalog.data?.some((entry) => entry.code === newCode)) {
              setError("该编号已存在，请直接选择对应工作流")
              return
            }
            setError("")
            setCreating(false)
            navigate(newCode)
          }}
        >
          <label className="space-y-1">
            <span>工作流编号 / 单据类型</span>
            <Input
              value={newCode}
              maxLength={32}
              onChange={(e) => setNewCode(e.target.value)}
              placeholder="例如810（发票）、846（库存）"
            />
          </label>
          <Button type="submit">创建草稿画布</Button>
          <Button
            type="button"
            variant="ghost"
            onClick={() => setCreating(false)}
          >
            取消
          </Button>
        </form>
      )}
      {!partner ? (
        <p className="empty">选择伙伴查看或组装工作流。</p>
      ) : initialWorkflow.startsWith("generic-") ? (
        <GenericWorkflowDesigner
          key={partner + ":" + initialWorkflow}
          partner={partner}
          code={initialWorkflow}
        />
      ) : catalog.loading && !catalog.data ? (
        <Loading />
      ) : (
        <Workspace
          key={partner + ":" + initialWorkflow}
          partner={partner}
          code={initialWorkflow}
          definition={definition}
          refresh={catalog.refresh}
          onDirtyChange={setDirty}
        />
      )}
      </section>
    </div>
  )
}
