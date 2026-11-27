import { useEffect, useState } from "react"
import type { FormEvent } from "react"
import { dingTalkClientId, login, loginWithDingTalk } from "@/services/adminAuth"
import type { AdminSession } from "@/services/adminAuth"
import "./login.css"

type DingTalkOptions = { redirect_uri: string; client_id: string; scope: string; response_type: string; state: string; prompt: string }
type DingTalkLogin = (
  frame: { id: string; width: number; height: number },
  options: DingTalkOptions,
  success: (value: { authCode: string; state: string }) => void,
  failure: (error: unknown) => void
) => void

declare global {
  interface Window { DTFrameLogin?: DingTalkLogin }
}

const STATE_KEY = "edi_dingtalk_oauth_state"
const ACCOUNT_KEY = "edi_last_oa_account"
const SCRIPT_URL = "https://g.alicdn.com/dingding/h5-dingtalk-login/0.21.0/ddlogin.js"
let sdkLoading: Promise<void> | undefined

function loadDingTalkSdk(): Promise<void> {
  if (window.DTFrameLogin) return Promise.resolve()
  if (!sdkLoading) {
    sdkLoading = new Promise<void>((resolve, reject) => {
      const script = document.createElement("script")
      script.src = SCRIPT_URL
      script.async = true
      script.onload = () => window.DTFrameLogin ? resolve() : reject(new Error("钉钉扫码组件未加载"))
      script.onerror = () => reject(new Error("钉钉扫码组件加载失败"))
      document.head.appendChild(script)
    }).catch((error) => { sdkLoading = undefined; throw error })
  }
  return sdkLoading!
}

function freshState(): string {
  const bytes = new Uint8Array(24)
  crypto.getRandomValues(bytes)
  return Array.from(bytes, (value) => value.toString(16).padStart(2, "0")).join("")
}

function BrandMark() {
  return (
    <svg viewBox="0 0 40 40" fill="none" aria-hidden="true">
      <path d="M10 11h12v10H10zM18 19h12v10H18z" stroke="currentColor" strokeWidth="1.7" />
      <path d="M16 16h9M16 21v5M6 16h4M22 24h9M24 29v5" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" />
      <path d="m26 13 3 3-3 3M14 27l-3-3 3-3" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" />
    </svg>
  )
}

