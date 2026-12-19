import {
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  useSyncExternalStore,
} from "react"
import { Button } from "@workspace/ui/components/button"
import { usePrincipal } from "@/hooks/usePrincipal"
import { authStore, errorMessage } from "@/services/api"
import { partnersApi } from "@/services/edi"
import {
  CustomReconcileError,
  DIFF_TYPE_LABELS,
  TIME_FIELD_LABELS,
  TRUST_TIER_LABELS,
  classifyCompleteness,
  createIdempotencyKey,
  customReconcileApi,
  parseJsonSampleArray,
  type DiffOutcome,
  type ReconcileDiffItem,
  type ReconcileRunSummary,
  type SchemeDetailResponse,
  type SchemeSummary,
} from "@/services/customReconcile"
import type { Partner } from "@/types/edi"

const DIFF_STATUS_LABELS: Record<string, string> = {
  OPEN: "待核销",
  CONFIRMED: "已确认差异",
  DISMISSED: "已忽略",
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
  if (!ms || Number.isNaN(ms)) return "—"
  return `${tzFormatter.format(new Date(ms))} UTC+8`
}

function formatSnapshot(value: unknown): string {
  if (value === null || value === undefined || value === "") return "无记录"
  if (typeof value === "string") return value
  try {
    return JSON.stringify(value, null, 2)
  } catch {
    return String(value)
  }
}

function diffTypeChipClass(diffType: string): string {
  if (diffType === "MULTI_CANDIDATE" || diffType === "PRELIMINARY_MISSING") {
    return "wi-state-pending"
  }
  if (diffType === "MISSING_EXTERNAL" || diffType === "MISSING_LOCAL") {
    return "wi-state-rejected"
  }
  return "wi-state-missing"
}

function completenessChipClass(tone: "verified" | "warn" | "rejected"): string {
  if (tone === "verified") return "wi-state-verified"
  if (tone === "rejected") return "wi-state-rejected"
  return "wi-state-pending"
}

