import { useCallback, useEffect, useState } from "react"
import { currentSession } from "@/services/adminAuth"
import type { AdminSession } from "@/services/adminAuth"
import { authStore } from "@/services/api"

type Gate =
  | { status: "checking" }
  | { status: "login" }
  | { status: "ready"; session?: AdminSession }

/**
 * 管理台登录闸门。
 *
 * - 后端未启用统一身份登录（8004）→ 直接进入，保持旧的本地开发/令牌方式
 * - 已经带了静态访问令牌 → 直接进入，由服务端判定有效性
 * - 会话检查失败（网络/5xx）→ 直接进入，避免把用户误判成未登录
 * - 明确 401 → 显示登录页
 */
export function useAdminGate() {
  const [state, setState] = useState<Gate>(() => authStore.value ? { status: "ready" } : { status: "checking" })

  useEffect(() => {
    if (authStore.value) return
    let cancelled = false
    currentSession().then((result) => {
      if (cancelled) return
      if (result.status === "anonymous") setState({ status: "login" })
      else if (result.status === "authenticated")
        setState({ status: "ready", session: result.session })
      else setState({ status: "ready" })
    })
    return () => {
      cancelled = true
    }
  }, [])

  const signedIn = useCallback((session: AdminSession) => {
    setState({ status: "ready", session })
  }, [])

  const requireLogin = useCallback(() => setState({ status: "login" }), [])

  return { state, signedIn, requireLogin }
}
