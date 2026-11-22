import {
  useEffect,
  useEffectEvent,
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
} from "react"
import { Button } from "@workspace/ui/components/button"
import { Textarea } from "@workspace/ui/components/textarea"
import {
  Choice,
  Feedback,
  Loading,
  formatTime,
} from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { goPartner } from "@/hooks/useRoute"
import { partnersApi } from "@/services/edi"
import {
  agentApi,
  aiApi,
  applyLiveDelta,
  streamChatMessage,
  workbenchApi,
} from "@/services/ai"
import type { ChatMessage, LiveText } from "@/services/ai"
import { authStore, downloadCertificate } from "@/services/api"
import { ChatCopy, ChatMarkdown, UserText, safeChatUrl } from "./ChatMarkdown"
import "./chat.css"
import { AgentExecutionPanel } from "./AgentExecutionPanel"
import { AgentTaskStatePanel } from "./AgentTaskStatePanel"
import { AgentResumeControl } from "./AgentResumeControl"

const suggestions = [
  ["伙伴信息", "列出交易伙伴"],
  ["最近订单", "帮我查一下最近1小时的订单"],
  ["同步结果", "查询订单 TEST850-20261004-103477790 的同步结果"],
  ["工作流草稿", "为当前伙伴新增850接收工作流草稿"],
]
export function AiChatPage({ partner }: { partner: string }) {
  const [conversation, setConversation] = useState("")
  const [text, setText] = useState("")
  const [webSearch, setWebSearch] = useState(false)
  const [selectedModel, setSelectedModel] = useState("")
  const [live, setLive] = useState<Record<string, ChatMessage>>({})
  const [liveText, setLiveText] = useState<Record<string, LiveText>>({})
  const [search, setSearch] = useState("")
  const [historyOpen, setHistoryOpen] = useState(false)
  const [away, setAway] = useState(false)
  const [preview, setPreview] = useState<{ after: number; items: ChatMessage[] } | null>(null)
  const sending = useRef(false)
  const input = useRef<HTMLTextAreaElement>(null)
  const scroll = useRef<HTMLDivElement>(null)
  const follow = useRef(true)
  const action = useAction()
  const authRevision = useSyncExternalStore(
    authStore.subscribe,
    authStore.snapshot
  )
  const partners = useRemote("partners", partnersApi.list)
  const modelProviders = useRemote("chat-model-providers", aiApi.providers)
  const modelPolicy = useRemote("chat-model-policy", aiApi.rolePolicy)
  const modelOptions = (modelProviders.data?.items ?? []).flatMap((provider) =>
    (provider.models?.length ? provider.models : [{ id: provider.model, name: provider.model }]).map((model) => ({
      key: JSON.stringify([provider.id, model.id]),
      label: `${provider.name} · ${model.name}`,
    }))
  )
  const defaultProfile = modelPolicy.data?.profiles.DEFAULT
  const defaultProvider = modelProviders.data?.items.find((provider) => provider.id === defaultProfile?.providerId) ?? modelProviders.data?.items[0]
  const defaultLabel = defaultProfile
    ? `默认 · ${defaultProvider?.name ?? "未配置"} · ${defaultProfile.model}`
    : defaultProvider ? `默认 · ${defaultProvider.name} · ${defaultProvider.model}` : "请先配置模型供应商"
  const sessions = useRemote(partner, () => workbenchApi.conversations(partner))
  const messages = useRemote(
    conversation,
    () =>
      conversation ? workbenchApi.messages(conversation) : Promise.resolve([]),
    {
      pollIntervalMs: conversation ? 5000 : 0,
      shouldPoll: (items) =>
        items.some((m) => ["QUEUED", "RUNNING"].includes(m.status)),
    }
  )
  const pending = messages.data?.some((m) =>
    ["QUEUED", "RUNNING"].includes(m.status)
  )
  const serverShown = messages.data?.map((m) => {
    const patch = live[m.id]
    return patch && ["QUEUED", "RUNNING"].includes(m.status) ? patch : m
  })
  const shown =
    preview && (messages.data?.length ?? 0) <= preview.after
      ? [...(serverShown ?? []), ...preview.items]
      : serverShown
  const lastMessage = shown?.at(-1)
  const activeMessageIds =
    messages.data
      ?.filter(
        (message) =>
          message.role === "assistant" &&
          ["QUEUED", "RUNNING"].includes(message.status)
      )
      .map((message) => message.id)
      .join(",") ?? ""
  const refreshFromStream = useEffectEvent(() => messages.refresh())
  useEffect(() => {
    if (!conversation || !activeMessageIds) return
    const controllers: AbortController[] = []
    const retries: ReturnType<typeof setTimeout>[] = []
    const deltas: Record<string, Parameters<typeof applyLiveDelta>[1][]> = {}
    let frame = 0
    // Token deltas arrive up to ten times a second per message; fold them once per animation frame.
    const flush = () => {
      frame = 0
      const pendingDeltas = { ...deltas }
      for (const key of Object.keys(deltas)) delete deltas[key]
      setLiveText((current) => {
        const next = { ...current }
        for (const [id, list] of Object.entries(pendingDeltas))
          for (const delta of list) {
            const merged = applyLiveDelta(next[id], delta)
            if (merged) next[id] = merged
            else delete next[id]
          }
        return next
      })
    }
    for (const messageId of activeMessageIds.split(",")) {
      const controller = new AbortController()
      controllers.push(controller)
      const connect = () => {
        void streamChatMessage(
          conversation,
          messageId,
          controller.signal,
          (message) => {
            if (["QUEUED", "RUNNING"].includes(message.status)) {
              setLive((current) => ({ ...current, [message.id]: message }))
              return
            }
            controller.abort()
            refreshFromStream()
          },
          (delta) => {
            ;(deltas[messageId] ||= []).push(delta)
            if (!frame) frame = requestAnimationFrame(flush)
          }
        )
          .catch(() => undefined)
          .finally(() => {
            if (!controller.signal.aborted)
              retries.push(setTimeout(connect, 3000))
          })
      }
      connect()
    }
    return () => {
      controllers.forEach((controller) => controller.abort())
      retries.forEach(clearTimeout)
      if (frame) cancelAnimationFrame(frame)
    }
  }, [conversation, activeMessageIds, authRevision])
  const taskState = useRemote(
    `${conversation}:${lastMessage?.id}:${lastMessage?.status}`,
    async () => ({
      conversationId: conversation,
      state: conversation ? await workbenchApi.taskState(conversation) : null,
    })
  )
  useLayoutEffect(() => {
    if (input.current) {
      input.current.style.height = "auto"
      input.current.style.height =
        Math.min(220, Math.max(76, input.current.scrollHeight)) + "px"
    }
  }, [text])
  useLayoutEffect(() => {
    if (follow.current && scroll.current)
      scroll.current.scrollTop = messages.data?.length
        ? scroll.current.scrollHeight
        : 0
  }, [messages.data, messages.loading, conversation, live, liveText])
  const select = (id: string) => {
    setConversation(id)
    setPreview(null)
    setHistoryOpen(false)
    follow.current = true
    setAway(false)
  }
  const insert = (before: string, after = "", placeholder = "文字") => {
    const start = input.current?.selectionStart ?? text.length
    const end = input.current?.selectionEnd ?? text.length
    const selected = text.slice(start, end) || placeholder
    const next =
      text.slice(0, start) + before + selected + after + text.slice(end)
    if (next.length > 4000) return
    setText(next)
    requestAnimationFrame(() => {
      input.current?.focus()
      input.current?.setSelectionRange(
        start + before.length,
        start + before.length + selected.length
      )
    })
  }
  const submit = () => {
    if (sending.current || action.busy || !text.trim()) return
    const submitted = text
    const searchRequested = webSearch
    const modelChoice = selectedModel ? JSON.parse(selectedModel) as [string, string] : null
    const now = new Date().toISOString()
    sending.current = true
    setText("")
    follow.current = true
    setPreview({
      after: messages.data?.length ?? 0,
      items: [
        {
          id: "local-user",
          conversationId: conversation,
          role: "user",
          text: submitted,
          status: "COMPLETED",
          planId: "",
          references: [],
          timestamp: now,
        },
        {
          id: "local-assistant",
          conversationId: conversation,
          role: "assistant",
          text: "思考中…",
          status: "QUEUED",
          planId: "",
          references: [],
          timestamp: now,
        },
      ],
    })
    void action.run(async () => {
      try {
        let id = conversation
        if (!id) {
          id = (await workbenchApi.createConversation(partner)).id
          setConversation(id)
          setHistoryOpen(false)
          follow.current = true
          setAway(false)
        }
        await workbenchApi.send(id, submitted, searchRequested, modelChoice?.[0], modelChoice?.[1])
        sessions.refresh()
        messages.refresh()
      } catch (error) {
        setPreview(null)
        setText((current) => (current ? current : submitted))
        throw error
      } finally {
        sending.current = false
      }
    }, "")
  }
  const selected = sessions.data?.find((c) => c.id === conversation)
  return (
    <div
      className="ai-chat-workspace chat-workspace"
      onKeyDown={(e) => {
        if (e.key === "Escape") setHistoryOpen(false)
      }}
    >
      <aside
        className={"chat-history " + (historyOpen ? "is-open" : "")}
        aria-label="对话历史"
      >
        <div className="chat-history-brand">
          <span className="chat-mark">E</span>
          <strong>EDI 助手</strong>
          <button
            className="chat-history-close"
            onClick={() => setHistoryOpen(false)}
            aria-label="关闭对话历史"
          >
            ×
          </button>
        </div>
        <Button
          variant="outline"
          className="chat-new"
          onClick={() => {
            select("")
            setText("")
          }}
        >
          ＋ 新对话
        </Button>
        <input
          className="chat-search"
          aria-label="搜索对话"
          placeholder="搜索对话…"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
        />
        <div className="chat-history-label">对话记录</div>
        <div className="chat-session-list">
          {sessions.loading ? (
            <Loading />
          ) : (
            sessions.data
              ?.filter((c) =>
                (c.title + c.partner)
                  .toLowerCase()
                  .includes(search.toLowerCase())
              )
              .map((c) => (
                <button
                  key={c.id}
                  className={
                    "chat-session " + (conversation === c.id ? "selected" : "")
                  }
                  aria-current={conversation === c.id ? "true" : undefined}
                  onClick={() => select(c.id)}
                >
                  <strong>{c.title}</strong>
                  <span>
                    {c.partner || "全部伙伴"} · {formatTime(c.timestamp)}
                  </span>
                </button>
              ))
          )}
          {!sessions.loading &&
            !sessions.data?.filter((c) =>
              (c.title + c.partner).toLowerCase().includes(search.toLowerCase())
            ).length && (
              <p className="chat-history-empty">
                {search ? "没有匹配的对话" : "新对话会显示在这里"}
              </p>
            )}
        </div>
        <p className="chat-history-note">
          查询业务数据
          <br />
          协助创建配置草稿
        </p>
      </aside>
      {historyOpen && (
        <button
          className="chat-history-backdrop"
          aria-label="收起对话历史"
          onClick={() => setHistoryOpen(false)}
        />
      )}
      <section className="chat-main" aria-label="AI 对话">
        <header className="chat-topbar">
          <div className="chat-heading">
            <button
              className="chat-history-toggle"
              aria-label="打开对话历史"
              onClick={() => setHistoryOpen(true)}
            >
              ☰
            </button>
            <div>
              <h2>AI 对话</h2>
              <p>{selected?.title || "订单查询与配置助手"}</p>
            </div>
          </div>
          <div className="chat-scope">
            <Choice
              label="交易伙伴"
              value={partner}
              options={[
                ["", "全部交易伙伴"],
                ...(partners.data || []).map(
                  (p) =>
                    [p.partnerCode, p.partnerName + " · " + p.partnerCode] as [
                      string,
                      string,
                    ]
                ),
              ]}
              onChange={(v) => goPartner("ai-chat", v)}
            />
          </div>
        </header>
        <div className="chat-feedback">
          <Feedback error={action.error || sessions.error || messages.error} />
        </div>
        <div
          className="chat-scroll"
          ref={scroll}
          onScroll={() => {
            const el = scroll.current
            if (el) {
              follow.current =
                el.scrollHeight - el.scrollTop - el.clientHeight < 100
              setAway(!follow.current)
            }
          }}
        >
          <div className="chat-reading">
            {messages.loading && !shown?.length ? (
              <Loading />
            ) : shown?.length ? (
              shown.map((m) => (
                <article
                  key={m.id}
                  className={
                    "chat-turn " +
                    (m.role === "user" ? "user" : "assistant") +
                    (m.status === "ERROR" ? " has-error" : "")
                  }
                >
                  <div className="chat-turn-label">
                    <span className={"chat-avatar " + m.role}>
                      {m.role === "user" ? "你" : "E"}
                    </span>
                    <strong>{m.role === "user" ? "你" : "EDI 助手"}</strong>
                    <time>
                      {m.status === "QUEUED"
                        ? "思考中…"
                        : m.status === "RUNNING"
                          ? "思考中…"
                          : formatTime(m.timestamp)}
                    </time>
                  </div>
                  <div className="chat-turn-content">
                    {m.execution && (
                      <AgentExecutionPanel
                        execution={m.execution}
                        intent={m.intent}
                        conversation={conversation}
                        messageId={m.id}
                      />
                    )}
                    {m.role === "user" ? (
                      <>
                        <UserText text={m.text} />
                        {m.modelSelection && (
                          <p className="mt-2 text-xs text-muted-foreground">
                            本轮模型：{m.modelSelection.providerId} · {m.modelSelection.model}
                          </p>
                        )}
                      </>
                    ) : ["QUEUED", "RUNNING"].includes(m.status) &&
                      liveText[m.id]?.text ? (
                      <ChatMarkdown text={liveText[m.id]!.text} streaming />
                    ) : ["QUEUED", "RUNNING"].includes(m.status) ? (
                      <p className="chat-thinking" role="status">
                        {m.text || "思考中…"}
                      </p>
                    ) : (
                      <ChatMarkdown text={m.text} />
                    )}
                    {m.role === "assistant" &&
                      m.status === "COMPLETED" &&
                      m.intent?.goals.some(
                        (goal) => goal.type === "SELF_AS2_CONFIG"
                      ) &&
                      m.execution?.steps.some(
                        (step) =>
                          step.tool === "get_self_as2_config" &&
                          step.outcome?.data?.configured === true
                      ) && (
                        <Button
                          size="sm"
                          variant="outline"
                          className="mt-3"
                          onClick={() =>
                            void action.run(
                              downloadCertificate,
                              "公钥证书已下载"
                            )
                          }
                        >
                          下载本方公钥证书
                        </Button>
                      )}
                    {m.role === "assistant" &&
                      ["QUEUED", "RUNNING"].includes(m.status) && (
                        <Button
                          size="sm"
                          variant="outline"
                          className="mt-3"
                          disabled={action.busy}
                          onClick={() =>
                            void action.run(async () => {
                              await agentApi.cancel(conversation, m.id)
                              messages.refresh()
                            }, "已停止执行")
                          }
                        >
                          停止执行
                        </Button>
                      )}
                    {m.role === "assistant" &&
                      [
                        "ERROR",
                        "TIMEOUT",
                        "LIMIT_REACHED",
                        "CANCELLED",
                      ].includes(m.status) &&
                      ![
                        "TASK_INPUT_REQUIRED",
                        "REPLAN_LIMIT",
                        "PARTIAL_PLAN",
                        "INSUFFICIENT_EVIDENCE",
                        "TOOL_REVIEW_REQUIRED",
                        "INPUT_BINDING_UNAVAILABLE",
                        "SEARCH_NOT_USED",
                        "REPEATED_CALL",
                      ].includes(m.execution?.stopReason ?? "") && (
                        <AgentResumeControl
                          conversation={conversation}
                          messageId={m.id}
                          revision={lastMessage?.id + ":" + lastMessage?.status}
                          disabled={!!pending || action.busy}
                          onStarted={() => messages.refresh()}
                        />
                      )}
                    {m.references.length > 0 && (
                      <div className="chat-references">
                        {m.references.map((ref) =>
                          safeChatUrl(ref.url) ? (
                            <a
                              key={ref.url}
                              href={safeChatUrl(ref.url)}
                              target={
                                /^https?:/.test(ref.url) ? "_blank" : undefined
                              }
                              rel="noopener noreferrer"
                            >
                              {ref.label} ↗
                            </a>
                          ) : (
                            <span key={ref.url}>{ref.label}</span>
                          )
                        )}
                      </div>
                    )}
                    {m.actionCards && m.actionCards.length > 0 && (
                      <div
                        className="chat-action-cards"
                        aria-label="可执行操作卡片"
                      >
                        {m.actionCards
                          .filter((card) =>
                            /^#\/[a-z0-9-]+(?:[?&][^#\s]*)?$/i.test(
                              card.targetHash || ""
                            )
                          )
                          .map((card) => (
                            <div
                              key={card.id}
                              className={`chat-action-card is-${(card.severity || "INFO").toLowerCase()}`}
                            >
                              <div className="chat-action-card-head">
                                <span className="chat-action-card-badge">
                                  {card.severity === "CRITICAL"
                                    ? "高优先级处置"
                                    : card.severity === "WARN"
                                      ? "建议核查"
                                      : card.severity === "ACTION"
                                        ? "推荐操作"
                                        : "直达页面"}
                                </span>
                                {card.partnerCode && (
                                  <span className="chat-action-card-meta">
                                    {card.partnerCode}
                                    {card.docType ? ` · ${card.docType}` : ""}
                                  </span>
                                )}
                              </div>
                              <div className="chat-action-card-title">
                                {card.title}
                              </div>
                              {card.summary && (
                                <p className="chat-action-card-summary">
                                  {card.summary}
                                </p>
                              )}
                              <a
                                className="chat-action-card-link"
                                href={card.targetHash}
                                onClick={(e) => {
                                  e.preventDefault()
                                  location.hash = card.targetHash.replace(
                                    /^#/,
                                    ""
                                  )
                                }}
                              >
                                {card.actionLabel || "立即前往 →"}
                              </a>
                            </div>
                          ))}
                      </div>
                    )}
                    {m.planId && (
                      <PlanCard
                        id={m.planId}
                        revision={lastMessage?.id + ":" + lastMessage?.status}
                        onUpdated={() => messages.refresh()}
                      />
                    )}
                  </div>
                  {m.text && !["QUEUED", "RUNNING"].includes(m.status) && (
                    <div className="chat-turn-actions">
                      <ChatCopy text={m.text} label="复制消息" />
                    </div>
                  )}
                </article>
              ))
            ) : (
              <div className="chat-welcome">
                <span className="chat-welcome-mark">E</span>
                <h3>今天有什么需要帮忙的？</h3>
                <p>从订单查询开始，或一起完善伙伴配置。</p>
                <div className="chat-suggestions">
                  {suggestions.map(([label, prompt]) => (
                    <button
                      key={prompt}
                      onClick={() => {
                        setText(prompt)
                        requestAnimationFrame(() => input.current?.focus())
                      }}
                    >
                      <strong>
                        {label}
                        <span>↗</span>
                      </strong>
                      <span>{prompt}</span>
                    </button>
                  ))}
                </div>
                <small>新配置先生成草稿，确认保存后仍保持停用。</small>
              </div>
            )}
          </div>
        </div>
        <div className="chat-composer-area">
          {!taskState.loading &&
            taskState.data?.conversationId === conversation && (
              <AgentTaskStatePanel
                state={taskState.data.state}
                disabled={!!pending || action.busy}
                onPrompt={(value) => {
                  setText(value)
                  requestAnimationFrame(() => input.current?.focus())
                }}
              />
            )}
          <Feedback error={taskState.error} />
          {away && (
            <button
              className="chat-jump"
              onClick={() => {
                follow.current = true
                setAway(false)
                if (scroll.current)
                  scroll.current.scrollTop = scroll.current.scrollHeight
              }}
            >
              ↓ 回到最新消息
            </button>
          )}
          <form
            className="chat-composer"
            onSubmit={(e) => {
              e.preventDefault()
              submit()
            }}
          >
            <div className="chat-composer-tools">
              <Choice
                ariaLabel="选择对话模型"
                value={selectedModel}
                options={[["", defaultLabel], ...modelOptions.map(({ key, label }): [string, string] => [key, label])]}
                onChange={setSelectedModel}
              />
              <button
                type="button"
                className={"chat-search-toggle" + (webSearch ? " is-active" : "")}
                aria-pressed={webSearch}
                onClick={() => setWebSearch((value) => !value)}
                title="开启后持续用于后续消息，点击可关闭"
              >
                ⌕ 网页搜索{webSearch ? " · 已开启" : ""}
              </button>
              <div className="chat-format-tools">
                <button
                  type="button"
                  title="代码块"
                  aria-label="插入代码块"
                  onClick={() => insert("\n```\n", "\n```", "粘贴报文或代码")}
                >
                  〈/〉
                </button>
              </div>
            </div>
            <Textarea
              ref={input}
              aria-label="AI对话输入"
              value={text}
              maxLength={4000}
              onChange={(e) => setText(e.target.value)}
              onKeyDown={(e) => {
                if (
                  e.key === "Enter" &&
                  !e.shiftKey &&
                  !e.nativeEvent.isComposing &&
                  e.nativeEvent.keyCode !== 229
                ) {
                  e.preventDefault()
                  submit()
                }
              }}
              placeholder="发送消息，报文和代码会按原样显示…"
            />
            <div className="chat-composer-footer">
              <span>
                {pending
                  ? "可继续发送，助手会按顺序回复 · Shift + Enter 换行"
                  : "Shift + Enter 换行"}
                <span className="chat-count">{text.length} / 4000</span>
              </span>
              <Button type="submit" disabled={action.busy || !text.trim()}>
                发送
                <span aria-hidden="true">↑</span>
              </Button>
            </div>
          </form>
          <p className="chat-disclaimer">
            AI 回复仅供参考，配置草稿需确认后保存
          </p>
        </div>
      </section>
    </div>
  )
}
function partnerFieldLabel(key: string) {
  const labels: Record<string, string> = {
    partnerCode: "伙伴编码",
    partnerName: "伙伴名称",
    as2Id: "对方 AS2 ID",
    selfAs2Id: "本方 AS2 ID",
    as2Url: "对方接收 URL",
    certificate: "公钥证书",
    signAlgorithm: "签名算法",
    encryptAlgorithm: "加密算法",
    compress: "是否压缩",
    mdnMode: "MDN 回执模式",
    mdnSigned: "MDN 是否签名",
    isaId: "对方 ISA ID",
    selfIsaId: "本方 ISA ID",
    gsId: "对方 GS ID",
    selfGsId: "本方 GS ID",
  }
  return labels[key] ?? key
}