export function CustomReconcilePage({
  initialPartner = "",
  initialRunId = "",
}: {
  initialPartner?: string
  initialRunId?: string
}) {
  const principal = usePrincipal()
  const authRev = useSyncExternalStore(authStore.subscribe, authStore.snapshot)
  const principalScope = useMemo(() => {
    const account = principal?.account || "anonymous"
    const scopes = [...(principal?.partnerScopes || [])].sort().join(",")
    return `${account}[${scopes}]`
  }, [principal])

  const [partner, setPartner] = useState(initialPartner)
  const [partners, setPartners] = useState<Partner[]>([])
  const [schemes, setSchemes] = useState<SchemeSummary[]>([])
  const [schemesLoading, setSchemesLoading] = useState(true)
  const [schemesError, setSchemesError] = useState("")
  const [selectedSchemeId, setSelectedSchemeId] = useState("")
  const [schemeDetail, setSchemeDetail] = useState<SchemeDetailResponse | null>(
    null
  )

  const [runs, setRuns] = useState<ReconcileRunSummary[]>([])
  const [runsLoading, setRunsLoading] = useState(false)
  const [runsError, setRunsError] = useState("")
  const [selectedRunId, setSelectedRunId] = useState(initialRunId)

  const [diffStatusFilter, setDiffStatusFilter] = useState("")
  const [diffTypeFilter, setDiffTypeFilter] = useState("")
  const [diffs, setDiffs] = useState<ReconcileDiffItem[]>([])
  const [diffsLoading, setDiffsLoading] = useState(false)
  const [diffsError, setDiffsError] = useState("")
  const [diffsDenied, setDiffsDenied] = useState(false)
  const [selectedDiffId, setSelectedDiffId] = useState("")

  // 离线试算（Dry-Run）表单：不接收凭据，不向外部系统发请求。
  const [dryAccount, setDryAccount] = useState("")
  const [dryStart, setDryStart] = useState("2026-12-18T00:00:00Z")
  const [dryEnd, setDryEnd] = useState("2026-12-19T00:00:00Z")
  const [sampleLocalText, setSampleLocalText] = useState("[]")
  const [sampleExternalText, setSampleExternalText] = useState("[]")
  const [dryBusy, setDryBusy] = useState(false)
  const [dryError, setDryError] = useState("")
  const [dryNotice, setDryNotice] = useState("")

  const [reloadTick, setReloadTick] = useState(0)
  const [diffsReloadTick, setDiffsReloadTick] = useState(0)

  const incomingPropsKey = `${initialPartner}|${initialRunId}`
  const [syncedPropsKey, setSyncedPropsKey] = useState(incomingPropsKey)
  if (incomingPropsKey !== syncedPropsKey) {
    setSyncedPropsKey(incomingPropsKey)
    setPartner(initialPartner)
    setSelectedRunId(initialRunId)
    setSelectedDiffId("")
  }

  const commandScopeKey = `${principalScope}|rev:${authRev}|p:${partner}|r:${selectedRunId}|d:${selectedDiffId}`
  const [commandState, setCommandState] = useState<{
    scopeKey: string
    pendingOutcome: DiffOutcome | null
    note: string
    createException: boolean
    submitting: boolean
    notice: string
    error: string
    errorKind: "conflict" | "stale" | "transient" | "fatal" | null
  }>({
    scopeKey: "",
    pendingOutcome: null,
    note: "",
    createException: false,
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
          createException: false,
          submitting: false,
          notice: "",
          error: "",
          errorKind: null,
        }

  const listGenRef = useRef(0)
  const diffGenRef = useRef(0)
  const commandGenRef = useRef(0)
  const commandAbortRef = useRef<AbortController | null>(null)
  const commandIntentKeyRef = useRef<{ fingerprint: string; key: string } | null>(
    null
  )
  const dryRunIntentKeyRef = useRef<{ fingerprint: string; key: string } | null>(
    null
  )
  const cmdBtnRefs = useRef(new Map<DiffOutcome, HTMLButtonElement | null>())

  // 切换主体、认证修订号、伙伴、运行或差异对象时，放弃旧请求结果并重置幂等键。
  useEffect(() => {
    return () => {
      commandGenRef.current += 1
      commandAbortRef.current?.abort()
      commandAbortRef.current = null
      commandIntentKeyRef.current = null
    }
  }, [commandScopeKey])

  useEffect(() => {
    let active = true
    partnersApi
      .list()
      .then((list) => {
        if (active && Array.isArray(list)) setPartners(list)
      })
      .catch(() => {
        // 伙伴字典加载失败不阻塞主对账页面。
      })
    return () => {
      active = false
    }
  }, [principalScope, authRev])

  // 加载方案列表（受服务端伙伴范围隔离）
  useEffect(() => {
    const controller = new AbortController()
    void Promise.resolve().then(async () => {
      if (controller.signal.aborted) return
      setSchemesLoading(true)
      setSchemesError("")
      try {
        const list = await customReconcileApi.listSchemes(controller.signal)
        if (controller.signal.aborted) return
        const filtered = partner
          ? list.filter((s) => s.partnerCode === partner)
          : list
        setSchemes(filtered)
        setSelectedSchemeId((prev) =>
          prev && filtered.some((s) => s.id === prev)
            ? prev
            : filtered[0]?.id || ""
        )
      } catch (e) {
        if (controller.signal.aborted) return
        setSchemesError(errorMessage(e))
        setSchemes([])
        setSelectedSchemeId("")
      } finally {
        if (!controller.signal.aborted) setSchemesLoading(false)
      }
    })
    return () => controller.abort()
  }, [partner, principalScope, authRev, reloadTick])

  // 加载方案版本详情（不可变版本元数据，不含任何凭据）
  useEffect(() => {
    if (!selectedSchemeId) return
    const controller = new AbortController()
    void Promise.resolve().then(async () => {
      try {
        const data = await customReconcileApi.getScheme(
          selectedSchemeId,
          controller.signal
        )
        if (controller.signal.aborted) return
        if (partner && data.scheme.partnerCode !== partner) {
          setSchemeDetail(null)
          return
        }
        setSchemeDetail(data)
        const activeVer =
          data.versions.find((v) => v.version === data.scheme.activeVersion) ||
          data.versions[0]
        if (activeVer?.accountCode) {
          setDryAccount((prev) => prev || activeVer.accountCode)
        }
      } catch {
        if (!controller.signal.aborted) setSchemeDetail(null)
      }
    })
    return () => controller.abort()
  }, [selectedSchemeId, partner, principalScope, authRev, reloadTick])

  // 加载执行记录；切换伙伴或方案时立即中止旧请求，避免跨伙伴数据残留。
  useEffect(() => {
    const controller = new AbortController()
    const myGen = ++listGenRef.current
    void Promise.resolve().then(async () => {
      if (controller.signal.aborted || myGen !== listGenRef.current) return
      setRunsLoading(true)
      setRunsError("")
      try {
        const list = await customReconcileApi.listRuns(
          {
            schemeId: selectedSchemeId || undefined,
            partner: partner || undefined,
          },
          controller.signal
        )
        if (controller.signal.aborted || myGen !== listGenRef.current) return
        const scoped = partner
          ? list.filter((r) => r.partnerCode === partner)
          : list
        setRuns(scoped)
        setSelectedRunId((prev) =>
          prev && scoped.some((r) => r.id === prev)
            ? prev
            : scoped[0]?.id || ""
        )
      } catch (e) {
        if (controller.signal.aborted || myGen !== listGenRef.current) return
        setRunsError(errorMessage(e))
        setRuns([])
        setSelectedRunId("")
      } finally {
        if (!controller.signal.aborted && myGen === listGenRef.current) {
          setRunsLoading(false)
        }
      }
    })
    return () => {
      controller.abort()
    }
  }, [selectedSchemeId, partner, principalScope, authRev, reloadTick])

  // 加载选中运行的差异明细
  useEffect(() => {
    if (!selectedRunId) return
    const controller = new AbortController()
    const myGen = ++diffGenRef.current
    void Promise.resolve().then(async () => {
      if (controller.signal.aborted || myGen !== diffGenRef.current) return
      setDiffsLoading(true)
      setDiffsError("")
      setDiffsDenied(false)
      try {
        const list = await customReconcileApi.listDiffs(
          selectedRunId,
          {
            status: diffStatusFilter || undefined,
            diffType: diffTypeFilter || undefined,
          },
          controller.signal
        )
        if (controller.signal.aborted || myGen !== diffGenRef.current) return
        const scoped = partner
          ? list.filter((d) => d.partnerCode === partner)
          : list
        setDiffs(scoped)
        setSelectedDiffId((prev) =>
          prev && scoped.some((d) => d.id === prev)
            ? prev
            : scoped[0]?.id || ""
        )
      } catch (e) {
        if (controller.signal.aborted || myGen !== diffGenRef.current) return
        setDiffs([])
        setSelectedDiffId("")
        if (
          e instanceof CustomReconcileError &&
          (e.status === 403 || e.status === 404)
        ) {
          setDiffsDenied(true)
          setDiffsError("无法访问该运行差异或已不存在（请确认当前伙伴范围权限）")
        } else {
          setDiffsError(errorMessage(e))
        }
      } finally {
        if (!controller.signal.aborted && myGen === diffGenRef.current) {
          setDiffsLoading(false)
        }
      }
    })
    return () => controller.abort()
  }, [
    selectedRunId,
    diffStatusFilter,
    diffTypeFilter,
    partner,
    principalScope,
    authRev,
    diffsReloadTick,
  ])

  const selectedRun =
    runs.find((r) => r.id === selectedRunId && (!partner || r.partnerCode === partner)) ||
    null
  const selectedDiff =
    diffs.find((d) => d.id === selectedDiffId && (!partner || d.partnerCode === partner)) ||
    null
  const activeSchemeDetail =
    schemeDetail && schemeDetail.scheme.id === selectedSchemeId
      ? schemeDetail
      : null
  const activeVersion = useMemo(() => {
    if (!activeSchemeDetail) return null
    return (
      activeSchemeDetail.versions.find(
        (v) => v.version === activeSchemeDetail.scheme.activeVersion
      ) ||
      activeSchemeDetail.versions[0] ||
      null
    )
  }, [activeSchemeDetail])

  const handlePartnerChange = (nextPartner: string) => {
    listGenRef.current += 1
    diffGenRef.current += 1
    commandGenRef.current += 1
    commandAbortRef.current?.abort()
    commandIntentKeyRef.current = null
    setPartner(nextPartner)
    setSelectedSchemeId("")
    setSchemeDetail(null)
    setRuns([])
    setSelectedRunId("")
    setDiffs([])
    setSelectedDiffId("")
    setDiffsDenied(false)
    setDiffsError("")
  }

  const refreshAll = useCallback(() => {
    setReloadTick((t) => t + 1)
    setDiffsReloadTick((t) => t + 1)
  }, [])

  const handleDryRun = async () => {
    if (!selectedSchemeId || dryBusy) return
    setDryError("")
    setDryNotice("")
    const startMs = Date.parse(dryStart)
    const endMs = Date.parse(dryEnd)
    if (Number.isNaN(startMs) || Number.isNaN(endMs) || startMs >= endMs) {
      setDryError("请输入合法的起止 ISO 时间，且开始时间必须早于结束时间。")
      return
    }
    if (!dryAccount.trim()) {
      setDryError("请填写目标授权账号。")
      return
    }
    let sampleLocal: Record<string, unknown>[]
    let sampleExternal: Record<string, unknown>[]
    try {
      sampleLocal = parseJsonSampleArray(sampleLocalText, "本地样例")
      sampleExternal = parseJsonSampleArray(sampleExternalText, "外部样例")
    } catch (e) {
      setDryError(e instanceof Error ? e.message : "样例 JSON 解析失败")
      return
    }

    const fingerprint = `${selectedSchemeId}|${dryAccount.trim()}|${startMs}|${endMs}|${sampleLocalText}|${sampleExternalText}`
    const idempotencyKey =
      dryRunIntentKeyRef.current?.fingerprint === fingerprint
        ? dryRunIntentKeyRef.current.key
        : createIdempotencyKey()
    dryRunIntentKeyRef.current = { fingerprint, key: idempotencyKey }

    setDryBusy(true)
    try {
      const run = await customReconcileApi.triggerRun(
        selectedSchemeId,
        {
          accountCode: dryAccount.trim(),
          windowStart: startMs,
          windowEnd: endMs,
          dryRun: true,
          sampleLocal,
          sampleExternal,
        },
        { idempotencyKey }
      )
      dryRunIntentKeyRef.current = null
      setDryNotice(`离线试算完成（运行 ${run.id}，未发起任何外部请求）。`)
      setRuns((prev) => [run, ...prev.filter((r) => r.id !== run.id)])
      setSelectedRunId(run.id)
      setDiffsReloadTick((t) => t + 1)
    } catch (e) {
      setDryError(errorMessage(e))
    } finally {
      setDryBusy(false)
    }
  }

  const handleOpenCommand = (outcome: DiffOutcome) => {
    commandIntentKeyRef.current = null
    setCommandState({
      scopeKey: commandScopeKey,
      pendingOutcome: outcome,
      note: scopedCommand.pendingOutcome === outcome ? scopedCommand.note : "",
      createException:
        outcome === "CONFIRM_DIFF" ? scopedCommand.createException : false,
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
      createException: false,
      submitting: false,
      notice: "",
      error: "",
      errorKind: null,
    })
    if (outcome) {
      requestAnimationFrame(() => cmdBtnRefs.current.get(outcome)?.focus())
    }
  }

  const handleRefreshAfterStale = () => {
    commandIntentKeyRef.current = null
    setCommandState((prev) =>
      prev.scopeKey === commandScopeKey
        ? { ...prev, error: "", errorKind: null, notice: "" }
        : prev
    )
    setDiffsReloadTick((t) => t + 1)
  }

  const handleConfirmCommand = async () => {
    const outcome = scopedCommand.pendingOutcome
    if (!outcome || !selectedRun || !selectedDiff || scopedCommand.submitting) {
      return
    }
    const trimmedNote = scopedCommand.note.trim()
    if (trimmedNote.length === 0 || scopedCommand.note.length > 500) {
      setCommandState({
        ...scopedCommand,
        scopeKey: commandScopeKey,
        error: "请填写 1 至 500 字的核销依据后再确认执行。",
        errorKind: "fatal",
      })
      return
    }
    const fingerprint = `${commandScopeKey}|v:${selectedDiff.version}|o:${outcome}|n:${trimmedNote}|ex:${scopedCommand.createException ? 1 : 0}`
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

    setCommandState({
      ...scopedCommand,
      scopeKey: myScopeKey,
      submitting: true,
      notice: "",
      error: "",
      errorKind: null,
    })

    try {
      const res = await customReconcileApi.resolveDiff(
        selectedRun.id,
        selectedDiff.id,
        {
          outcome,
          note: trimmedNote,
          ...(outcome === "CONFIRM_DIFF"
            ? { createException: scopedCommand.createException }
            : {}),
        },
        {
          idempotencyKey,
          ifMatchVersion: selectedDiff.version,
          signal: controller.signal,
        }
      )
      if (controller.signal.aborted || myGen !== commandGenRef.current) return
      commandIntentKeyRef.current = null
      const msg = res.idempotentReplay
        ? `已按幂等结果返回：${res.message || "差异已更新"}`
        : res.message || "差异已更新"
      setCommandState({
        scopeKey: myScopeKey,
        pendingOutcome: null,
        note: "",
        createException: false,
        submitting: false,
        notice: msg,
        error: "",
        errorKind: null,
      })
      setDiffsReloadTick((t) => t + 1)
    } catch (e) {
      if (controller.signal.aborted || myGen !== commandGenRef.current) return
      const err =
        e instanceof CustomReconcileError
          ? e
          : new CustomReconcileError(errorMessage(e))
      if (err.status === 404 || err.status === 403) {
        commandIntentKeyRef.current = null
        setDiffs([])
        setSelectedDiffId("")
        setDiffsDenied(true)
        setDiffsError("无法访问该运行差异或已不存在（请确认当前伙伴范围权限）")
        setCommandState({
          scopeKey: myScopeKey,
          pendingOutcome: null,
          note: "",
          createException: false,
          submitting: false,
          notice: "",
          error: "",
          errorKind: null,
        })
        return
      }
      if (err.status === 412) {
        // 412 冲突保留用户输入的核销依据，提示刷新最新差异后再确认。
        commandIntentKeyRef.current = null
        setCommandState({
          ...scopedCommand,
          scopeKey: myScopeKey,
          submitting: false,
          notice: "",
          error: "该差异已被他人更新，请刷新后重新核对。",
          errorKind: "stale",
        })
        return
      }
      if (err.status === 409) {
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

  const partnerChoices = useMemo(() => {
    const seen = new Set<string>()
    const opts: [string, string][] = [["", "全部授权伙伴"]]
    for (const p of partners) {
      seen.add(p.partnerCode)
      opts.push([p.partnerCode, `${p.partnerName || p.partnerCode} (${p.partnerCode})`])
    }
    if (partner && !seen.has(partner)) opts.push([partner, partner])
    return opts
  }, [partners, partner])

  const runCompleteness = selectedRun ? classifyCompleteness(selectedRun) : null

  return (
    <div className="wi-page">
      <header className="wi-header">
        <div>
          <p className="wi-eyebrow">WORKBENCH · CUSTOM RECONCILIATION</p>
          <h1>业务对账</h1>
          <p>
            按授权账号与同一业务窗口执行确定性 Diff 核对（不依赖 AI）· 仅核对证据，不修改订单交付状态
          </p>
        </div>
        <div className="wi-filters">
          <a href="#/exceptions?tab=reconcile" className="wi-action-link">
            查看全链路对账 →
          </a>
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
          <Button variant="outline" size="sm" onClick={refreshAll}>
            刷新
          </Button>
        </div>
      </header>

      <section className="cr-layout" aria-label="自定义业务对账工作台">
        <aside className="cr-sidebar-pane">
          <div className="cr-pane-section">
            <h2 className="wi-section-title">对账方案与生效版本</h2>
            {schemesLoading ? (
              <p className="muted text-xs">正在加载方案…</p>
            ) : schemesError ? (
              <p className="text-xs text-destructive" role="alert">
                {schemesError}
              </p>
            ) : schemes.length === 0 ? (
              <p className="muted text-xs">当前伙伴范围内暂无对账方案。</p>
            ) : (
              <ul className="cr-list" aria-label="对账方案列表">
                {schemes.map((s) => (
                  <li key={s.id}>
                    <button
                      type="button"
                      className="cr-list-btn"
                      aria-current={selectedSchemeId === s.id ? "true" : undefined}
                      onClick={() => {
                        setSelectedSchemeId(s.id)
                        setSelectedRunId("")
                        setSelectedDiffId("")
                      }}
                    >
                      <div className="wi-row-top">
                        <strong>{s.name}</strong>
                        <span className="wi-mono text-xs">
                          {s.activeVersion ? `v${s.activeVersion}` : "草稿"}
                        </span>
                      </div>
                      <div className="wi-row-foot">
                        <span className="wi-mono">{s.partnerCode}</span>
                        <span>{s.environment}</span>
                        <span>{s.datasetType}</span>
                      </div>
                    </button>
                  </li>
                ))}
              </ul>
            )}

            {activeVersion && (
              <dl className="cr-version-grid" aria-label="不可变版本摘要">
                <div className="cr-version-cell">
                  <dt>时间语义</dt>
                  <dd>
                    {TIME_FIELD_LABELS[activeVersion.timeField] ||
                      activeVersion.timeField}
                  </dd>
                </div>
                <div className="cr-version-cell">
                  <dt>分页可信等级</dt>
                  <dd>
                    {TRUST_TIER_LABELS[activeVersion.paginationTrustTier] ||
                      activeVersion.paginationTrustTier}
                  </dd>
                </div>
                <div className="cr-version-cell">
                  <dt>绑定账号</dt>
                  <dd className="wi-mono">{activeVersion.accountCode || "—"}</dd>
                </div>
                <div className="cr-version-cell">
                  <dt>当前版本</dt>
                  <dd className="wi-mono">
                    v{activeVersion.version} ({activeVersion.status})
                  </dd>
                </div>
              </dl>
            )}

            {selectedSchemeId && (
              <details className="wi-disclosure mt-3">
                <summary>离线试算（Dry-Run · 不外呼）</summary>
                <div className="wi-disclosure-body cr-form-grid">
                  <label className="cr-field-label">
                    授权账号
                    <input
                      className="cr-input wi-mono"
                      value={dryAccount}
                      onChange={(e) => setDryAccount(e.target.value)}
                      placeholder="SHOP_US_01"
                    />
                  </label>
                  <label className="cr-field-label">
                    窗口开始 (ISO UTC)
                    <input
                      className="cr-input wi-mono"
                      value={dryStart}
                      onChange={(e) => setDryStart(e.target.value)}
                    />
                  </label>
                  <label className="cr-field-label">
                    窗口结束 (ISO UTC)
                    <input
                      className="cr-input wi-mono"
                      value={dryEnd}
                      onChange={(e) => setDryEnd(e.target.value)}
                    />
                  </label>
                  <label className="cr-field-label">
                    本地样例 JSON 数组
                    <textarea
                      className="wi-confirm-textarea wi-mono"
                      value={sampleLocalText}
                      onChange={(e) => setSampleLocalText(e.target.value)}
                    />
                  </label>
                  <label className="cr-field-label">
                    外部样例 JSON 数组
                    <textarea
                      className="wi-confirm-textarea wi-mono"
                      value={sampleExternalText}
                      onChange={(e) => setSampleExternalText(e.target.value)}
                    />
                  </label>
                  {dryError && (
                    <p className="text-xs text-destructive" role="alert">
                      {dryError}
                    </p>
                  )}
                  {dryNotice && (
                    <p className="text-xs" role="status">
                      {dryNotice}
                    </p>
                  )}
                  <Button
                    type="button"
                    size="sm"
                    disabled={dryBusy}
                    onClick={() => void handleDryRun()}
                  >
                    {dryBusy ? "试算中…" : "执行离线试算"}
                  </Button>
                </div>
              </details>
            )}
          </div>

          <div className="cr-pane-section">
            <h2 className="wi-section-title">执行记录</h2>
            {runsLoading ? (
              <p className="muted text-xs">正在加载运行记录…</p>
            ) : runsError ? (
              <p className="text-xs text-destructive" role="alert">
                {runsError}
              </p>
            ) : runs.length === 0 ? (
              <p className="muted text-xs">暂无执行记录，可先运行离线试算。</p>
            ) : (
              <ul className="cr-list" aria-label="对账执行记录">
                {runs.map((run) => {
                  const comp = classifyCompleteness(run)
                  return (
                    <li key={run.id}>
                      <button
                        type="button"
                        className="cr-list-btn"
                        aria-current={selectedRunId === run.id ? "true" : undefined}
                        onClick={() => {
                          setSelectedRunId(run.id)
                          setSelectedDiffId("")
                        }}
                      >
                        <div className="wi-row-top">
                          <span className="wi-mono text-xs font-semibold">
                            {run.id}
                          </span>
                          <span
                            className={`wi-state-chip ${completenessChipClass(comp.tone)}`}
                          >
                            <span aria-hidden="true">{comp.symbol}</span>
                            <span>{comp.label}</span>
                          </span>
                        </div>
                        <div className="wi-row-foot">
                          <span className="wi-mono">{run.partnerCode}</span>
                          <span className="wi-mono">{run.accountCode}</span>
                          <span className="wi-mono">rev {run.revision}</span>
                          <span className="wi-mono">差异 {run.diffCount}</span>
                        </div>
                      </button>
                    </li>
                  )
                })}
              </ul>
            )}
          </div>
        </aside>

        <div className="cr-main-pane" aria-label="对账完整性与差异详情">
          {!selectedRun || !runCompleteness ? (
            <div className="wi-empty-state">
              <strong>选择一次对账执行查看证据</strong>
              <p>右侧将展示完整性等级、两侧计数与字段级 Diff 核销面板。</p>
            </div>
          ) : (
            <>
              <div className="wi-detail-head">
                <div>
                  <h2>
                    <span className="wi-mono">{selectedRun.id}</span>{" "}
                    <span
                      className={`wi-state-chip ${completenessChipClass(runCompleteness.tone)}`}
                      data-completeness={selectedRun.completenessStatus}
                    >
                      <span aria-hidden="true">{runCompleteness.symbol}</span>
                      <span>{runCompleteness.label}</span>
                    </span>
                  </h2>
                  <p className="wi-detail-sub">
                    <span className="wi-mono">{selectedRun.partnerCode}</span>
                    <span className="wi-mono">{selectedRun.accountCode}</span>
                    <span className="wi-mono">{selectedRun.environment}</span>
                    <span>
                      {TIME_FIELD_LABELS[selectedRun.timeField] ||
                        selectedRun.timeField}
                    </span>
                    <span className="wi-mono">
                      {formatEpochUtc8(selectedRun.windowStart)} ~{" "}
                      {formatEpochUtc8(selectedRun.windowEnd)}
                    </span>
                  </p>
                </div>
              </div>

              {runCompleteness.needsBanner && (
                <div className="cr-incomplete-banner" role="alert">
                  <strong>
                    完整性告警：{runCompleteness.label}（已抑制确定性缺单告警）
                  </strong>
                  <span>
                    {selectedRun.completenessStatus !== "COMPLETE" &&
                      `状态 ${selectedRun.completenessStatus}。`}
                    {selectedRun.legacyGapCount > 0 &&
                      ` 发现 ${selectedRun.legacyGapCount} 条历史时间或账号缺口记录。`}
                    {!selectedRun.missingOrderAllowed &&
                      " 当前运行不允许自动判定缺单或生成缺单工单。"}
                    {selectedRun.errorSummary ? ` ${selectedRun.errorSummary}` : ""}
                  </span>
                </div>
              )}

              <dl className="cr-kpi-grid" aria-label="对账统计摘要">
                <div className="cr-kpi-cell">
                  <dt>本地记录</dt>
                  <dd>{selectedRun.localCount}</dd>
                </div>
                <div className="cr-kpi-cell">
                  <dt>外部记录</dt>
                  <dd>{selectedRun.externalCount}</dd>
                </div>
                <div className="cr-kpi-cell">
                  <dt>一致匹配</dt>
                  <dd>{selectedRun.matchedCount}</dd>
                </div>
                <div className="cr-kpi-cell">
                  <dt>差异条目</dt>
                  <dd>{selectedRun.diffCount}</dd>
                </div>
              </dl>

              <div className="wi-toolbar">
                <h3 className="wi-section-title m-0">差异明细</h3>
                <div className="wi-filters">
                  <select
                    aria-label="差异状态筛选"
                    className="wi-select"
                    value={diffStatusFilter}
                    onChange={(e) => setDiffStatusFilter(e.target.value)}
                  >
                    <option value="">全部状态</option>
                    <option value="OPEN">待核销</option>
                    <option value="CONFIRMED">已确认差异</option>
                    <option value="DISMISSED">已忽略</option>
                  </select>
                  <select
                    aria-label="差异类型筛选"
                    className="wi-select"
                    value={diffTypeFilter}
                    onChange={(e) => setDiffTypeFilter(e.target.value)}
                  >
                    <option value="">全部类型</option>
                    <option value="MISSING_EXTERNAL">外部缺单</option>
                    <option value="MISSING_LOCAL">本地缺单</option>
                    <option value="PRELIMINARY_MISSING">疑似缺单</option>
                    <option value="FIELD_MISMATCH">字段差异</option>
                    <option value="MULTI_CANDIDATE">重复候选冲突</option>
                  </select>
                </div>
              </div>

              {diffsLoading ? (
                <p className="muted text-xs">正在加载差异列表…</p>
              ) : diffsDenied ? (
                <div className="wi-empty-state" role="alert">
                  <strong>无法访问该运行差异</strong>
                  <p>{diffsError}</p>
                </div>
              ) : diffsError ? (
                <div className="wi-empty-state" role="alert">
                  <strong>暂时无法读取差异</strong>
                  <p>{diffsError}</p>
                  <button
                    type="button"
                    className="wi-link-btn"
                    onClick={() => setDiffsReloadTick((t) => t + 1)}
                  >
                    重试
                  </button>
                </div>
              ) : diffs.length === 0 ? (
                <div className="wi-empty-state">
                  <strong>当前筛选条件下无差异</strong>
                  <p>仅代表本次边界内未检出记录差异，不代表未覆盖窗口无缺单。</p>
                </div>
              ) : (
                <ul className="cr-list" aria-label="差异条目列表">
                  {diffs.map((d) => (
                    <li key={d.id}>
                      <button
                        type="button"
                        className="cr-list-btn"
                        aria-current={selectedDiffId === d.id ? "true" : undefined}
                        onClick={() => setSelectedDiffId(d.id)}
                      >
                        <div className="wi-row-top">
                          <span className="wi-mono text-xs font-semibold">
                            {d.bizKey}
                          </span>
                          <span
                            className={`wi-state-chip ${diffTypeChipClass(d.diffType)}`}
                          >
                            <span aria-hidden="true">!</span>
                            <span>{DIFF_TYPE_LABELS[d.diffType] || d.diffType}</span>
                          </span>
                        </div>
                        <div className="wi-row-foot">
                          <span>{DIFF_STATUS_LABELS[d.status] || d.status}</span>
                          <span>{d.severity}</span>
                          <span className="wi-mono">v{d.version}</span>
                        </div>
                      </button>
                    </li>
                  ))}
                </ul>
              )}

              {selectedDiff && !diffsDenied && (
                <section aria-label="两侧快照与核销确认">
                  <div className="wi-row-top mb-2">
                    <h3 className="wi-section-title m-0">
                      并排对比：<span className="wi-mono">{selectedDiff.bizKey}</span>
                    </h3>
                    <span className="text-xs text-muted-foreground">
                      仅核对证据，不修改订单交付状态
                    </span>
                  </div>

                  <div className="cr-diff-grid">
                    <div className="cr-diff-side">
                      <h4>本地 EDI 记录</h4>
                      <pre className="cr-json-pre">
                        {formatSnapshot(selectedDiff.localSnapshot)}
                      </pre>
                    </div>
                    <div className="cr-diff-side">
                      <h4>外部系统记录</h4>
                      <pre className="cr-json-pre">
                        {formatSnapshot(selectedDiff.externalSnapshot)}
                      </pre>
                    </div>
                  </div>

                  {selectedDiff.fieldDiffs && (
                    <div className="mt-2">
                      <h4 className="wi-section-title">字段级差异</h4>
                      <pre className="cr-json-pre">
                        {formatSnapshot(selectedDiff.fieldDiffs)}
                      </pre>
                    </div>
                  )}

                  {scopedCommand.notice && (
                    <div className="wi-command-notice" role="status" aria-live="polite">
                      <span>{scopedCommand.notice}</span>
                    </div>
                  )}

                  {selectedDiff.status === "OPEN" && (
                    <div className="mt-3">
                      <div
                        className="wi-commands-strip"
                        role="group"
                        aria-label="差异核销动作"
                      >
                        <Button
                          ref={(el) => {
                            cmdBtnRefs.current.set("CONFIRM_DIFF", el)
                          }}
                          type="button"
                          size="sm"
                          variant="outline"
                          disabled={scopedCommand.submitting}
                          onClick={() => handleOpenCommand("CONFIRM_DIFF")}
                        >
                          确认差异
                        </Button>
                        <Button
                          ref={(el) => {
                            cmdBtnRefs.current.set("DISMISS_DIFF", el)
                          }}
                          type="button"
                          size="sm"
                          variant="outline"
                          disabled={scopedCommand.submitting}
                          onClick={() => handleOpenCommand("DISMISS_DIFF")}
                        >
                          忽略差异
                        </Button>
                      </div>

                      {scopedCommand.pendingOutcome && (
                        <div
                          className="wi-confirm-panel"
                          role="region"
                          aria-label="差异核销两步确认"
                        >
                          <p className="wi-confirm-summary">
                            即将执行：
                            <strong>
                              {scopedCommand.pendingOutcome === "CONFIRM_DIFF"
                                ? "确认差异"
                                : "忽略差异"}
                            </strong>
                            （对象{" "}
                            <span className="wi-mono">{selectedDiff.bizKey}</span>，
                            版本 <span className="wi-mono">v{selectedDiff.version}</span>）
                          </p>
                          <p className="wi-confirm-boundary">
                            仅更新对账差异状态，不修改订单交付状态且不触发外发。
                          </p>

                          {scopedCommand.pendingOutcome === "CONFIRM_DIFF" && (
                            <label className="cr-checkbox-row">
                              <input
                                type="checkbox"
                                checked={scopedCommand.createException}
                                disabled={scopedCommand.submitting}
                                onChange={(e) => {
                                  const checked = e.target.checked
                                  setCommandState((prev) => ({
                                    ...(prev.scopeKey === commandScopeKey
                                      ? prev
                                      : scopedCommand),
                                    scopeKey: commandScopeKey,
                                    createException: checked,
                                  }))
                                }}
                              />
                              <span>同时创建异常单（可选）</span>
                            </label>
                          )}

                          <label
                            className="wi-confirm-label"
                            htmlFor="cr-diff-note"
                          >
                            <span>核销依据（必填）</span>
                            <span className="wi-mono">
                              剩余 {500 - scopedCommand.note.length} 字
                            </span>
                          </label>
                          <textarea
                            id="cr-diff-note"
                            className="wi-confirm-textarea"
                            maxLength={500}
                            value={scopedCommand.note}
                            disabled={scopedCommand.submitting}
                            placeholder="请填写两侧单据核对结论（1–500 字）"
                            onChange={(e) => {
                              const value = e.target.value
                              setCommandState((prev) => ({
                                ...(prev.scopeKey === commandScopeKey
                                  ? prev
                                  : scopedCommand),
                                scopeKey: commandScopeKey,
                                note: value,
                                error:
                                  prev.scopeKey === commandScopeKey &&
                                  prev.errorKind === "fatal"
                                    ? ""
                                    : prev.error,
                                errorKind:
                                  prev.scopeKey === commandScopeKey &&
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
                                  onClick={handleRefreshAfterStale}
                                >
                                  刷新最新差异
                                </button>
                              )}
                            </div>
                          )}
                          <div className="wi-confirm-actions">
                            <Button
                              type="button"
                              size="sm"
                              disabled={
                                scopedCommand.submitting ||
                                scopedCommand.note.trim().length === 0 ||
                                scopedCommand.note.length > 500
                              }
                              onClick={() => void handleConfirmCommand()}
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
                      )}
                    </div>
                  )}
                </section>
              )}
            </>
          )}
        </div>
      </section>
    </div>
  )
}
