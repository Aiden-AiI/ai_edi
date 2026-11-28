import { useState } from "react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import { Textarea } from "@workspace/ui/components/textarea"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
  DialogFooter,
} from "@workspace/ui/components/dialog"
import { Choice, Field } from "@/components/common/Controls"
import { downloadBlob } from "@/services/api"
import { demo } from "@/data/demo"

function DemoNotice() {
  return (
    <div className="demo-notice">
      交互演示 · 本页使用原型数据，不调用模型、不改变生产配置。真实数据请查看{" "}
      <a href="#/order-sync">订单同步</a>、<a href="#/partners">伙伴通信</a> 和{" "}
      <a href="#/flows">工作流</a>。
    </div>
  )
}
const fields: [string, string, string | string[]][] = [
  ["name", "伙伴名称", "ABC Distribution"],
  ["as2Id", "伙伴 AS2 ID", "ABCDIST"],
  ["url", "伙伴接收 URL", "https://as2.abc.example/receive"],
  ["self", "本方身份", ["YT 供应链 · YTSUPPLY"]],
  ["sign", "签名算法", ["未提供", "SHA-256", "SHA-384", "SHA-512"]],
  ["encrypt", "加密算法", ["未提供", "AES-128-CBC", "AES-256-CBC"]],
  ["compress", "压缩", ["未提供", "启用", "关闭"]],
  ["mdn", "MDN 模式", ["未提供", "同步", "异步"]],
  ["signed", "MDN签名", ["未提供", "要求签名", "不要求签名"]],
  ["callback", "本方异步MDN地址", "https://edi.yt-example.com/as2/mdn"],
  ["network", "来源IP限制", ["未提供", "限制 IP", "不限制"]],
  ["ips", "伙伴来源IP / CIDR", "203.0.113.0/24"],
  ["auth", "HTTP认证", ["未提供", "无", "Basic", "Digest"]],
  ["mtls", "双向TLS", ["未提供", "不要求", "要求"]],
  ["credential", "HTTP凭据引用", "请选择已保存的凭据"],
  ["tlsIdentity", "TLS身份引用", "请选择已保存的身份"],
  ["timeout", "连接/响应超时（秒）", "30 / 300"],
  ["retry", "重试间隔/次数", "5 分钟 / 3 次"],
]
const sample: Record<string, string> = {
  name: "ABC Distribution",
  as2Id: "ABCDIST",
  url: "https://as2.abc.example/receive",
  self: "YT 供应链 · YTSUPPLY",
  sign: "SHA-256",
  encrypt: "AES-256-CBC",
  compress: "关闭",
  mdn: "异步",
  signed: "要求签名",
  callback: "https://edi.yt-example.com/as2/mdn",
  network: "限制 IP",
  ips: "203.0.113.0/24",
  auth: "无",
  mtls: "不要求",
  timeout: "30 / 300",
  retry: "5 分钟 / 3 次",
}
type Stage = "DRAFT" | "VALIDATED" | "PROVISIONED" | "TESTED" | "ACTIVE"
interface State {
  values: Record<string, string>
  sources: Record<string, string>
  revision: number
  stage: Stage
  certificate: boolean
  ready: boolean
  scenario: string
  result: string
  history: string[]
  chat: string[][]
}
const initial = (): State => ({
  values: { self: sample.self },
  sources: { self: "已有本方身份 · 演示" },
  revision: 1,
  stage: "DRAFT",
  certificate: false,
  ready: false,
  scenario: "success",
  result: "",
  history: [],
  chat: [
    [
      "bot",
      "提供伙伴AS2配置，或填写右侧配置表。每个值保留来源，未提供的参数不会推断。可使用示例资料体验流程。",
    ],
  ],
})
export function onboardingProblems(
  v: Record<string, string>,
  certificate: boolean
) {
  const required = [
    "name",
    "as2Id",
    "url",
    "self",
    "sign",
    "encrypt",
    "compress",
    "mdn",
    "signed",
    "network",
    "auth",
    "mtls",
    "timeout",
    "retry",
  ]
  if (v.mdn === "异步") required.push("callback")
  if (v.network === "限制 IP") required.push("ips")
  if (["Basic", "Digest"].includes(v.auth)) required.push("credential")
  if (v.mtls === "要求") required.push("tlsIdentity")
  const errors = required
    .filter((k) => !v[k] || v[k] === "未提供")
    .map((k) => fields.find((f) => f[0] === k)![1])
  if (!certificate) errors.push("伙伴公钥证书")
  for (const k of ["url", ...(v.mdn === "异步" ? ["callback"] : [])])
    if (v[k])
      try {
        if (new URL(v[k]).protocol !== "https:")
          errors.push(k + "必须使用HTTPS")
      } catch {
        errors.push(k + "格式无效")
      }
  if (v.as2Id && !/^[\x21-\x7e]{1,128}$/.test(v.as2Id))
    errors.push("AS2 ID必须为无空格ASCII")
  if (v.timeout && !/^\d+\s*\/\s*\d+$/.test(v.timeout))
    errors.push("超时格式应为30 / 300")
  if (v.retry && !/^\d+\s*分钟\s*\/\s*\d+\s*次$/.test(v.retry))
    errors.push("重试格式应为5 分钟 / 3 次")
  if (
    v.network === "限制 IP" &&
    v.ips &&
    !v.ips.split(",").every(
      (ip) =>
        /^(?:\d{1,3}\.){3}\d{1,3}(?:\/\d{1,2})?$/.test(ip.trim()) &&
        ip
          .trim()
          .split("/")[0]
          .split(".")
          .every((n) => +n <= 255) &&
        (!ip.includes("/") || +ip.split("/")[1] <= 32)
    )
  )
    errors.push("来源IP / CIDR格式无效")
  return errors
}
export function OnboardingPage() {
  const [state, setState] = useState(initial),
    [q, setQ] = useState(""),
    [confirm, setConfirm] = useState(false)
  const bad = onboardingProblems(state.values, state.certificate),
    stages: Stage[] = ["DRAFT", "VALIDATED", "PROVISIONED", "TESTED", "ACTIVE"],
    pos = stages.indexOf(state.stage)
  const change = (values: Record<string, string>, source = "手动填写") =>
    setState((s) => ({
      ...s,
      values: { ...s.values, ...values },
      sources: {
        ...s.sources,
        ...Object.fromEntries(Object.keys(values).map((k) => [k, source])),
      },
      revision: s.revision + 1,
      stage: "DRAFT",
      result: "",
      ready: false,
      history: [
        ...s.history,
        `v${s.revision + 1} 配置更新，旧校验和测试证据失效`,
      ],
    }))
  const tell = (text: string) =>
    setState((s) => ({ ...s, chat: [...s.chat, ["bot", text]] }))
  const transition = (stage: Stage, text: string) =>
    setState((s) => ({
      ...s,
      stage,
      history: [...s.history, `v${s.revision} ${text}（模拟）`],
      chat: [...s.chat, ["bot", text + "（模拟）"]],
    }))
  const ask = () => {
    if (!q.trim()) return
    const patch: Record<string, string> = {}
    let m
    if ((m = q.match(/AS2\s*ID\s*(?:为|是|[:：=])\s*([A-Za-z0-9_.@-]+)/i)))
      patch.as2Id = m[1]
    if ((m = q.match(/https:\/\/[^\s，；。]+/))) patch.url = m[0]
    if ((m = q.match(/SHA[- ]?(256|384|512)/i))) patch.sign = "SHA-" + m[1]
    if ((m = q.match(/AES[- ]?(128|256)[- ]?CBC/i)))
      patch.encrypt = "AES-" + m[1] + "-CBC"
    if (/压缩\s*(关闭|不启用|否)/.test(q)) patch.compress = "关闭"
    else if (/压缩\s*(开启|启用|是)/.test(q)) patch.compress = "启用"
    if (/异步/.test(q)) patch.mdn = "异步"
    else if (/同步/.test(q)) patch.mdn = "同步"
    if (/不要求签名/.test(q)) patch.signed = "不要求签名"
    else if (/要求签名/.test(q)) patch.signed = "要求签名"
    setState((s) => ({ ...s, chat: [...s.chat, ["user", q]] }))
    if (Object.keys(patch).length) {
      change(patch, "对话提取 · 本地演示")
      tell("已更新识别字段，请核对右侧配置；其余信息直接填写。")
    } else
      tell("未命中演示解析规则，正式版本需要模型提取。可填写表单或使用示例。")
    setQ("")
  }
  return (
    <div className="page-stack">
      <DemoNotice />
      <div className="section-head">
        <div>
          <h2 className="section-title">伙伴接入草稿</h2>
          <p className="muted">对话与表单同步编辑，测试证据绑定配置版本</p>
        </div>
        <span>
          v{state.revision} ·{" "}
          {
            [
              "资料收集",
              "校验通过",
              "测试通道已建立",
              "双向测试通过",
              "原型已启用",
            ][pos]
          }
        </span>
      </div>
      <div className="steps">
        {[
          "提供资料",
          "校验配置",
          "搭建测试通道",
          "双向通信测试",
          "确认启用",
        ].map((s, i) => (
          <span key={s} className={i <= pos ? "active" : ""}>
            {i + 1} · {s}
          </span>
        ))}
      </div>
      <div className="onboard-grid">
        <section className="surface">
          <div className="section-head">
            <h2>接入对话</h2>
            <Button
              variant="outline"
              size="sm"
              onClick={() => setState(initial())}
            >
              新建会话
            </Button>
          </div>
          <div className="chat-log" role="log" aria-live="polite">
            {state.chat.map(([who, text], i) => (
              <div className={"chat-message " + who} key={i}>
                <small>{who === "user" ? "你" : "接入助手 · 演示"}</small>
                <p>{text}</p>
              </div>
            ))}
          </div>
          <div className="toolbar">
            <Button
              variant="outline"
              onClick={() => change(sample, "示例资料 · 非真实伙伴")}
            >
              填入示例配置
            </Button>
            <Button
              variant="outline"
              onClick={() =>
                tell(
                  bad.length
                    ? "待补齐或修正：" + bad.join("、")
                    : "配置完整，可以校验"
                )
              }
            >
              检查缺失项
            </Button>
          </div>
          <form
            className="mt-4 space-y-3"
            onSubmit={(e) => {
              e.preventDefault()
              ask()
            }}
          >
            <Textarea
              aria-label="伙伴配置信息"
              value={q}
              onChange={(e) => setQ(e.target.value)}
              rows={4}
              placeholder="AS2 ID：ABCDIST；SHA-256；AES-256-CBC；压缩关闭；同步MDN，要求签名"
            />
            <p className="muted">本地关键词演示，其他参数请在配置表填写。</p>
            <Button type="submit">更新草稿</Button>
          </form>
          <div className="form-section">
            <h3>对方准备情况</h3>
            <label className="confirmation">
              <input
                type="checkbox"
                checked={state.ready}
                disabled={pos < 2}
                onChange={(e) =>
                  setState((s) => ({
                    ...s,
                    ready: e.target.checked,
                    result: e.target.checked ? s.result : "",
                    stage:
                      !e.target.checked && s.stage === "TESTED"
                        ? "PROVISIONED"
                        : s.stage,
                  }))
                }
              />{" "}
              分销商已配置本方资料，并同意测试
            </label>
            <Button
              className="mt-4"
              variant="outline"
              disabled={pos < 2}
              onClick={() =>
                downloadBlob(
                  new Blob(
                    [
                      JSON.stringify(
                        {
                          notice: "原型示例，不可用于生产对接",
                          selfAs2Id: "YTSUPPLY",
                          receiveUrl: demo.self.url,
                          mdnUrl: state.values.callback,
                          sign: state.values.sign,
                          encrypt: state.values.encrypt,
                          certificate: "从正式密钥系统导出本方公钥",
                        },
                        null,
                        2
                      ),
                    ],
                    { type: "application/json" }
                  ),
                  "AS2-demo-handoff.json"
                )
              }
            >
              下载本方对接资料
            </Button>
          </div>
        </section>
        <section className="surface">
          <h2 className="section-title mb-4">配置表 · 来源可追溯</h2>
          <div className="form-grid">
            {fields.map(([key, label, options]) =>
              Array.isArray(options) ? (
                <div key={key}>
                  <Choice
                    label={label}
                    value={state.values[key] || options[0]}
                    options={options}
                    onChange={(v) => change({ [key]: v })}
                  />
                  <small className="muted">
                    {state.sources[key] || "待提供"}
                  </small>
                </div>
              ) : (
                <Field
                  key={key}
                  label={label}
                  hint={state.sources[key] || "待提供"}
                >
                  <Input
                    value={state.values[key] || ""}
                    placeholder={options}
                    onChange={(e) => change({ [key]: e.target.value })}
                  />
                </Field>
              )
            )}
          </div>
          <div className="form-section">
            <h3>伙伴公钥证书</h3>
            <p className="muted">
              {state.certificate
                ? "abc-demo.cer · 仅演示，未解析证书"
                : "未提供 · 正式版本支持CER / PEM / DER"}
            </p>
            <Button
              variant="outline"
              onClick={() => {
                change({})
                setState((s) => ({ ...s, certificate: true }))
                tell("已关联演示公钥；未执行真实证书解析")
              }}
            >
              使用演示证书
            </Button>
          </div>
          <div className="partner-binding">
            <strong>
              {bad.length
                ? bad.length + "项待补齐或修正"
                : "资料完整，可以校验"}
            </strong>
            <p>{bad.join(" · ")}</p>
          </div>
          <div className="toolbar">
            <Button
              variant="outline"
              disabled={!!bad.length || pos === 4}
              onClick={() => transition("VALIDATED", "配置校验通过")}
            >
              校验配置
            </Button>
            <Button
              disabled={state.stage !== "VALIDATED"}
              onClick={() =>
                transition("PROVISIONED", "建立测试通道，请确认伙伴已准备好")
              }
            >
              搭建测试通道
            </Button>
          </div>
        </section>
      </div>
      <section className="surface">
        <div className="section-head">
          <div>
            <h2>通信验证 · 模拟证据</h2>
            <p className="muted">
              绑定配置v{state.revision}，AS2连通不代表X12业务验收
            </p>
          </div>
          <div className="toolbar">
            <Choice
              label="模拟场景"
              value={state.scenario}
              onChange={(v) => setState((s) => ({ ...s, scenario: v }))}
              options={[
                ["success", "双向通过"],
                ["mic", "MIC不一致"],
                ["timeout", "异步MDN超时"],
              ]}
            />
            <Button
              disabled={
                !state.ready || !["PROVISIONED", "TESTED"].includes(state.stage)
              }
              onClick={() =>
                setState((s) => ({
                  ...s,
                  result: s.scenario,
                  stage: s.scenario === "success" ? "TESTED" : "PROVISIONED",
                  history: [
                    ...s.history,
                    `v${s.revision} 测试${s.scenario === "success" ? "通过" : s.scenario === "mic" ? "MIC不一致" : "MDN超时"}（模拟）`,
                  ],
                }))
              }
            >
              运行模拟测试
            </Button>
          </div>
        </div>
        {state.result ? (
          <>
            <p>
              {state.result === "success"
                ? "双向通信通过（模拟）"
                : state.result === "mic"
                  ? "MIC不一致，不能启用（模拟）"
                  : "等待异步MDN超时，不能启用（模拟）"}
            </p>
            <ol className="timeline">
              {[
                "出站 HTTP 202",
                "MDN签名",
                "MIC校验",
                "Message-ID关联",
                "入站解密/验签",
                "本方MDN回传",
              ].map((s, i) => (
                <li key={s}>
                  {s} ·{" "}
                  {state.result === "success" || i === 0
                    ? "通过（模拟）"
                    : "未通过 / 未完成"}
                </li>
              ))}
            </ol>
          </>
        ) : (
          <p className="empty">建立测试通道、确认分销商准备情况后再测试。</p>
        )}
        <div className="form-footer">
          <p>演示环境；生产发布需核对配置差异与测试证据。</p>
          <Button
            disabled={state.stage !== "TESTED"}
            onClick={() => setConfirm(true)}
          >
            查看启用确认
          </Button>
        </div>
      </section>
      <section className="surface">
        <h2 className="section-title">操作记录</h2>
        {state.history.length ? (
          state.history.map((h, i) => (
            <p className="muted mt-2" key={i}>
              {h}
            </p>
          ))
        ) : (
          <p className="empty">尚无操作记录</p>
        )}
      </section>
      <Dialog open={confirm} onOpenChange={setConfirm}>
        <DialogContent>
          <DialogHeader>
            <DialogTitle>启用 {state.values.name}？</DialogTitle>
            <DialogDescription>
              发布配置v{state.revision} · {state.values.as2Id} ·{" "}
              {state.values.url}
              。双向测试已通过（模拟），不会发布路由或发送报文。
            </DialogDescription>
          </DialogHeader>
          <DialogFooter>
            <Button variant="outline" onClick={() => setConfirm(false)}>
              取消
            </Button>
            <Button
              onClick={() => {
                transition("ACTIVE", "用户确认启用")
                setConfirm(false)
              }}
            >
              确认启用（模拟）
            </Button>
          </DialogFooter>
        </DialogContent>
      </Dialog>
    </div>
  )
}