function draftChoice(key: string) {
  const choices: Record<string, [string, string][]> = {
    signAlgorithm: [["SHA-256", "SHA-256"], ["SHA-384", "SHA-384"], ["SHA-512", "SHA-512"]],
    encryptAlgorithm: [["AES256_CBC", "AES256_CBC"], ["AES128_CBC", "AES128_CBC"]],
    compress: [["true", "压缩"], ["false", "不压缩"]],
    mdnMode: [["SYNC", "SYNC 同步"], ["ASYNC", "ASYNC 异步"], ["NONE", "NONE 不要求回执"]],
    mdnSigned: [["true", "签名"], ["false", "不签名"]],
  }
  return choices[key]
}

function partnerFieldHint(key: string) {
  const hints: Record<string, string> = {
    partnerCode: "本系统里这家分销商的唯一编码，例如 DIST_TEST",
    partnerName: "页面上显示的名称，例如 测试分销商",
    as2Id: "对方的 AS2 ID",
    selfAs2Id: "本方 AS2 ID。请先在 EDI 设置中配置本方身份",
    as2Url: "对方的 AS2 接收地址",
    signAlgorithm: "填 SHA-256、SHA-384 或 SHA-512",
    encryptAlgorithm: "填 AES256_CBC 或 AES128_CBC",
    compress: "发送前是否压缩报文：压缩或不压缩",
    mdnMode: "SYNC 同步、ASYNC 异步，或 NONE 不要求回执",
    mdnSigned: "签名或不签名",
  }
  return hints[key] ?? "请按对方资料补充"
}

