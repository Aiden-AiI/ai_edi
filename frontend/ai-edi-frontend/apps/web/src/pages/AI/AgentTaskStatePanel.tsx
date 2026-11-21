import { Button } from "@workspace/ui/components/button"
import { useEffect, useState } from "react"
import type { ConversationTaskState } from "@/services/ai"

export function AgentTaskStatePanel({
  state,
  disabled,
  onPrompt,
}: {
  state: ConversationTaskState | null | undefined
  disabled: boolean
  onPrompt: (text: string) => void
}) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!state?.expiresAt) return
    const timer = window.setTimeout(
      () => setNow(Date.now()),
      Math.max(0, state.expiresAt - Date.now()) + 1
    )
    return () => window.clearTimeout(timer)
  }, [state?.expiresAt])
  if (!state?.sourceMessageId || state.expiresAt <= now || disabled) return null
  const missing = state.goal?.missingSlots || []
  const prompt = missing.includes("orderId")
    ? "订单号是 "
    : missing.includes("partnerCode")
      ? "伙伴编码是 "
      : ""
  return (
    <div
      className="mb-2 flex flex-wrap items-center gap-2 text-xs text-muted-foreground"
      aria-label="当前任务状态"
    >
      {prompt && (
        <>
          <span>
            待补充：
            {missing.includes("orderId") ? "完整订单号" : "已有伙伴编码"}
          </span>
          <Button
            className="h-9"
            size="sm"
            variant="outline"
            onClick={() => onPrompt(prompt)}
          >
            补充信息
          </Button>
        </>
      )}
      {state.query && (
        <span>当前查询第 {state.query.window.page} 页 · 沿用原时间范围</span>
      )}
      {state.query?.hasMore && (
        <Button
          className="h-9"
          size="sm"
          variant="outline"
          onClick={() => onPrompt("下一页")}
        >
          下一页
        </Button>
      )}
      {state.activeDraftId && (
        <span>可继续补充伙伴草稿字段，生成新版本后仍需核对保存。</span>
      )}
      <Button
        className="h-9"
        size="sm"
        variant="ghost"
        onClick={() => onPrompt("取消待补任务")}
      >
        结束当前任务
      </Button>
    </div>
  )
}
