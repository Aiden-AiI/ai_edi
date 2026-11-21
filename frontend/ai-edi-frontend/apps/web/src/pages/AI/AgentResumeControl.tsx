import { Button } from "@workspace/ui/components/button"
import { Feedback } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { agentApi } from "@/services/ai"

const reasons: Record<string, string> = {
  CHECKPOINT_EXPIRED: "原任务的续跑时限已过，请重新描述查询目标。",
  RESUME_LIMIT: "已达到续跑次数上限，请重新描述查询目标。",
  CURRENT_CAPABILITY_CHANGED: "所需查询能力已变化，请核对配置后创建新任务。",
  EVIDENCE_MISMATCH: "原任务证据不完整，请核对已有结果并创建新任务。",
  EVIDENCE_INCOMPLETE: "原任务证据被截断，请核对已有结果并创建新任务。",
  INPUT_BINDING_UNAVAILABLE:
    "原查询无法确定唯一订单，请提供完整订单号后重新发起诊断。",
}

export function AgentResumeControl({
  conversation,
  messageId,
  revision,
  disabled,
  onStarted,
}: {
  conversation: string
  messageId: string
  revision: string
  disabled: boolean
  onStarted: () => void
}) {
  const status = useRemote(`${conversation}:${messageId}:${revision}`, () =>
    agentApi.resumeStatus(conversation, messageId)
  )
  const action = useAction()
  const state = status.data
  return (
    <div className="mt-3 space-y-2">
      {state?.canResume && (
        <>
          <p className="text-xs text-muted-foreground">
            保留 {state.completedGoals} 个已完成目标的原有证据，继续{" "}
            {state.pendingGoals} 个剩余目标。本次按当前运行设置分配预算。
          </p>
          <Button
            className="h-9"
            variant="outline"
            disabled={disabled || action.busy || status.loading}
            onClick={() => {
              void action.run(async () => {
                try {
                  await agentApi.resume(conversation, messageId)
                } finally {
                  status.refresh()
                  onStarted()
                }
              }, "续跑任务已创建")
            }}
          >
            {state.pendingGoals === 0 ? "继续整理答复" : "继续只读任务"}
          </Button>
        </>
      )}
      {state?.reason === "ALREADY_RESUMED" && (
        <p className="text-xs text-muted-foreground">
          本任务已有续跑记录，请查看后续消息。
        </p>
      )}
      {state && reasons[state.reason] && (
        <p className="text-xs text-muted-foreground">{reasons[state.reason]}</p>
      )}
      <Feedback error={action.error || status.error} />
    </div>
  )
}