/** 公司 OA 账号登录与钉钉扫码登录，最终均由服务端签发管理台会话。 */
export function LoginPage({ onSuccess }: { onSuccess: (session: AdminSession) => void }) {
  const [account, setAccount] = useState(() => localStorage.getItem(ACCOUNT_KEY) || "")
  const [rememberAccount, setRememberAccount] = useState(() => !!localStorage.getItem(ACCOUNT_KEY))
  const [password, setPassword] = useState("")
  const [showPassword, setShowPassword] = useState(false)
  const [error, setError] = useState("")
  const [qrError, setQrError] = useState("")
  const [busy, setBusy] = useState(false)
  const [qrBusy, setQrBusy] = useState(true)
  const [qrAttempt, setQrAttempt] = useState(0)
  const [method, setMethod] = useState<"account" | "local" | "qr">("account")
  const [localMode, setLocalMode] = useState<"login" | "register" | "invite">("login")
  const [displayName, setDisplayName] = useState("")
  const [inviteCode, setInviteCode] = useState("")
  const [localNotice, setLocalNotice] = useState("")

  useEffect(() => {
    let alive = true
    async function complete(authCode: string, returnedState: string | null) {
      const expected = sessionStorage.getItem(STATE_KEY)
      if (!expected || returnedState !== expected) {
        if (alive) setQrError("扫码状态校验失败，请刷新页面后重试")
        return
      }
      sessionStorage.removeItem(STATE_KEY)
      setQrBusy(true)
      const outcome = await loginWithDingTalk(authCode)
      if (!alive) return
      setQrBusy(false)
      if (outcome.ok) onSuccess(outcome.session)
      else setQrError(outcome.message)
    }

    const query = new URLSearchParams(location.search)
    const code = query.get("authCode") || query.get("code")
    const returnedState = query.get("state")
    if (code) {
      query.delete("authCode")
      query.delete("code")
      query.delete("state")
      history.replaceState({}, "", `${location.pathname}${query.toString() ? `?${query}` : ""}${location.hash}`)
      void complete(code, returnedState)
    }

    // 默认账号登录不加载第三方扫码 SDK；用户主动选择扫码或处理 OAuth 回调时再初始化。
    if (!code && method === "qr") {
      Promise.all([loadDingTalkSdk(), dingTalkClientId()]).then(([, clientId]) => {
        if (!alive || !window.DTFrameLogin) return
        const state = freshState()
        sessionStorage.setItem(STATE_KEY, state)
        window.DTFrameLogin(
          { id: "edi-dingtalk-qr", width: 280, height: 280 },
          {
            redirect_uri: encodeURIComponent(location.origin + location.pathname),
            client_id: clientId,
            scope: "openid",
            response_type: "code",
            state,
            prompt: "consent",
          },
          ({ authCode, state: returnedState }) => { void complete(authCode, returnedState) },
          () => { if (alive) setQrError("扫码登录未完成，请刷新二维码后重试") }
        )
        setQrBusy(false)
      }).catch((reason: unknown) => {
        if (alive) {
          setQrBusy(false)
          setQrError(reason instanceof Error ? reason.message : "暂时无法加载扫码登录")
        }
      })
    }
    return () => { alive = false }
  }, [onSuccess, qrAttempt, method])

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (busy) return
    setBusy(true)
    setError("")
    const outcome = await login(account.trim(), password)
    setBusy(false)
    if (outcome.ok) {
      if (rememberAccount) localStorage.setItem(ACCOUNT_KEY, account.trim())
      else localStorage.removeItem(ACCOUNT_KEY)
      setPassword("")
      onSuccess(outcome.session)
    } else setError(outcome.message)
  }

  return (
    <main className="edi-login">
      <div className="edi-login-aurora" aria-hidden="true" />
      <header className="edi-login-topbar">
        <div className="edi-login-brand-title">
          <span className="edi-login-mark"><BrandMark /></span>
          <span className="edi-login-wordmark">AI EDI<small>YANGTENG BUSINESS NETWORK</small></span>
        </div>
        <div className="edi-login-language">
          <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.4" aria-hidden="true"><rect x="4" y="8" width="12" height="9" rx="2" /><path d="M7 8V6a3 3 0 0 1 6 0v2" /></svg>
          企业统一身份认证
        </div>
      </header>

      <div className="edi-login-layout">
        <section className="edi-login-story" aria-labelledby="edi-login-story-title">
          <div className="edi-login-intro">
            <span className="edi-login-eyebrow"><i /> INTELLIGENT EDI NETWORK</span>
            <h2 id="edi-login-story-title">连接业务，<br /><span>让数据自由流动。</span></h2>
            <p>从交易伙伴到企业系统，让每一份报文、每一张订单，都清晰、准确地抵达。</p>
          </div>

          <div className="edi-exchange" aria-label="交易伙伴通过 EDI 与企业系统交换 850、855、856 报文的流程示意">
            <div className="edi-exchange-head"><span>DATA EXCHANGE</span><span><i /> 安全连接 · 全程可追踪</span></div>
            <svg className="edi-exchange-map" viewBox="0 0 640 310" fill="none" aria-hidden="true">
              <defs>
                <linearGradient id="edi-link-left" x1="110" y1="150" x2="310" y2="150" gradientUnits="userSpaceOnUse"><stop stopColor="#55708c" stopOpacity=".25" /><stop offset="1" stopColor="#55e6d2" stopOpacity=".8" /></linearGradient>
                <linearGradient id="edi-link-right" x1="330" y1="150" x2="530" y2="150" gradientUnits="userSpaceOnUse"><stop stopColor="#55e6d2" stopOpacity=".8" /><stop offset="1" stopColor="#55708c" stopOpacity=".25" /></linearGradient>
                <radialGradient id="edi-core-fill"><stop stopColor="#1c4c58" /><stop offset="1" stopColor="#102434" /></radialGradient>
                <filter id="edi-core-glow" x="-100%" y="-100%" width="300%" height="300%"><feGaussianBlur stdDeviation="12" /></filter>
              </defs>
              <circle cx="320" cy="151" r="112" stroke="#8ca4ba" strokeOpacity=".09" strokeDasharray="3 7" />
              <circle cx="320" cy="151" r="82" stroke="#8ca4ba" strokeOpacity=".12" />
              <path d="M126 151C190 151 220 112 270 132" stroke="url(#edi-link-left)" strokeWidth="1.5" />
              <path d="M126 151C190 151 220 190 270 170" stroke="url(#edi-link-left)" strokeWidth="1.5" />
              <path d="M370 132C420 112 450 151 514 151" stroke="url(#edi-link-right)" strokeWidth="1.5" />
              <path d="M370 170C420 190 450 151 514 151" stroke="url(#edi-link-right)" strokeWidth="1.5" />
              <circle cx="320" cy="151" r="61" fill="#4ce6d0" fillOpacity=".09" filter="url(#edi-core-glow)" />
              <circle cx="320" cy="151" r="56" fill="url(#edi-core-fill)" stroke="#5ee8d5" strokeOpacity=".55" />
              <circle cx="320" cy="151" r="46" stroke="#8ca4ba" strokeOpacity=".14" />
              <text x="320" y="147" textAnchor="middle" fill="#e9fffb" fontSize="25" fontWeight="650" letterSpacing="3">EDI</text>
              <text x="320" y="169" textAnchor="middle" fill="#8faab7" fontSize="9" letterSpacing="2">EXCHANGE HUB</text>
              <g>
                <rect x="42" y="117" width="84" height="68" rx="10" fill="#111e2d" stroke="#51677e" strokeOpacity=".55" />
                <rect x="66" y="132" width="36" height="28" rx="4" stroke="#91a9bd" strokeOpacity=".8" />
                <path d="M74 141h20M74 149h13" stroke="#91a9bd" strokeLinecap="round" />
                <text x="84" y="211" textAnchor="middle" fill="#d4e0e9" fontSize="12">交易伙伴</text>
                <text x="84" y="230" textAnchor="middle" fill="#71899f" fontSize="8" letterSpacing="1.2">PARTNER</text>
              </g>
              <g>
                <rect x="514" y="117" width="84" height="68" rx="10" fill="#111e2d" stroke="#51677e" strokeOpacity=".55" />
                <path d="M539 160v-25l17-9 17 9v25l-17 9z" stroke="#91a9bd" strokeLinejoin="round" />
                <path d="M539 135l17 9 17-9M556 144v25" stroke="#91a9bd" />
                <text x="556" y="211" textAnchor="middle" fill="#d4e0e9" fontSize="12">企业系统</text>
                <text x="556" y="230" textAnchor="middle" fill="#71899f" fontSize="8" letterSpacing="1.2">BUSINESS</text>
              </g>
              <g className="edi-packet">
                <circle r="10" fill="#55e6d2" fillOpacity=".13" /><circle r="3.5" fill="#74f4e1" />
                <animateMotion dur="3.8s" repeatCount="indefinite" path="M126 151C190 151 220 112 270 132" />
              </g>
              <g className="edi-packet edi-packet-delayed">
                <circle r="10" fill="#7d9cff" fillOpacity=".13" /><circle r="3.5" fill="#91afff" />
                <animateMotion dur="4.4s" begin="-2s" repeatCount="indefinite" path="M514 151C450 151 420 190 370 170" />
              </g>
              <g fill="#0c1a28" stroke="#4e6a80" strokeOpacity=".55">
                <rect x="170" y="67" width="58" height="25" rx="12.5" /><rect x="412" y="218" width="58" height="25" rx="12.5" />
              </g>
              <g fill="#9bb3c4" fontSize="9" fontFamily="ui-monospace, monospace" textAnchor="middle"><text x="199" y="83">850 · PO</text><text x="441" y="234">856 · ASN</text></g>
            </svg>
            <div className="edi-exchange-foot"><span>X12 / EDIFACT</span><span>AS2 PROTOCOL</span><span>997 ACK</span></div>
          </div>

          <div className="edi-login-capabilities">
            <span><i />伙伴互联</span><span><i />智能映射</span><span><i />异常可追踪</span>
          </div>
        </section>

        <section className="edi-login-panel" aria-label="登录 AI EDI">
          <div className="edi-login-card">
            <div className="edi-login-card-head">
              <span className="edi-login-card-eyebrow">SECURE ACCESS</span>
              <h1>欢迎回来</h1>
              <p>登录 AI EDI，继续处理你的业务。</p>
            </div>
            <div className="edi-login-methods" aria-label="选择登录方式">
              <button type="button" className={method === "account" ? "active" : ""} aria-pressed={method === "account"} onClick={() => setMethod("account")}>
                <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.5" aria-hidden="true"><circle cx="10" cy="7" r="3" /><path d="M4.5 16c.7-3 2.7-4.5 5.5-4.5s4.8 1.5 5.5 4.5" /></svg>
                账号登录
              </button>
              <button type="button" className={method === "local" ? "active" : ""} aria-pressed={method === "local"} onClick={() => { setError(""); setLocalNotice(""); setMethod("local") }}>
                本地账号
              </button>
              <button type="button" className={method === "qr" ? "active" : ""} aria-pressed={method === "qr"} onClick={() => { setQrError(""); setQrBusy(true); setMethod("qr") }}>
                <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.4" aria-hidden="true"><path d="M3 3h5v5H3zM12 3h5v5h-5zM3 12h5v5H3zM12 12h2v2h-2zM15 15h2v2h-2zM12 16h1v1h-1zM15 12h2v1h-2z" /></svg>
                钉钉扫码
              </button>
            </div>

            {method === "account" ? (
              <section className="edi-login-account" aria-label="账号登录表单">
                <h2 className="sr-only">账号登录</h2>
                <form onSubmit={submit}>
                  <label htmlFor="edi-account">登录名</label>
                  <div className="edi-login-control">
                    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.4" aria-hidden="true"><circle cx="10" cy="7" r="3" /><path d="M4.5 16c.7-3 2.7-4.5 5.5-4.5s4.8 1.5 5.5 4.5" /></svg>
                    <input id="edi-account" name="account" autoComplete="username" autoFocus value={account}
                      aria-invalid={!!error} aria-describedby={error ? "edi-login-error" : undefined}
                      onChange={(event) => setAccount(event.target.value)} required placeholder="请输入 OA 工号或账号" />
                  </div>
                  <label htmlFor="edi-password">密码</label>
                  <div className="edi-login-control edi-login-password">
                    <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.4" aria-hidden="true"><rect x="4" y="8" width="12" height="9" rx="2" /><path d="M7 8V6a3 3 0 0 1 6 0v2" /></svg>
                    <input id="edi-password" name="password" type={showPassword ? "text" : "password"}
                      autoComplete="current-password" value={password} onChange={(event) => setPassword(event.target.value)}
                      aria-invalid={!!error} aria-describedby={error ? "edi-login-error" : undefined}
                      required placeholder="请输入 OA 密码" />
                    <button type="button" onClick={() => setShowPassword(!showPassword)} aria-label={showPassword ? "隐藏密码" : "显示密码"}>{showPassword ? "隐藏" : "显示"}</button>
                  </div>
                  <div className="edi-login-options">
                    <label className="edi-login-remember"><input type="checkbox" checked={rememberAccount}
                      onChange={(event) => setRememberAccount(event.target.checked)} /><span>记住账号</span></label>
                    <span>OA 统一认证</span>
                  </div>
                  {error && <p id="edi-login-error" className="edi-login-error" role="alert">{error}</p>}
                  <button className="edi-login-submit" type="submit" disabled={busy}>
                    {busy ? <><span className="edi-login-spinner" aria-hidden="true" />登录中…</> : <>登录<span aria-hidden="true">→</span></>}
                  </button>
                </form>
                <p className="edi-login-note"><svg viewBox="0 0 20 20" fill="none" stroke="currentColor" strokeWidth="1.4" aria-hidden="true"><path d="M10 2.5 16 5v4.5c0 3.8-2.3 6.5-6 8-3.7-1.5-6-4.2-6-8V5z" /><path d="m7.5 10 1.7 1.7 3.5-3.5" /></svg><span>使用公司 OA 密码。连续输错 5 次会锁定 OA 账号，请确认后再提交。</span></p>
              </section>
            ) : method === "local" ? (
              <section className="edi-login-account" aria-label="独立本地账号">
                <div className="mb-3 flex gap-2 text-xs">
                  <button type="button" className={localMode === "login" ? "font-semibold underline" : "text-slate-400"} onClick={() => setLocalMode("login")}>登录</button>
                  <button type="button" className={localMode === "register" ? "font-semibold underline" : "text-slate-400"} onClick={() => setLocalMode("register")}>注册审批</button>
                  <button type="button" className={localMode === "invite" ? "font-semibold underline" : "text-slate-400"} onClick={() => setLocalMode("invite")}>邀请码注册</button>
                </div>
                <form
                  onSubmit={async (e) => {
                    e.preventDefault()
                    setError("")
                    setLocalNotice("")
                    setBusy(true)
                    try {
                      const endpoint =
                        localMode === "login"
                          ? "/api/admin/auth/local/login"
                          : localMode === "invite"
                          ? "/api/admin/auth/local/register-invite"
                          : "/api/admin/auth/local/register"
                      const resp = await fetch(endpoint, {
                        method: "POST",
                        headers: { "Content-Type": "application/json" },
                        credentials: "same-origin",
                        body: JSON.stringify({ account, password, displayName, inviteCode }),
                      })
                      const body = await resp.json()
                      if (!resp.ok || body.code !== "0000") {
                        setError(body.info || "操作失败")
                      } else if (localMode === "login") {
                        onSuccess(body.data)
                      } else {
                        setLocalNotice(localMode === "invite" ? "邀请码注册成功，请登录" : "注册申请已提交，等待管理员审批")
                        setLocalMode("login")
                      }
                    } catch {
                      setError("网络请求失败")
                    } finally {
                      setBusy(false)
                    }
                  }}
                >
                  <label htmlFor="edi-local-account">本地账号</label>
                  <div className="edi-login-control">
                    <input id="edi-local-account" value={account} onChange={(e) => setAccount(e.target.value)} required placeholder="3-64位字母数字" />
                  </div>
                  {localMode !== "login" && (
                    <>
                      <label htmlFor="edi-local-display">显示名称</label>
                      <div className="edi-login-control">
                        <input id="edi-local-display" value={displayName} onChange={(e) => setDisplayName(e.target.value)} placeholder="可选" />
                      </div>
                    </>
                  )}
                  {localMode === "invite" && (
                    <>
                      <label htmlFor="edi-local-invite">邀请码</label>
                      <div className="edi-login-control">
                        <input id="edi-local-invite" value={inviteCode} onChange={(e) => setInviteCode(e.target.value)} required placeholder="请输入管理员提供的邀请码" />
                      </div>
                    </>
                  )}
                  <label htmlFor="edi-local-password">口令</label>
                  <div className="edi-login-control edi-login-password">
                    <input id="edi-local-password" type="password" value={password} onChange={(e) => setPassword(e.target.value)} required placeholder="至少8位且含字母和数字" />
                  </div>
                  {error && <p className="edi-login-error" role="alert">{error}</p>}
                  {localNotice && <p className="mt-2 text-xs text-emerald-400">{localNotice}</p>}
                  <button className="edi-login-submit" type="submit" disabled={busy}>
                    {busy ? "提交中…" : localMode === "login" ? "本地登录 →" : "提交注册 →"}
                  </button>
                </form>
              </section>
            ) : (
              <section className="edi-login-qr" aria-label="扫码登录">
                <h2>钉钉扫码登录</h2>
                <p>使用钉钉扫一扫，安全快捷登录</p>
                <div className="edi-login-qr-frame">
                  <div id="edi-dingtalk-qr" className="edi-login-qr-mount" />
                  {qrBusy && <span className="edi-login-qr-status" role="status"><span className="edi-login-spinner" aria-hidden="true" />正在加载二维码…</span>}
                  {qrError && <span className="edi-login-qr-status" role="status">{qrError}</span>}
                </div>
                {qrError && <button className="edi-login-qr-retry" type="button" onClick={() => { setQrError(""); setQrBusy(true); setQrAttempt((attempt) => attempt + 1) }}>重新加载二维码</button>}
                <p className="edi-login-qr-hint">打开钉钉，进入「扫一扫」</p>
              </section>
            )}
          </div>
          <p className="edi-login-panel-foot"><span /> 账号信息仅用于企业身份认证</p>
        </section>
      </div>

      <footer className="edi-login-footer"><span>AI EDI · 扬腾业务运营平台</span><span>稳定连接每一次业务协同</span></footer>
    </main>
  )
}
