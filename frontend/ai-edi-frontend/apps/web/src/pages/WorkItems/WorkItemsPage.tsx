import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
  type KeyboardEvent as ReactKeyboardEvent,
} from "react"
import { Button } from "@workspace/ui/components/button"
import { usePrincipal } from "@/hooks/usePrincipal"
import { ApiError, authStore, errorMessage } from "@/services/api"
import { partnersApi } from "@/services/edi"
import {
  CANONICAL_EVIDENCE_LAYERS,
  SOURCE_TYPE_LABELS,
  WORK_ITEM_STATUS_LABELS,
  WorkItemCommandError,
  buildWorkItemsHash,
  createIdempotencyKey,
  isSafeActionHref,
  mergeWorkItems,
  normalizeEvidenceLayers,
  normalizeWorkItemView,
  resolveWorkItem,
  workItemsApi,
  type AllowedCommand,
  type EvidenceLayerState,
  type ResolutionOutcome,
  type WorkItemCounts,
  type WorkItemDetail,
  type WorkItemPage,
  type WorkItemSummary,
  type WorkItemView,
} from "@/services/workItems"
import type { Partner } from "@/types/edi"

const VIEW_OPTIONS: [WorkItemView, string, keyof WorkItemCounts | null][] = [
  ["all", "全部", "open"],
  ["mine", "指派给我", "mine"],
  ["unclaimed", "未认领", "unclaimed"],
  ["expiring", "即将到期", "expiring"],
]

const SOURCE_OPTIONS: [string, string][] = [
  ["", "全部来源"],
  ["EXCEPTION", "异常工单"],
  ["RISK_850", "850 风控"],
  ["GATE_846", "846 门禁"],
  ["LATE_RECEIPT", "迟到回执"],
  ["RECONCILE_DIFF", "对账差异"],
  ["CERT_EXPIRY", "证书到期"],
]

const STATUS_OPTIONS: [string, string][] = [
  ["ACTIVE", "未关闭（默认）"],
  ["OPEN", "待处理"],
  ["IN_PROGRESS", "处理中"],
  ["RESOLVED", "已解决"],
  ["IGNORED", "已忽略"],
  ["ALL", "全部状态"],
]

const STATE_META: Record<
  EvidenceLayerState,
  { symbol: string; label: string; chipClass: string; nodeClass: string }
> = {
  VERIFIED: {
    symbol: "✓",
    label: "已核实",
    chipClass: "wi-state-verified",
    nodeClass: "is-verified",
  },
  PENDING: {
    symbol: "◷",
    label: "待确认",
    chipClass: "wi-state-pending",
    nodeClass: "is-pending",
  },
  MISSING: {
    symbol: "!",
    label: "缺证",
    chipClass: "wi-state-missing",
    nodeClass: "is-missing",
  },
  UNAVAILABLE: {
    symbol: "△",
    label: "暂不可用",
    chipClass: "wi-state-unavailable",
    nodeClass: "is-unavailable",
  },
  REJECTED: {
    symbol: "✕",
    label: "明确拒绝",
    chipClass: "wi-state-rejected",
    nodeClass: "is-rejected",
  },
  NOT_APPLICABLE: {
    symbol: "–",
    label: "不适用",
    chipClass: "wi-state-not-applicable",
    nodeClass: "is-not-applicable",
  },
}

const tzFormatter = new Intl.DateTimeFormat("zh-CN", {
  timeZone: "Asia/Shanghai",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
  hour12: false,
})

function formatEpochUtc8(ms: number | null | undefined): string {
  if (!ms || Number.isNaN(ms)) return "无时间记录"
  return `${tzFormatter.format(new Date(ms))} UTC+8`
}

function blockingLayerLabel(key: string | null): string {
  if (!key) return "无明显阻塞"
  return CANONICAL_EVIDENCE_LAYERS.find((l) => l.key === key)?.label || key
}

function riskLabel(rank: number): { text: string; state: EvidenceLayerState } {
  if (rank <= 1) return { text: "高风险", state: "REJECTED" }
  if (rank === 2) return { text: "中风险", state: "PENDING" }
  return { text: "常规", state: "NOT_APPLICABLE" }
}

function hasPageChanged(current: WorkItemPage, next: WorkItemPage): boolean {
  const c1 = current.counts
  const c2 = next.counts
  if (
    c1.open !== c2.open ||
    c1.inProgress !== c2.inProgress ||
    c1.mine !== c2.mine ||
    c1.unclaimed !== c2.unclaimed ||
    c1.expiring !== c2.expiring
  ) {
    return true
  }
  const currentHead = current.items.slice(0, 10)
  const nextHead = next.items.slice(0, 10)
  if (currentHead.length !== nextHead.length) return true
  for (let i = 0; i < currentHead.length; i++) {
    const a = currentHead[i]!
    const b = nextHead[i]!
    if (a.workItemId !== b.workItemId || a.sourceVersion !== b.sourceVersion) {
      return true
    }
  }
  return false
}

function buildCacheKey(
  principalScope: string,
  authRev: number,
  env: string,
  partner: string,
  id: string,
  attemptId: string
): string {
  return `${principalScope}|rev:${authRev}|env:${env}|p:${partner}|id:${id}|att:${attemptId}`
}

