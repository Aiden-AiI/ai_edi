import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Feedback } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { aiHealthApi, type AiGatewayState } from "@/services/governance"

const STATE_BADGE: Record<
  AiGatewayState,
  { label: string; className: string }
> = {
  AI_ON: {
    label: "AI_ON · 正常运行",
    className: "border-emerald-200 bg-emerald-50 text-emerald-700",
  },
  HALF_OPEN: {
    label: "HALF_OPEN · 恢复探测中",
    className: "border-amber-200 bg-amber-50 text-amber-800",
  },
  DEGRADED: {
    label: "DEGRADED · 已自动降级",
    className: "border-rose-200 bg-rose-50 text-rose-700",
  },
  AI_OFF: {
    label: "AI_OFF · 纯规则模式",
    className: "border-slate-300 bg-slate-100 text-slate-700",
  },
}

export function AiGatewayPanel() {
  const health = useRemote("ai-gateway-health", aiHealthApi.health)
  const usage = useRemote("ai-gateway-today-usage", aiHealthApi.todayUsage)
  const resetAction = useAction()
  const [notice, setNotice] = useState("")

  const raw = health.data
  const snap =
    raw && typeof raw.state === "string" && Array.isArray(raw.capabilities)
      ? raw
      : null
  if (!snap) {
    return null
  }

  const dailyUsed = Number(snap.dailyTokensUsed ?? 0)
  const dailyBudget = Number(snap.dailyTokenBudget ?? 0)
  const usageRows = Array.isArray(usage.data) ? usage.data : []

  const badge = STATE_BADGE[snap.state] || STATE_BADGE.AI_OFF
  const budgetRatio =
    dailyBudget > 0 ? Math.min(100, Math.round((dailyUsed / dailyBudget) * 100)) : 0

  return (
    <section className="surface ai-config-panel space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 className="text-base font-semibold">AI 治理网关与熔断状态</h2>
          <p className="text-xs text-muted-foreground">
            统一管理每日 Token 预算、熔断降级状态及所有 AI 能力的确定性规则兜底。
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <span
            className={`inline-block rounded border px-2 py-1 text-xs font-medium ${badge.className}`}
          >
            {badge.label}
          </span>
          <Button
            type="button"
            variant="outline"
            size="sm"
            onClick={() => {
              health.refresh()
              usage.refresh()
            }}
          >
            刷新状态
          </Button>
          {snap.state === "DEGRADED" || (snap.consecutiveFailures ?? 0) > 0 ? (
            <Button
              type="button"
              size="sm"
              disabled={resetAction.busy}
              onClick={() =>
                void resetAction.run(async () => {
                  setNotice("")
                  await aiHealthApi.resetCircuit()
                  setNotice("熔断器已复位至探测状态（HALF_OPEN）")
                  health.refresh()
                }, "熔断器已复位至探测状态")
              }
            >
              手工复位熔断器
            </Button>
          ) : null}
        </div>
      </div>

      <Feedback error={resetAction.error} notice={notice} />

      <div className="grid gap-3 rounded-md border bg-slate-50/70 p-3 text-xs sm:grid-cols-3">
        <div>
          <span className="muted block">当前状态说明</span>
          <strong className="text-sm font-medium">{snap.reason}</strong>
        </div>
        <div>
          <span className="muted block">今日 Token 消耗 / 预算</span>
          <strong className="font-mono text-sm">
            {dailyUsed.toLocaleString()} /{" "}
            {dailyBudget > 0 ? dailyBudget.toLocaleString() : "不限"}
          </strong>
          {dailyBudget > 0 ? (
            <div className="mt-1.5 h-1.5 w-full overflow-hidden rounded bg-slate-200">
              <div
                className="h-full bg-blue-600"
                style={{ width: `${budgetRatio}%` }}
              />
            </div>
          ) : null}
        </div>
        <div>
          <span className="muted block">连续失败次数 / 下次探测</span>
          <strong className="font-mono text-sm">
            {snap.consecutiveFailures ?? 0} 次
            {snap.nextProbeAt ? ` · ${snap.nextProbeAt}` : ""}
          </strong>
        </div>
      </div>

      <div className="overflow-x-auto">
        <table className="w-full border-collapse text-left text-xs">
          <thead>
            <tr className="border-b bg-slate-50 text-slate-600">
              <th className="px-2.5 py-2 font-medium">AI 能力</th>
              <th className="px-2.5 py-2 font-medium">状态</th>
              <th className="px-2.5 py-2 font-medium">确定性规则兜底</th>
              <th className="px-2.5 py-2 font-medium">校验闸门</th>
            </tr>
          </thead>
          <tbody className="divide-y">
            {snap.capabilities.map((cap) => (
              <tr key={cap.id}>
                <td className="px-2.5 py-2">
                  <div className="font-medium">{cap.name}</div>
                  <div className="font-mono text-[11px] text-muted-foreground">
                    {cap.id} {cap.readOnly ? "· 只读" : "· 仅生成草稿"}
                  </div>
                </td>
                <td className="px-2.5 py-2">
                  <span
                    className={
                      cap.enabled ? "font-medium text-emerald-700" : "text-slate-500"
                    }
                  >
                    {cap.enabled ? "已启用" : "已降级/关闭"}
                  </span>
                </td>
                <td className="px-2.5 py-2 text-slate-700">
                  {cap.deterministicFallback}
                </td>
                <td className="px-2.5 py-2 text-slate-600">
                  {cap.verificationGate}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {usageRows.length > 0 ? (
        <div className="space-y-1.5">
          <h3 className="text-xs font-semibold text-slate-700">
            今日模型调用明细
          </h3>
          <div className="flex flex-wrap gap-2 text-xs">
            {usageRows.map((u) => (
              <div
                key={`${u.providerId}-${u.capabilityId}`}
                className="rounded border bg-white px-2.5 py-1.5"
              >
                <span className="font-mono font-medium">{u.capabilityId}</span>
                <span className="mx-1.5 text-muted-foreground">({u.providerId})</span>
                <span>
                  {((u.promptTokens ?? 0) + (u.completionTokens ?? 0)).toLocaleString()} tokens ·{" "}
                  {u.requestCount ?? 0} 次
                </span>
              </div>
            ))}
          </div>
        </div>
      ) : null}
    </section>
  )
}
