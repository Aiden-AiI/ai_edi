/**
 * 管理台登录：账号密码交给 ai-edi 后端，由后端点 OA 校验并签发自己的会话 Cookie。
 * 浏览器不直接访问 OA，会话是 HttpOnly Cookie，前端只保存展示用的账号信息。
 */

export type AdminSession = {
  account: string
  displayName: string
  expiresAt?: string
  role?: string
  partnerScopes?: string[]
  permissions?: string[]
  mustChangePassword?: boolean
}

export type SessionState =
  | { status: "authenticated"; session: AdminSession }
  /** 需要登录 */
  | { status: "anonymous" }
  /** 后端没启用统一身份登录，前端不应弹登录页 */
  | { status: "disabled" }
  /** 查询本身失败（网络/服务异常），不当作未登录处理，避免误踢人 */
  | { status: "unavailable"; message: string }

type Envelope<T> = { code?: string; info?: string; data?: T }

async function readEnvelope<T>(response: Response): Promise<Envelope<T> | null> {
  try {
    return (await response.json()) as Envelope<T>
  } catch {
    return null
  }
}

export async function currentSession(): Promise<SessionState> {
  let response: Response
  try {
    response = await fetch("/api/admin/auth/me", { credentials: "same-origin" })
  } catch {
    return { status: "unavailable", message: "无法连接服务端，请检查网络。" }
  }
  const body = await readEnvelope<AdminSession>(response)
  if (body?.code === "8004") return { status: "disabled" }
  if (response.status === 401) return { status: "anonymous" }
  if (response.ok && body?.code === "0000" && body.data)
    return { status: "authenticated", session: body.data }
  if (response.status >= 500)
    return { status: "unavailable", message: body?.info || "服务端暂时不可用。" }
  return { status: "anonymous" }
}

export type LoginOutcome =
  | { ok: true; session: AdminSession }
  | { ok: false; message: string }

export async function login(
  account: string,
  password: string
): Promise<LoginOutcome> {
  let response: Response
  try {
    response = await fetch("/api/admin/auth/login", {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ account, password }),
    })
  } catch {
    return { ok: false, message: "无法连接服务端，请检查网络后重试。" }
  }
  const body = await readEnvelope<AdminSession>(response)
  if (response.ok && body?.code === "0000" && body.data)
    return { ok: true, session: body.data }
  return {
    ok: false,
    message: body?.info || `登录失败（HTTP ${response.status}）`,
  }
}

export async function dingTalkClientId(): Promise<string> {
  const response = await fetch("/api/admin/auth/dingtalk/client-id", { credentials: "same-origin" })
  const body = await readEnvelope<string>(response)
  if (!response.ok || body?.code !== "0000" || !body.data)
    throw new Error(body?.info || "暂时无法加载扫码登录")
  return body.data
}

export async function loginWithDingTalk(authCode: string): Promise<LoginOutcome> {
  try {
    const response = await fetch("/api/admin/auth/dingtalk/login", {
      method: "POST",
      credentials: "same-origin",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ authCode }),
    })
    const body = await readEnvelope<AdminSession>(response)
    if (response.ok && body?.code === "0000" && body.data)
      return { ok: true, session: body.data }
    return { ok: false, message: body?.info || "扫码登录失败" }
  } catch {
    return { ok: false, message: "无法连接服务端，请检查网络后重试。" }
  }
}

export async function logout(): Promise<void> {
  try {
    await fetch("/api/admin/auth/logout", {
      method: "POST",
      credentials: "same-origin",
    })
  } catch {
    /* 登出失败不阻塞前端切回登录页；会话仍会在服务端过期 */
  }
}