export function WorkItemsPage({
  initialId = "",
  initialAttemptId = "",
  initialPartner = "",
  initialView = "all",
  initialSourceType = "",
  initialStatus = "ACTIVE",
}: {
  initialId?: string
  initialAttemptId?: string
  initialPartner?: string
  initialView?: string
  initialSourceType?: string
  initialStatus?: string
}) {
  const principal = usePrincipal()
  const authRev = useSyncExternalStore(authStore.subscribe, authStore.snapshot)
  const principalScope = useMemo(() => {
    const account = principal?.account || "anonymous"
    const scopes = [...(principal?.partnerScopes || [])].sort().join(",")
    return `${account}[${scopes}]`
  }, [principal])

  const [view, setView] = useState<WorkItemView>(() =>
    normalizeWorkItemView(initialView)
  )
  const [partner, setPartner] = useState(initialPartner)
  const [sourceType, setSourceType] = useState(initialSourceType)
  const [status, setStatus] = useState(initialStatus || "ACTIVE")
  const [selectedId, setSelectedId] = useState(initialId)
  const [selectedAttemptId, setSelectedAttemptId] = useState(initialAttemptId)
  const [showDetailPane, setShowDetailPane] = useState(Boolean(initialId))
  const [listReloadTick, setListReloadTick] = useState(0)
  const [detailReloadTick, setDetailReloadTick] = useState(0)
  const bypassDetailCacheRef = useRef(false)

  const [partners, setPartners] = useState<Partner[]>([])
  const [items, setItems] = useState<WorkItemSummary[]>([])
  const [counts, setCounts] = useState<WorkItemCounts>({
    open: 0,
    inProgress: 0,
    mine: 0,
    unclaimed: 0,
    expiring: 0,
  })
  const [asOfMs, setAsOfMs] = useState<number>(0)
  const [nextCursor, setNextCursor] = useState<string | null>(null)
  const [hasMore, setHasMore] = useState(false)
  const [listLoading, setListLoading] = useState(true)
  const [loadingMore, setLoadingMore] = useState(false)
  const [listError, setListError] = useState("")
  const [hasUpdates, setHasUpdates] = useState(false)

  const [detailState, setDetailState] = useState<{
    scopeKey: string
    data: WorkItemDetail | null
    loading: boolean
    error: string
    denied: boolean
  }>({
    scopeKey: "",
    data: null,
    loading: false,
    error: "",
    denied: false,
  })

  // 响应外部路由参数变化（如重新 deep-link 或 rerender 传入新 initialId），避免在 effect 中同步 setState。
  const incomingPropsKey = `${initialId}|${initialAttemptId}|${initialPartner}|${initialView}|${initialSourceType}|${initialStatus}`
  const [syncedPropsKey, setSyncedPropsKey] = useState(incomingPropsKey)
  if (incomingPropsKey !== syncedPropsKey) {
    setSyncedPropsKey(incomingPropsKey)
    setView(normalizeWorkItemView(initialView))
    setPartner(initialPartner)
    setSourceType(initialSourceType)
    setStatus(initialStatus || "ACTIVE")
    setSelectedId(initialId)
    setSelectedAttemptId(initialAttemptId)
    setShowDetailPane(Boolean(initialId))
  }

  // 缓存键绑定登录态、权限范围、伙伴与尝试 ID，渲染层按 scopeKey 强隔离，杜绝旧伙伴详情闪烁。
  const activeScopeKey = `${principalScope}|rev:${authRev}|p:${partner}|id:${selectedId}|att:${selectedAttemptId}`
  const detail =
    selectedId && detailState.scopeKey === activeScopeKey ? detailState.data : null
  const detailLoading =
    Boolean(selectedId) &&
    (detailState.scopeKey !== activeScopeKey || detailState.loading)
  const detailError =
    selectedId && detailState.scopeKey === activeScopeKey ? detailState.error : ""
  const detailDenied =
    selectedId && detailState.scopeKey === activeScopeKey ? detailState.denied : false

  const detailCacheRef = useRef(new Map<string, WorkItemDetail>())
  const baselinePageRef = useRef<WorkItemPage | null>(null)
  const listAbortRef = useRef<AbortController | null>(null)
  const loadMoreAbortRef = useRef<AbortController | null>(null)
  const detailAbortRef = useRef<AbortController | null>(null)
  const queuePaneRef = useRef<HTMLDivElement>(null)
  const savedScrollTopRef = useRef(0)
  const lastFocusedRowIdRef = useRef(initialId)
  const rowRefs = useRef(new Map<string, HTMLButtonElement | null>())
  const detailHeadingRef = useRef<HTMLHeadingElement>(null)
  const shouldFocusHeadingRef = useRef(false)
  const cacheNamespaceRef = useRef(`${principalScope}|rev:${authRev}|p:${partner}`)
  const commandAbortRef = useRef<AbortController | null>(null)
  const commandGenRef = useRef(0)
  const commandIntentKeyRef = useRef<{ fingerprint: string; key: string } | null>(null)
  const commandBtnRefs = useRef(new Map<ResolutionOutcome, HTMLButtonElement | null>())

  // 命令状态按主体/认证修订号/伙伴/待办 ID 强隔离，防止切换伙伴后旧反馈残留。
  const commandScopeKey = `${principalScope}|rev:${authRev}|p:${partner}|id:${selectedId}`
  const [commandState, setCommandState] = useState<{
    scopeKey: string
    pendingOutcome: ResolutionOutcome | null
    note: string
    submitting: boolean
    notice: string
    error: string
    errorKind: "conflict" | "stale" | "transient" | "fatal" | null
  }>({
    scopeKey: "",
    pendingOutcome: null,
    note: "",
    submitting: false,
    notice: "",
    error: "",
    errorKind: null,
  })
  const scopedCommand =
    commandState.scopeKey === commandScopeKey
      ? commandState
      : {
          scopeKey: commandScopeKey,
          pendingOutcome: null,
          note: "",
          submitting: false,
          notice: "",
          error: "",
          errorKind: null,
        }

  const clearDetailCache = useCallback(() => {
    detailAbortRef.current?.abort()
    detailCacheRef.current.clear()
  }, [])

  // 登录主体、权限范围、令牌、伙伴或当前待办变更时，丢弃旧界面上的在途响应（不假定服务端已取消执行）。
  useEffect(() => {
    const scope = commandScopeKey
    return () => {
      if (scope) {
        commandGenRef.current += 1
        commandAbortRef.current?.abort()
        commandAbortRef.current = null
        commandIntentKeyRef.current = null
      }
    }
  }, [commandScopeKey])

  // 登录主体、权限范围、令牌或伙伴筛选变更时立即清理详情缓存与基线快照。
  useEffect(() => {
    const nextNamespace = `${principalScope}|rev:${authRev}|p:${partner}`
    if (cacheNamespaceRef.current !== nextNamespace) {
      cacheNamespaceRef.current = nextNamespace
      clearDetailCache()
      baselinePageRef.current = null
    }
  }, [principalScope, authRev, partner, clearDetailCache])

  useEffect(() => {
    let active = true
    partnersApi
      .list()
      .then((list) => {
        if (active && Array.isArray(list)) setPartners(list)
      })
      .catch(() => {
        // 伙伴字典失败不阻塞主队列渲染，筛选器仍保留当前授权默认项。
      })
    return () => {
      active = false
    }
  }, [principalScope, authRev])

  const syncHash = useCallback(
    (next: {
      view?: WorkItemView
      partner?: string
      sourceType?: string
      status?: string
      id?: string
      attemptId?: string
    }) => {
      window.location.hash = buildWorkItemsHash({
        view: next.view ?? view,
        partner: next.partner ?? partner,
        sourceType: next.sourceType ?? sourceType,
        status: next.status ?? status,
        id: next.id ?? selectedId,
        attemptId: next.attemptId ?? selectedAttemptId,
      }).replace(/^#/, "")
    },
    [view, partner, sourceType, status, selectedId, selectedAttemptId]
  )

  const loadMore = useCallback(
    async (cursor: string) => {
      if (!cursor || loadingMore) return
      // 中止上一次分页请求并追踪到 ref，确保切换筛选/伙伴/主体或卸载时旧响应绝不混入当前列表。
      loadMoreAbortRef.current?.abort()
      const controller = new AbortController()
      loadMoreAbortRef.current = controller
      setLoadingMore(true)
      try {
        const page = await workItemsApi.list(
          {
            view,
            partner,
            sourceType,
            status,
            cursor,
            limit: 50,
          },
          controller.signal
        )
        if (controller.signal.aborted) return
        setItems((prev) => mergeWorkItems(prev, page.items))
        setCounts(page.counts)
        setAsOfMs(page.asOfMs)
        setNextCursor(page.nextCursor)
        setHasMore(page.hasMore)
      } catch (e) {
        if (controller.signal.aborted) return
        setListError(errorMessage(e))
      } finally {
        if (loadMoreAbortRef.current === controller) {
          loadMoreAbortRef.current = null
        }
        if (!controller.signal.aborted) setLoadingMore(false)
      }
    },
    [view, partner, sourceType, status, loadingMore]
  )

  const refreshList = useCallback(() => {
    setListReloadTick((t) => t + 1)
  }, [])

  // 首屏与筛选变更拉取列表：异步调度避免 effect 内同步触发 setState，同时中止任何在途 loadMore。
  useEffect(() => {
    loadMoreAbortRef.current?.abort()
    loadMoreAbortRef.current = null
    const controller = new AbortController()
    listAbortRef.current?.abort()
    listAbortRef.current = controller
    void Promise.resolve().then(async () => {
      if (controller.signal.aborted) return
      setLoadingMore(false)
      setListLoading(true)
      setListError("")
      try {
        const page = await workItemsApi.list(
          {
            view,
            partner,
            sourceType,
            status,
            limit: 50,
          },
          controller.signal
        )
        if (controller.signal.aborted) return
        baselinePageRef.current = page
        setItems(mergeWorkItems([], page.items))
        setCounts(page.counts)
        setAsOfMs(page.asOfMs)
        setNextCursor(page.nextCursor)
        setHasMore(page.hasMore)
        setHasUpdates(false)
      } catch (e) {
        if (controller.signal.aborted) return
        setListError(errorMessage(e))
        setItems([])
        setHasMore(false)
        setNextCursor(null)
      } finally {
        if (!controller.signal.aborted) setListLoading(false)
      }
    })
    return () => {
      controller.abort()
      loadMoreAbortRef.current?.abort()
      loadMoreAbortRef.current = null
    }
  }, [view, partner, sourceType, status, principalScope, authRev, listReloadTick])

  // 后台变更探测：检测到计数或版本变动时仅显示提示条，绝不自动替换用户正在核对的证据。
  useEffect(() => {
    const timer = window.setInterval(() => {
      if (document.visibilityState === "hidden" || listLoading || !baselinePageRef.current) {
        return
      }
      workItemsApi
        .list({ view, partner, sourceType, status, limit: 50 })
        .then((fresh) => {
          if (baselinePageRef.current && hasPageChanged(baselinePageRef.current, fresh)) {
            setHasUpdates(true)
          }
        })
        .catch(() => {
          // 后台探测失败静默跳过，避免打扰当前核对。
        })
    }, 30000)
    return () => window.clearInterval(timer)
  }, [view, partner, sourceType, status, listLoading])

  const refreshDetail = useCallback(() => {
    bypassDetailCacheRef.current = true
    setDetailReloadTick((t) => t + 1)
  }, [])

  const handleOpenCommand = (cmd: AllowedCommand) => {
    commandIntentKeyRef.current = null
    setCommandState({
      scopeKey: commandScopeKey,
      pendingOutcome: cmd.outcome,
      note:
        scopedCommand.pendingOutcome === cmd.outcome ? scopedCommand.note : "",
      submitting: false,
      notice: "",
      error: "",
      errorKind: null,
    })
  }

  const handleCancelCommand = () => {
    const outcome = scopedCommand.pendingOutcome
    commandIntentKeyRef.current = null
    setCommandState({
      scopeKey: commandScopeKey,
      pendingOutcome: null,
      note: "",
      submitting: false,
      notice: "",
      error: "",
      errorKind: null,
    })
    if (outcome) {
      requestAnimationFrame(() => commandBtnRefs.current.get(outcome)?.focus())
    }
  }

  const handleRefreshAfterConflict = () => {
    // 412 刷新后强制换发新幂等键，但保留用户已输入的核对依据以免丢失。
    commandIntentKeyRef.current = null
    setCommandState((prev) =>
      prev.scopeKey === commandScopeKey
        ? { ...prev, error: "", errorKind: null, notice: "" }
        : prev
    )
    refreshDetail()
  }

  const handleConfirmCommand = async (cmd: AllowedCommand) => {
    if (!detail || !selectedId || scopedCommand.submitting) return
    const trimmedNote = scopedCommand.note.trim()
    if (trimmedNote.length === 0 || scopedCommand.note.length > 500) {
      setCommandState({
        ...scopedCommand,
        scopeKey: commandScopeKey,
        error: "请填写 1 至 500 字的核对依据后再确认执行。",
        errorKind: "fatal",
      })
      return
    }
    const attemptId = selectedAttemptId || detail.attemptId || ""
    const fingerprint = `${commandScopeKey}|v:${detail.item.sourceVersion}|o:${cmd.outcome}|n:${trimmedNote}|a:${attemptId}`
    // 同一确认意图（尤其瞬态超时/网络故障重试）严格复用同一 Idempotency-Key。
    const idempotencyKey =
      commandIntentKeyRef.current?.fingerprint === fingerprint
        ? commandIntentKeyRef.current.key
        : createIdempotencyKey()
    commandIntentKeyRef.current = { fingerprint, key: idempotencyKey }

    commandAbortRef.current?.abort()
    const controller = new AbortController()
    commandAbortRef.current = controller
    const myGen = ++commandGenRef.current
    const myScopeKey = commandScopeKey
    const myActiveScopeKey = activeScopeKey

    setCommandState({
      ...scopedCommand,
      scopeKey: myScopeKey,
      submitting: true,
      notice: "",
      error: "",
      errorKind: null,
    })

    try {
      const result = await resolveWorkItem(
        selectedId,
        {
          outcome: cmd.outcome,
          note: trimmedNote,
          ...(attemptId ? { attemptId } : {}),
        },
        {
          idempotencyKey,
          ifMatchVersion: detail.item.sourceVersion,
          signal: controller.signal,
        }
      )
      if (controller.signal.aborted || myGen !== commandGenRef.current) return
      commandIntentKeyRef.current = null
      const summaryText = result.idempotentReplay
        ? `已按幂等结果返回：${result.message || "核对已完成"}`
        : result.message || "核对已完成"
      setCommandState({
        scopeKey: myScopeKey,
        pendingOutcome: null,
        note: "",
        submitting: false,
        notice: summaryText,
        error: "",
        errorKind: null,
      })
      refreshDetail()
      refreshList()
    } catch (e) {
      if (controller.signal.aborted || myGen !== commandGenRef.current) return
      const err =
        e instanceof WorkItemCommandError
          ? e
          : new WorkItemCommandError(errorMessage(e))
      if (err.status === 404 || err.status === 403) {
        commandIntentKeyRef.current = null
        clearDetailCache()
        setDetailState({
          scopeKey: myActiveScopeKey,
          data: null,
          loading: false,
          error: "无法访问该待办或已不存在（请确认当前伙伴范围权限）",
          denied: true,
        })
        setCommandState({
          scopeKey: myScopeKey,
          pendingOutcome: null,
          note: "",
          submitting: false,
          notice: "",
          error: "",
          errorKind: null,
        })
        return
      }
      if (err.status === 412) {
        // 版本冲突保留用户输入的核对依据，提示刷新最新证据后再提交。
        commandIntentKeyRef.current = null
        setCommandState({
          ...scopedCommand,
          scopeKey: myScopeKey,
          submitting: false,
          notice: "",
          error: "该待办已被他人更新，请刷新后重新核对。",
          errorKind: "stale",
        })
        return
      }
      if (err.status === 409) {
        // 摘要或状态冲突时清除幂等键，避免下次有意重新提交仍复用旧键。
        commandIntentKeyRef.current = null
        setCommandState({
          ...scopedCommand,
          scopeKey: myScopeKey,
          submitting: false,
          notice: "",
          error: err.message || "当前状态或请求摘要冲突，请刷新后重试。",
          errorKind: "conflict",
        })
        return
      }
      if (err.transient) {
        // 瞬态/超时故障保留原幂等键，确保用户直接重试安全幂等。
        setCommandState({
          ...scopedCommand,
          scopeKey: myScopeKey,
          submitting: false,
          notice: "",
          error: `${err.message || "网络异常或请求超时"}（重试将沿用同一幂等键，可安全重新提交）`,
          errorKind: "transient",
        })
        return
      }
      commandIntentKeyRef.current = null
      setCommandState({
        ...scopedCommand,
        scopeKey: myScopeKey,
        submitting: false,
        notice: "",
        error: err.message || "提交被拒绝，请检查输入后重试。",
        errorKind: "fatal",
      })
    } finally {
      if (commandAbortRef.current === controller) {
        commandAbortRef.current = null
      }
    }
  }

  // 读取 7 层证据详情：缓存键绑定主体、认证修订号、伙伴与尝试 ID。
  useEffect(() => {
    if (!selectedId) return
    const controller = new AbortController()
    detailAbortRef.current?.abort()
    detailAbortRef.current = controller
    const cacheKey = buildCacheKey(
      principalScope,
      authRev,
      "default",
      partner,
      selectedId,
      selectedAttemptId
    )
    const bypass = bypassDetailCacheRef.current
    bypassDetailCacheRef.current = false
    void Promise.resolve().then(async () => {
      if (controller.signal.aborted) return
      if (!bypass && detailCacheRef.current.has(cacheKey)) {
        const cached = detailCacheRef.current.get(cacheKey)!
        setDetailState({
          scopeKey: activeScopeKey,
          data: cached,
          loading: false,
          error: "",
          denied: false,
        })
        if (shouldFocusHeadingRef.current) {
          shouldFocusHeadingRef.current = false
          requestAnimationFrame(() => detailHeadingRef.current?.focus())
        }
        return
      }
      setDetailState({
        scopeKey: activeScopeKey,
        data: null,
        loading: true,
        error: "",
        denied: false,
      })
      try {
        const data = await workItemsApi.detail(
          selectedId,
          selectedAttemptId,
          controller.signal
        )
        if (controller.signal.aborted) return
        // 二次防御：切换伙伴后若仍有不一致结果，拒绝展示旧伙伴详情。
        if (partner && data.item.partnerCode !== partner) {
          detailCacheRef.current.delete(cacheKey)
          setDetailState({
            scopeKey: activeScopeKey,
            data: null,
            loading: false,
            error: "无法访问该待办或已不存在（请确认当前伙伴范围权限）",
            denied: true,
          })
          return
        }
        const scopedKey = buildCacheKey(
          principalScope,
          authRev,
          data.item.environment || "default",
          partner,
          selectedId,
          selectedAttemptId
        )
        detailCacheRef.current.set(cacheKey, data)
        detailCacheRef.current.set(scopedKey, data)
        setDetailState({
          scopeKey: activeScopeKey,
          data,
          loading: false,
          error: "",
          denied: false,
        })
        if (shouldFocusHeadingRef.current) {
          shouldFocusHeadingRef.current = false
          requestAnimationFrame(() => detailHeadingRef.current?.focus())
        }
      } catch (e) {
        if (controller.signal.aborted) return
        detailCacheRef.current.delete(cacheKey)
        if (e instanceof ApiError && (e.status === 403 || e.status === 404)) {
          setDetailState({
            scopeKey: activeScopeKey,
            data: null,
            loading: false,
            error: "无法访问该待办或已不存在（请确认当前伙伴范围权限）",
            denied: true,
          })
        } else {
          setDetailState({
            scopeKey: activeScopeKey,
            data: null,
            loading: false,
            error: errorMessage(e),
            denied: false,
          })
        }
      }
    })
    return () => controller.abort()
  }, [
    selectedId,
    selectedAttemptId,
    partner,
    principalScope,
    authRev,
    activeScopeKey,
    detailReloadTick,
  ])

  const handleSelectItem = (item: WorkItemSummary) => {
    if (queuePaneRef.current) {
      savedScrollTopRef.current = queuePaneRef.current.scrollTop
    }
    lastFocusedRowIdRef.current = item.workItemId
    shouldFocusHeadingRef.current = true
    setSelectedId(item.workItemId)
    setSelectedAttemptId("")
    setShowDetailPane(true)
    syncHash({ id: item.workItemId, attemptId: "" })
  }

  const handleBackToQueue = useCallback(() => {
    setShowDetailPane(false)
    const targetId = lastFocusedRowIdRef.current || selectedId
    requestAnimationFrame(() => {
      if (queuePaneRef.current) {
        queuePaneRef.current.scrollTop = savedScrollTopRef.current
      }
      if (targetId) {
        rowRefs.current.get(targetId)?.focus()
      }
    })
  }, [selectedId])

  const handleQueueKeyDown = (
    event: ReactKeyboardEvent<HTMLButtonElement>,
    index: number
  ) => {
    if (event.key === "ArrowDown" && index < items.length - 1) {
      event.preventDefault()
      const nextItem = items[index + 1]!
      rowRefs.current.get(nextItem.workItemId)?.focus()
    } else if (event.key === "ArrowUp" && index > 0) {
      event.preventDefault()
      const prevItem = items[index - 1]!
      rowRefs.current.get(prevItem.workItemId)?.focus()
    }
  }

  const handlePartnerChange = (nextPartner: string) => {
    clearDetailCache()
    setPartner(nextPartner)
    setSelectedId("")
    setSelectedAttemptId("")
    setShowDetailPane(false)
    syncHash({ partner: nextPartner, id: "", attemptId: "" })
  }

  const handleViewChange = (nextView: WorkItemView) => {
    setView(nextView)
    syncHash({ view: nextView })
  }

  const handleSourceChange = (nextSource: string) => {
    setSourceType(nextSource)
    syncHash({ sourceType: nextSource })
  }

  const handleStatusChange = (nextStatus: string) => {
    setStatus(nextStatus)
    syncHash({ status: nextStatus })
  }

  const handleClearFilters = () => {
    clearDetailCache()
    setView("all")
    setPartner("")
    setSourceType("")
    setStatus("ACTIVE")
    setSelectedId("")
    setSelectedAttemptId("")
    setShowDetailPane(false)
    window.location.hash = "/work-items"
  }

  const partnerChoices = useMemo(() => {
    const codes = new Set<string>()
    const opts: [string, string][] = [["", "全部授权伙伴"]]
    for (const p of partners) {
      codes.add(p.partnerCode)
      opts.push([p.partnerCode, `${p.partnerName || p.partnerCode} (${p.partnerCode})`])
    }
    if (partner && !codes.has(partner)) {
      opts.push([partner, partner])
    }
    return opts
  }, [partners, partner])

  const evidenceLayers = useMemo(
    () => normalizeEvidenceLayers(detail?.evidenceLayers),
    [detail?.evidenceLayers]
  )

  const splitClassName =
    "wi-split-shell " + (showDetailPane && selectedId ? "show-detail" : "list-only")

  return (
    <div className="wi-page">
      <header className="wi-header">
        <div>
          <p className="wi-eyebrow">WORKBENCH · UNIFIED QUEUE</p>
          <h1>我的待办</h1>
          <p>
            统一聚合异常、风控、门禁、迟到回执与对账差异 · 7 层事实独立展示，只读核对模式
          </p>
        </div>
        <Button
          variant="outline"
          size="sm"
          onClick={refreshList}
          disabled={listLoading}
        >
          刷新队列
        </Button>
      </header>

      {hasUpdates && (
        <div className="wi-refresh-banner" role="status" aria-live="polite">
          <span>有新变动，刷新以获取最新队列与版本（不会自动切换当前正在查看的证据）。</span>
          <button
            type="button"
            className="wi-link-btn"
            onClick={refreshList}
          >
            刷新
          </button>
        </div>
      )}

      <div className="wi-toolbar">
        <div className="wi-view-tabs" role="tablist" aria-label="待办视图筛选">
          {VIEW_OPTIONS.map(([key, label, countKey]) => (
            <button
              key={key}
              type="button"
              role="tab"
              aria-selected={view === key}
              className={"wi-view-tab" + (view === key ? " active" : "")}
              onClick={() => handleViewChange(key)}
            >
              <span>{label}</span>
              {countKey && (
                <span className="wi-tab-count">{counts[countKey]}</span>
              )}
            </button>
          ))}
        </div>

        <div className="wi-filters">
          <select
            aria-label="交易伙伴筛选"
            className="wi-select"
            value={partner}
            onChange={(e) => handlePartnerChange(e.target.value)}
          >
            {partnerChoices.map(([value, label]) => (
              <option key={value || "__all__"} value={value}>
                {label}
              </option>
            ))}
          </select>

          <select
            aria-label="来源类型筛选"
            className="wi-select"
            value={sourceType}
            onChange={(e) => handleSourceChange(e.target.value)}
          >
            {SOURCE_OPTIONS.map(([value, label]) => (
              <option key={value || "__all__"} value={value}>
                {label}
              </option>
            ))}
          </select>

          <select
            aria-label="处理状态筛选"
            className="wi-select"
            value={status}
            onChange={(e) => handleStatusChange(e.target.value)}
          >
            {STATUS_OPTIONS.map(([value, label]) => (
              <option key={value} value={value}>
                {label}
              </option>
            ))}
          </select>
        </div>
      </div>

      <section className={splitClassName} aria-label="待办队列与证据详情">
        <div
          ref={queuePaneRef}
          className="wi-queue-pane"
          aria-label="待办队列"
        >
          <div className="wi-queue-meta">
            <span>
              已加载 <strong className="wi-mono">{items.length}</strong> 条
            </span>
            <span className="wi-mono">
              {asOfMs ? formatEpochUtc8(asOfMs) : "等待拉取"}
            </span>
          </div>

          {listLoading ? (
            <div className="wi-empty-state">正在加载待办队列…</div>
          ) : listError ? (
            <div className="wi-empty-state" role="alert">
              <strong>暂时无法核对</strong>
              <p>{listError}</p>
              <button
                type="button"
                className="wi-link-btn"
                onClick={refreshList}
              >
                重试
              </button>
            </div>
          ) : items.length === 0 ? (
            <div className="wi-empty-state">
              <strong>当前筛选条件下没有待办</strong>
              <p>可调整伙伴、来源或状态范围，或清空筛选查看全部授权待办。</p>
              <button
                type="button"
                className="wi-link-btn"
                onClick={handleClearFilters}
              >
                清除筛选
              </button>
            </div>
          ) : (
            <>
              <ul className="wi-queue-list">
                {items.map((item, idx) => {
                  const risk = riskLabel(item.riskRank)
                  const riskMeta = STATE_META[risk.state]
                  const selected = selectedId === item.workItemId
                  return (
                    <li key={item.workItemId} className="wi-queue-item">
                      <button
                        ref={(el) => {
                          rowRefs.current.set(item.workItemId, el)
                        }}
                        type="button"
                        className="wi-queue-row"
                        aria-current={selected ? "true" : undefined}
                        onClick={() => handleSelectItem(item)}
                        onKeyDown={(e) => handleQueueKeyDown(e, idx)}
                      >
                        <div className="wi-row-top">
                          <span className="wi-row-ref">
                            {item.businessRef || item.sourceId || item.workItemId}
                          </span>
                          <span className={`wi-state-chip ${riskMeta.chipClass}`}>
                            <span aria-hidden="true">{riskMeta.symbol}</span>
                            <span>{risk.text}</span>
                          </span>
                        </div>
                        <p className="wi-row-summary">{item.summary}</p>
                        <div className="wi-row-foot">
                          <span className="wi-mono">{item.partnerCode}</span>
                          <span>
                            {SOURCE_TYPE_LABELS[item.sourceType] || item.sourceType}
                          </span>
                          <span>
                            {WORK_ITEM_STATUS_LABELS[item.status] || item.status}
                          </span>
                          {item.assignee && <span>@{item.assignee}</span>}
                        </div>
                      </button>
                    </li>
                  )
                })}
              </ul>
              {hasMore && nextCursor && (
                <div className="wi-queue-more">
                  <Button
                    variant="outline"
                    size="sm"
                    disabled={loadingMore}
                    onClick={() => void loadMore(nextCursor)}
                  >
                    {loadingMore ? "加载中…" : "加载更多"}
                  </Button>
                </div>
              )}
            </>
          )}
        </div>

        <div
          className="wi-detail-pane"
          aria-label="待办证据详情"
          onKeyDown={(e) => {
            if (e.key === "Escape" && showDetailPane) {
              e.stopPropagation()
              handleBackToQueue()
            }
          }}
        >
          <button
            type="button"
            className="wi-back-btn"
            onClick={handleBackToQueue}
          >
            ← 返回队列
          </button>

          {!selectedId ? (
            <div className="wi-empty-state">
              <strong>选择一条待办开始核对</strong>
              <p>右侧将依次呈现业务影响、阻塞环节、建议下一步与 7 层独立事实轨迹。</p>
            </div>
          ) : detailLoading ? (
            <div className="wi-empty-state">正在读取 7 层证据轨迹…</div>
          ) : detailError ? (
            <div className="wi-empty-state" role="alert">
              <strong>{detailDenied ? "无法访问该待办" : "暂时无法核对"}</strong>
              <p>{detailError}</p>
              {!detailDenied && (
                <button
                  type="button"
                  className="wi-link-btn"
                  onClick={refreshDetail}
                >
                  重试核对
                </button>
              )}
            </div>
          ) : detail ? (
            <>
              <div className="wi-detail-head">
                <div>
                  <h2 ref={detailHeadingRef} tabIndex={-1}>
                    {detail.item.businessRef || detail.item.workItemId}
                  </h2>
                  <p className="wi-detail-sub">
                    <span className="wi-mono">{detail.item.workItemId}</span>
                    <span className="wi-mono">{detail.item.partnerCode}</span>
                    {detail.item.docType && (
                      <span className="wi-mono">{detail.item.docType}</span>
                    )}
                    <span className="wi-mono">{detail.item.environment}</span>
                    <span className="wi-mono">
                      数据截至 {formatEpochUtc8(detail.asOfMs)}
                    </span>
                  </p>
                </div>
                <Button
                  variant="outline"
                  size="sm"
                  onClick={refreshDetail}
                >
                  刷新证据
                </Button>
              </div>

              <dl className="wi-evidence-grid">
                <div className="wi-evidence-cell">
                  <dt>业务影响</dt>
                  <dd>{detail.businessImpact || "—"}</dd>
                </div>
                <div className="wi-evidence-cell">
                  <dt>阻塞环节</dt>
                  <dd>{blockingLayerLabel(detail.blockingLayer)}</dd>
                </div>
                <div className="wi-evidence-cell">
                  <dt>建议下一步</dt>
                  <dd>{detail.recommendedNextStep || "请人工复核当前证据后决定下一步。"}</dd>
                </div>
              </dl>

              {detail.missingSources.length > 0 && (
                <div className="wi-missing-notice" role="status">
                  <span>
                    以下来源暂时缺证或不可达：{detail.missingSources.join("、")}
                  </span>
                  <button
                    type="button"
                    className="wi-link-btn"
                    onClick={refreshDetail}
                  >
                    重试核对
                  </button>
                </div>
              )}

              <section aria-label="7 层独立事实时间轴">
                <h3 className="wi-section-title">7 层独立事实（互不覆盖）</h3>
                <ol className="wi-timeline">
                  {evidenceLayers.map((layer) => {
                    const meta = STATE_META[layer.state] || STATE_META.UNAVAILABLE
                    const isBlocking = detail.blockingLayer === layer.layer
                    return (
                      <li
                        key={layer.layer}
                        data-layer={layer.layer}
                        data-state={layer.state}
                        className="wi-timeline-row"
                      >
                        <div className="wi-timeline-time">
                          {layer.observedAt
                            ? formatEpochUtc8(layer.observedAt)
                            : "未观测"}
                        </div>
                        <div className="wi-timeline-node-col" aria-hidden="true">
                          <span className={`wi-timeline-node ${meta.nodeClass}`}>
                            {meta.symbol}
                          </span>
                        </div>
                        <div className="wi-timeline-body">
                          <div className="wi-timeline-title">
                            <strong>{layer.label}</strong>
                            <span className={`wi-state-chip ${meta.chipClass}`}>
                              <span aria-hidden="true">{meta.symbol}</span>
                              <span>{meta.label}</span>
                            </span>
                            {isBlocking && (
                              <span className="wi-state-chip wi-state-pending">
                                <span aria-hidden="true">!</span>
                                <span>当前阻塞</span>
                              </span>
                            )}
                          </div>
                          <p className="wi-timeline-desc">
                            {layer.headline}
                            {layer.detail ? ` · ${layer.detail}` : ""}
                          </p>
                          {layer.sourceRef && (
                            <span className="wi-timeline-source">
                              来源引用：{layer.sourceRef}
                            </span>
                          )}
                        </div>
                      </li>
                    )
                  })}
                </ol>
              </section>

              <details className="wi-disclosure">
                <summary>
                  投递尝试明细（{detail.attempts.length} 条）
                  {detail.attemptId ? ` · 当前 ${detail.attemptId}` : ""}
                </summary>
                <div className="wi-disclosure-body">
                  {detail.attempts.length === 0 ? (
                    <p className="muted mt-2">暂无关联投递尝试记录。</p>
                  ) : (
                    <ul className="wi-attempt-list">
                      {detail.attempts.map((att) => {
                        const active =
                          (selectedAttemptId || detail.attemptId) === att.attemptId
                        return (
                          <li key={att.attemptId}>
                            <button
                              type="button"
                              className={"wi-attempt-btn" + (active ? " active" : "")}
                              onClick={() => {
                                setSelectedAttemptId(att.attemptId)
                                syncHash({
                                  id: selectedId,
                                  attemptId: att.attemptId,
                                })
                              }}
                            >
                              <span className="wi-mono">{att.attemptId}</span>
                              <span>{att.status}</span>
                              <span className="wi-mono">
                                {formatEpochUtc8(att.startedAt)}
                              </span>
                              <span>{att.detail || "—"}</span>
                            </button>
                          </li>
                        )
                      })}
                    </ul>
                  )}
                </div>
              </details>

              <section aria-label="安全深链与后续动作">
                <h3 className="wi-section-title">关联跳转与核对动作</h3>
                <div className="wi-actions-row">
                  {detail.allowedActions
                    .filter((a) => !a.enabled || isSafeActionHref(a.href))
                    .map((action) =>
                      action.enabled ? (
                        <a
                          key={action.action}
                          href={action.href}
                          className="wi-action-link"
                        >
                          {action.label}
                        </a>
                      ) : (
                        <span
                          key={action.action}
                          className="wi-action-link is-disabled"
                          title={action.disabledReason || "当前不可用"}
                        >
                          {action.label}
                          {action.disabledReason ? `（${action.disabledReason}）` : ""}
                        </span>
                      )
                    )}
                </div>

                {scopedCommand.notice && (
                  <div className="wi-command-notice" role="status" aria-live="polite">
                    <span>{scopedCommand.notice}</span>
                  </div>
                )}

                {detail.allowedCommands && detail.allowedCommands.length > 0 && (
                  <div className="mt-3">
                    <div className="wi-commands-strip" role="group" aria-label="人工核对命令">
                      {detail.allowedCommands.map((cmd) => (
                        <Button
                          key={cmd.outcome}
                          ref={(el) => {
                            commandBtnRefs.current.set(cmd.outcome, el)
                          }}
                          type="button"
                          size="sm"
                          variant={cmd.danger ? "destructive" : "outline"}
                          disabled={!cmd.enabled || scopedCommand.submitting}
                          title={cmd.disabledReason || undefined}
                          onClick={() => handleOpenCommand(cmd)}
                        >
                          {cmd.label}
                          {!cmd.enabled && cmd.disabledReason
                            ? `（${cmd.disabledReason}）`
                            : ""}
                        </Button>
                      ))}
                    </div>

                    {scopedCommand.pendingOutcome &&
                      (() => {
                        const activeCmd = detail.allowedCommands!.find(
                          (c) => c.outcome === scopedCommand.pendingOutcome
                        )
                        if (!activeCmd) return null
                        const trimmedLen = scopedCommand.note.trim().length
                        const remaining = 500 - scopedCommand.note.length
                        return (
                          <div
                            className="wi-confirm-panel"
                            role="region"
                            aria-label="两步内联确认"
                          >
                            <p className="wi-confirm-summary">
                              即将执行：<strong>{activeCmd.label}</strong>（对象{" "}
                              <span className="wi-mono">
                                {detail.item.businessRef || detail.item.workItemId}
                              </span>
                              ，版本 <span className="wi-mono">v{detail.item.sourceVersion}</span>
                              ）
                            </p>
                            <p className="wi-confirm-boundary">
                              {activeCmd.externalSend
                                ? "注意：此动作可能触发外发，请确认依据完整。"
                                : "仅更新本地核对状态，不触发外发。"}
                            </p>
                            <label
                              className="wi-confirm-label"
                              htmlFor="wi-command-note"
                            >
                              <span>核对依据（必填）</span>
                              <span className="wi-mono">剩余 {remaining} 字</span>
                            </label>
                            <textarea
                              id="wi-command-note"
                              className="wi-confirm-textarea"
                              maxLength={500}
                              value={scopedCommand.note}
                              disabled={scopedCommand.submitting}
                              placeholder="请填写权威收单流水、工单号或人工核对说明（1–500 字）"
                              onChange={(e) => {
                                const value = e.target.value
                                setCommandState((prev) => ({
                                  ...(prev.scopeKey === commandScopeKey
                                    ? prev
                                    : scopedCommand),
                                  scopeKey: commandScopeKey,
                                  note: value,
                                  error:
                                    prev.errorKind === "fatal" ? "" : prev.error,
                                  errorKind:
                                    prev.errorKind === "fatal"
                                      ? null
                                      : prev.errorKind,
                                }))
                              }}
                            />
                            {scopedCommand.error && (
                              <div
                                className={
                                  "wi-command-error" +
                                  (scopedCommand.errorKind === "fatal"
                                    ? " is-danger"
                                    : "")
                                }
                                role="alert"
                              >
                                <span>{scopedCommand.error}</span>
                                {scopedCommand.errorKind === "stale" && (
                                  <button
                                    type="button"
                                    className="wi-link-btn"
                                    onClick={handleRefreshAfterConflict}
                                  >
                                    刷新最新证据
                                  </button>
                                )}
                              </div>
                            )}
                            <div className="wi-confirm-actions">
                              <Button
                                type="button"
                                size="sm"
                                variant={activeCmd.danger ? "destructive" : "default"}
                                disabled={
                                  scopedCommand.submitting ||
                                  trimmedLen === 0 ||
                                  remaining < 0
                                }
                                onClick={() => void handleConfirmCommand(activeCmd)}
                              >
                                {scopedCommand.submitting ? "提交中…" : "确认执行"}
                              </Button>
                              <Button
                                type="button"
                                size="sm"
                                variant="outline"
                                disabled={scopedCommand.submitting}
                                onClick={handleCancelCommand}
                              >
                                取消
                              </Button>
                            </div>
                          </div>
                        )
                      })()}
                  </div>
                )}

                <p className="muted mt-2 text-xs">
                  仅在填写核对依据并点击「确认执行」后提交；本地核对命令绝不触发外发。
                </p>
              </section>
            </>
          ) : null}
        </div>
      </section>
    </div>
  )
}
