import { useEffect, useState } from "react"
import {
  aiHealthApi,
  governanceApi,
  type AiHealthSnapshot,
  type PrincipalInfo,
} from "@/services/governance"

export function hasPermission(principal: PrincipalInfo | null, permission: string): boolean {
  if (!principal) return true
  return Array.isArray(principal.permissions) && principal.permissions.includes(permission)
}

export function usePrincipal(enabled = true) {
  const [principal, setPrincipal] = useState<PrincipalInfo | null>(null)

  useEffect(() => {
    if (!enabled) return
    let active = true
    governanceApi
      .principal()
      .then((data) => {
        if (active && data && typeof data.account === "string") {
          setPrincipal(data)
        }
      })
      .catch(() => {
        // 局部单测未 mock 治理接口时静默保持空态，不阻塞页面渲染
      })
    return () => {
      active = false
    }
  }, [enabled])

  return principal
}

export function useAiHealth(enabled = true) {
  const [health, setHealth] = useState<AiHealthSnapshot | null>(null)

  useEffect(() => {
    if (!enabled) return
    let active = true
    const load = () => {
      aiHealthApi
        .health()
        .then((data) => {
          if (active && data && typeof data.state === "string") {
            setHealth(data)
          }
        })
        .catch(() => {
          // 局部单测未 mock /ai/health 时静默跳过
        })
    }
    load()
    const timer = window.setInterval(load, 30000)
    return () => {
      active = false
      window.clearInterval(timer)
    }
  }, [enabled])

  return health
}
