import type { ApiResponse } from "@/types/monitoring"
// 管理接口一旦配置 EDI_AS2_ADMIN_TOKEN，浏览器端必须能带上它，否则管理台会整体 403。
// 令牌只放 sessionStorage（关标签页即失效），不落 localStorage。
const TOKEN_KEY = "ai-edi.admin-token"
function storedToken(): string {
  try {
    return sessionStorage.getItem(TOKEN_KEY) ?? ""
  } catch {
    return ""
  }
}
let token = storedToken()
let revision = 0
const listeners = new Set<() => void>()
const pendingReads = new Map<string, Promise<unknown>>()
export const authStore = {
  subscribe(fn: () => void) {
    listeners.add(fn)
    return () => {
      listeners.delete(fn)
    }
  },
  snapshot: () => revision,
  get value() {
    return token
  },
  set(value: string) {
    token = value.trim()
    try {
      if (token) sessionStorage.setItem(TOKEN_KEY, token)
      else sessionStorage.removeItem(TOKEN_KEY)
    } catch {
      /* 隐私模式下 sessionStorage 可能不可用，令牌仅保留在内存 */
    }
    revision++
    pendingReads.clear()
    listeners.forEach((fn) => fn())
  },
}
/**
 * 支持用 `?token=...` 打开一次管理台完成引导：取到后立刻从地址栏抹掉，
 * 避免令牌留在历史记录、书签或 Referer 里。
 */
export function bootstrapAdminToken(search = window.location.search): boolean {
  const value = new URLSearchParams(search).get("token")
  if (!value) return false
  authStore.set(value)
  try {
    const url = new URL(window.location.href)
    url.searchParams.delete("token")
    window.history.replaceState(null, "", url.toString())
  } catch {
    /* 地址栏清理失败不影响鉴权 */
  }
  return true
}
export function authHeaders(): Record<string, string> {
  return token ? { Authorization: `Bearer ${token}` } : {}
}
export class ApiError extends Error {
  readonly status?: number
  readonly code?: string
  constructor(message: string, status?: number, code?: string) {
    super(message)
    this.name = "ApiError"
    this.status = status
    this.code = code
  }
}
async function request(
  path: string,
  options: RequestInit,
  read: (response: Response) => Promise<unknown>
): Promise<unknown> {
  const write =
    !!options.method && !["GET", "HEAD"].includes(options.method.toUpperCase())
  const controller = new AbortController(),
    relay = () => controller.abort()
  options.signal?.addEventListener("abort", relay, { once: true })
  if (options.signal?.aborted) controller.abort()
  const timer = setTimeout(() => controller.abort(), write ? 180000 : 30000)
  try {
    const response = await fetch(path, {
      ...options,
      signal: controller.signal,
      headers: { ...authHeaders(), ...options.headers },
    })
    return await read(response)
  } catch (e) {
    if (controller.signal.aborted)
      throw new ApiError(
        write
          ? "请求已超时或取消，服务端可能仍在执行。请核对结果后再操作，勿直接重复提交。"
          : "查询超时或取消，请检查网络后刷新。"
      )
    if (e instanceof TypeError)
      throw new ApiError("网络连接失败，请检查后端服务和网络。")
    throw e
  } finally {
    clearTimeout(timer)
    options.signal?.removeEventListener("abort", relay)
  }
}
export async function api<T>(
  path: string,
  options: RequestInit = {}
): Promise<T> {
  const share = Object.keys(options).length === 0
  const key = revision + ":" + path
  if (share && pendingReads.has(key)) return pendingReads.get(key) as Promise<T>
  const method = (options.method ?? "GET").toUpperCase()
  if (!["GET", "HEAD"].includes(method)) pendingReads.clear()
  const pending = request(
    "/api/admin" + path,
    {
      ...options,
      headers: {
        ...(options.body instanceof FormData
          ? {}
          : { "Content-Type": "application/json" }),
        ...options.headers,
      },
    },
    async (response) => {
      if (
        !(response.headers.get("content-type") || "").includes(
          "application/json"
        )
      )
        throw new ApiError(
          `服务未返回JSON（HTTP ${response.status}），请检查后端地址和访问权限。`,
          response.status
        )
      let body: ApiResponse<T>
      try {
        body = await response.json()
      } catch {
        throw new ApiError("服务响应JSON格式异常。", response.status)
      }
      if (!response.ok || body.code !== "0000") {
        if (body.code === "1001") {
          try {
            localStorage.removeItem("edi.selected-partner")
          } catch {
            /* ignore */
          }
        }
        throw new ApiError(
          body.info || `请求失败（${response.status}）`,
          response.status,
          body.code
        )
      }
      return body.data
    }
  ) as Promise<T>
  if (share) pendingReads.set(key, pending)
  try {
    return await pending
  } finally {
    if (pendingReads.get(key) === pending) pendingReads.delete(key)
  }
}
export const jsonRequest = (method: string, body: unknown): RequestInit => ({
  method,
  body: JSON.stringify(body),
})
export const partnerPath = (code: string) =>
  "/as2/partners/" + encodeURIComponent(code)
export async function downloadCertificate() {
  const blob = (await request(
    "/api/admin/as2/self/certificate",
    {},
    async (r) => {
      if (!r.ok) throw new ApiError("公钥下载失败，请检查访问权限", r.status)
      return r.blob()
    }
  )) as Blob
  downloadBlob(blob, "ai-edi-as2-public.pem")
}
export function downloadBlob(blob: Blob, name: string) {
  const url = URL.createObjectURL(blob),
    a = document.createElement("a")
  a.href = url
  a.download = name
  a.click()
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
export const errorMessage = (e: unknown) =>
  e instanceof Error ? e.message : "操作失败，请重试"
