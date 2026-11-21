import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Choice, Feedback, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import {
  agentApi,
  type AgentArchiveBatch,
  type AgentArchiveCheckPage,
  type AgentArchiveKind,
} from "@/services/ai"

const kinds: [AgentArchiveKind, string][] = [
  ["AGENT_TASK_EVENT", "任务事件"],
  ["AGENT_STEP", "任务步骤"],
  ["AGENT_ATTEMPT", "执行尝试"],
  ["AGENT_EVIDENCE", "工具证据"],
  ["AI_MODEL_USAGE", "模型用量"],
]
const nameOf = (kind: AgentArchiveKind) =>
  kinds.find(([key]) => key === kind)?.[1] ?? kind

export function AgentArchivePanel() {
  const policy = useRemote("agent-archive-policy", agentApi.archivePolicy)
  const usage = useRemote("agent-archive-usage", agentApi.archiveUsage)
  const runs = useRemote("agent-archive-runs", agentApi.archiveRuns)
  const action = useAction()
  const [kind, setKind] = useState<AgentArchiveKind>("AGENT_TASK_EVENT")
  const [cursor, setCursor] = useState("")
  const [preview, setPreview] = useState<AgentArchiveBatch>()
  const [confirmed, setConfirmed] = useState(false)
  const [check, setCheck] = useState<AgentArchiveCheckPage>()
  const checkBatch = (batchId: string, nextCursor = "") =>
    void action.run(async () => {
      setCheck(await agentApi.archiveVerify(batchId, nextCursor))
    }, "批次核验已完成")

  const previewAt = (nextCursor: string) =>
    void action.run(async () => {
      const result = await agentApi.archivePreview(kind, nextCursor)
      setCursor(nextCursor)
      setPreview(result)
      setConfirmed(false)
    }, "候选记录已更新")

  return (
    <section
      className="surface ai-config-panel space-y-4"
      aria-label="Agent 历史归档"
    >
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h2 className="font-semibold">Agent 历史归档</h2>
          <p className="mt-1 text-xs text-muted-foreground">
            旧记录迁入冷表，历史任务的事件、步骤、尝试、证据和用量仍可回读。每批最多 50 条；可按批核验内容指纹。
          </p>
        </div>
        <Button
          variant="outline"
          disabled={action.busy}
          onClick={() => {
            policy.refresh()
            usage.refresh()
            runs.refresh()
          }}
        >
          刷新统计
        </Button>
      </div>
      <Feedback
        error={policy.error || usage.error || runs.error || action.error}
        notice={action.notice}
      />
      {policy.loading || usage.loading || runs.loading ? <Loading /> : null}
      {policy.data && (
        <p className="text-xs text-muted-foreground">
          {policy.data.enabled
            ? "自动归档已启用"
            : "归档未启用；可预览，执行需由部署配置开启"}{" "}
          · 事件/步骤/尝试 {policy.data.eventDays} 天 · 证据 {policy.data.evidenceDays} 天
          · 用量 {policy.data.usageDays} 天
        </p>
      )}
      {usage.data && (
        <div className="overflow-x-auto rounded border">
          <table className="w-full min-w-[540px] text-left text-sm">
            <thead className="bg-muted/50 text-muted-foreground">
              <tr>
                <th className="px-3 py-2 font-medium">记录类型</th>
                <th className="px-3 py-2 font-medium">在线记录</th>
                <th className="px-3 py-2 font-medium">归档记录</th>
                <th className="px-3 py-2 font-medium">在线字符</th>
                <th className="px-3 py-2 font-medium">归档字符</th>
              </tr>
            </thead>
            <tbody>
              {usage.data.map((row) => (
                <tr key={row.kind} className="border-t">
                  <th className="px-3 py-2 font-medium">{nameOf(row.kind)}</th>
                  <td className="px-3 py-2 tabular-nums">
                    {row.activeRecords.toLocaleString()}
                  </td>
                  <td className="px-3 py-2 tabular-nums">
                    {row.archivedRecords.toLocaleString()}
                  </td>
                  <td className="px-3 py-2 tabular-nums">
                    {row.activeCharacters.toLocaleString()}
                  </td>
                  <td className="px-3 py-2 tabular-nums">
                    {row.archivedCharacters.toLocaleString()}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      <div className="flex flex-wrap items-end gap-3">
        <div className="w-52">
          <Choice
            label="归档类型"
            value={kind}
            options={kinds}
            onChange={(value) => {
              setKind(value as AgentArchiveKind)
              setCursor("")
              setPreview(undefined)
              setConfirmed(false)
            }}
          />
        </div>
        <Button
          variant="outline"
          disabled={action.busy}
          onClick={() => previewAt("")}
        >
          预览首批
        </Button>
        {preview?.hasMore && (
          <Button
            variant="outline"
            disabled={action.busy}
            onClick={() => previewAt(preview.nextCursor)}
          >
            预览下一批
          </Button>
        )}
      </div>
      {preview && (
        <div className="space-y-2 rounded border p-3 text-sm">
          <p>
            本批扫描 {preview.scanned} 条，符合条件 {preview.eligible}{" "}
            条，受保护 {preview.protectedRecords} 条。
            {preview.hasMore ? "还有后续批次。" : "已到当前末页。"}
          </p>
          <details className="text-xs text-muted-foreground">
            <summary className="cursor-pointer">查看候选记录 ID</summary>
            <ul className="mt-2 max-h-40 space-y-1 overflow-auto font-mono">
              {preview.eligibleIds.map((id) => (
                <li className="break-all" key={id}>
                  {id}
                </li>
              ))}
            </ul>
          </details>
          <label className="flex items-center gap-2 text-sm">
            <input
              type="checkbox"
              checked={confirmed}
              onChange={(event) => setConfirmed(event.target.checked)}
            />
            我已核对本批候选记录
          </label>
          <Button
            disabled={
              action.busy ||
              !policy.data?.enabled ||
              !confirmed ||
              preview.eligible === 0
            }
            onClick={() =>
              void action.run(async () => {
                const result = await agentApi.archiveBatch(kind, cursor)
                setPreview(undefined)
                setConfirmed(false)
                usage.refresh()
                runs.refresh()
                return result
              }, "本批归档已提交，请核对批次记录")
            }
          >
            归档当前批次
          </Button>
        </div>
      )}
      <div className="space-y-2">
        <h3 className="text-sm font-medium">最近归档批次</h3>
        {runs.data?.length ? (
          <ul className="divide-y rounded border text-sm">
            {runs.data.map((run) => (
              <li
                className="flex flex-wrap gap-x-4 gap-y-1 px-3 py-2"
                key={run.batchId}
              >
                <span>{nameOf(run.kind)}</span>
                <span className="tabular-nums">{run.records} 条</span>
                <time
                  className="text-muted-foreground"
                  dateTime={new Date(run.archivedAt).toISOString()}
                >
                  {new Date(run.archivedAt).toLocaleString("zh-CN")}
                </time>
                <code className="text-xs break-all text-muted-foreground">
                  {run.batchId}
                </code>
                <Button variant="outline" size="sm" disabled={action.busy} onClick={() => checkBatch(run.batchId)}>
                  核验批次
                </Button>
              </li>
            ))}
          </ul>
        ) : (
          <p className="text-xs text-muted-foreground">暂无归档批次。</p>
        )}
      </div>
      {check && (
        <div className="space-y-2 rounded border p-3 text-sm" aria-label="归档批次核验结果">
          <p className="font-medium">批次 {check.batchId} · 本页 {check.records.length} 条</p>
          <p className="text-xs text-muted-foreground">
            通过 {check.records.filter((row) => row.status === "VERIFIED").length} ·
            未核验旧记录 {check.records.filter((row) => row.status === "LEGACY_UNVERIFIED").length} ·
            损坏 {check.records.filter((row) => row.status === "CORRUPT").length}
          </p>
          <ul className="max-h-40 divide-y overflow-auto rounded border text-xs">
            {check.records.map((row) => (
              <li className="flex flex-wrap justify-between gap-2 px-2 py-1" key={row.id}>
                <code className="break-all">{row.id}</code><span>{row.status === "VERIFIED" ? "通过" : row.status === "CORRUPT" ? "损坏" : "未核验旧记录"}</span>
              </li>
            ))}
          </ul>
          {check.hasMore && <Button variant="outline" disabled={action.busy} onClick={() => checkBatch(check.batchId, check.nextCursor)}>核验下一页</Button>}
        </div>
      )}
    </section>
  )
}