function PlanCard({
  id,
  revision,
  onUpdated,
}: {
  id: string
  revision: string
  onUpdated: () => void
}) {
  const plan = useRemote(id + ":" + revision, () => workbenchApi.plan(id)),
    action = useAction()
  const [draftValues, setDraftValues] = useState<Record<string, string>>({})
  if (!plan.data) return <Feedback error={plan.error} />
  const p = plan.data,
    code = String(p.fields.partnerCode || ""),
    test = p.kind === "AS2_TEST"
  const saveDraftFields = () => {
    const fields: Record<string, string | boolean> = {}
    for (const key of p.missing) {
      const raw = draftValues[key]?.trim() ?? ""
      if (!raw) continue
      fields[key] = key === "compress" || key === "mdnSigned" ? raw === "true" : raw
    }
    if (!Object.keys(fields).length) return
    void action.run(async () => {
      try {
        await workbenchApi.supplement(id, fields)
        setDraftValues({})
      } finally {
        plan.refresh()
        onUpdated()
      }
    }, "已写入本轮草稿")
  }
  return (
    <section className="mt-4 rounded border p-4">
      <div className="flex justify-between">
        <h3 className="font-semibold">
          {test
            ? "AS2 连通性测试"
            : p.kind === "PARTNER"
              ? "交易伙伴草稿"
              : "850工作流草稿"}
        </h3>
        <span className="text-xs">{p.status}</span>
      </div>
      <dl className="mt-4 grid gap-3 sm:grid-cols-2">
        {Object.entries(p.fields).map(([k, v]) => (
          <div key={k} className="min-w-0">
            <dt className="text-xs text-muted-foreground">{partnerFieldLabel(k)}</dt>
            <dd className="text-sm break-all">{String(v)}</dd>
          </div>
        ))}
      </dl>
      {p.missing.length > 0 && p.kind === "PARTNER" && p.status === "DRAFT" && (
        <form
          className="mt-4 grid gap-3"
          onSubmit={(event) => {
            event.preventDefault()
            saveDraftFields()
          }}
        >
          <p className="text-sm text-amber-700">待补充，填写后写入本轮草稿：</p>
          {p.missing.map((key) => (
            <label key={key} className="text-sm">
              <span className="font-medium">{partnerFieldLabel(key)}</span>
              <span className="mt-1 block text-xs text-muted-foreground">{partnerFieldHint(key)}</span>
              {draftChoice(key) ? (
                <select
                  aria-label={partnerFieldLabel(key)}
                  className="mt-1 h-9 w-full rounded border bg-background px-2"
                  value={draftValues[key] ?? ""}
                  onChange={(event) =>
                    setDraftValues((current) => ({ ...current, [key]: event.target.value }))
                  }
                >
                  <option value="">请选择</option>
                  {draftChoice(key)!.map(([value, label]) => (
                    <option key={value} value={value}>{label}</option>
                  ))}
                </select>
              ) : (
                <input
                  aria-label={partnerFieldLabel(key)}
                  className="mt-1 h-9 w-full rounded border bg-background px-2"
                  value={draftValues[key] ?? ""}
                  maxLength={key === "as2Url" ? 300 : 80}
                  onChange={(event) =>
                    setDraftValues((current) => ({ ...current, [key]: event.target.value }))
                  }
                />
              )}
            </label>
          ))}
          <div>
            <Button type="submit" size="sm" disabled={action.busy}>
              写入本轮草稿
            </Button>
          </div>
        </form>
      )}
      {p.missing.length > 0 && p.kind !== "PARTNER" && (
        <div className="mt-4 text-sm text-amber-700">
          <p>待补充：</p>
          <ul className="mt-2 list-disc space-y-1 pl-5">
            {p.missing.map((key) => (
              <li key={key}>{partnerFieldLabel(key)}：{partnerFieldHint(key)}</li>
            ))}
          </ul>
        </div>
      )}
      <p className="mt-4 text-sm text-muted-foreground">{p.detail}</p>
      <Feedback error={action.error} />
      <div className="mt-4 flex gap-3">
        {p.status === "DRAFT" && (
          <Button
            disabled={action.busy || !!p.missing.length}
            onClick={() =>
              void action.run(
                async () => {
                  try {
                    await workbenchApi.apply(id)
                  } finally {
                    plan.refresh()
                  }
                },
                test ? "测试报文已发送" : "草稿已保存，配置保持停用",
                { toast: true }
              )
            }
          >
            {test ? "确认发送测试报文" : "确认保存（保持停用）"}
          </Button>
        )}
        {test && p.status !== "DRAFT" && (
          <a href={"#/messages?partner=" + encodeURIComponent(code)}>
            查看通信记录 →
          </a>
        )}
        {!test && p.status === "APPLIED" && (
          <a href={"#/partners?partner=" + encodeURIComponent(code)}>
            打开伙伴配置，上传证书并核对启用 →
          </a>
        )}
      </div>
    </section>
  )
}
