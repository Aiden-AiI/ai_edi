import { ApiError, api } from "./api"
import { createIdempotencyKey } from "./workItems"

export type TimeField = "RECEIVED_AT" | "BUSINESS_CREATED_AT" | "OMS_CREATED_AT"

export type PaginationTrustTier =
  | "SNAPSHOT_CURSOR"
  | "IMMUTABLE_KEY_CUTOFF"
  | "FROZEN_PAGE_NUM"
  | "MUTABLE_PAGE_NUM"

export type DiffOutcome = "CONFIRM_DIFF" | "DISMISS_DIFF"

export type SchemeSummary = {
  id: string
  partnerCode: string
  environment: string
  name: string
  datasetType: string
  enabled: boolean
  activeVersion: number | null
  latestVersion: number
  updatedAt: number
}

export type SchemeVersion = {
  id: string
  schemeId: string
  version: number
  status: string
  contentHash: string
  timeField: TimeField | string
  overlapMinutes: number
  paginationTrustTier: PaginationTrustTier | string
  externalUrl: string
  accountCode: string
  keyFields: string[]
  compareFields: string[]
  createdAt: number
  publishedAt: number | null
}

export type SchemeDetailResponse = {
  scheme: SchemeSummary
  versions: SchemeVersion[]
}

export type ReconcileRunSummary = {
  id: string
  schemeId: string
  schemeVersion: number
  partnerCode: string
  environment: string
  accountCode: string
  windowStart: number
  windowEnd: number
  timeField: TimeField | string
  revision: number
  status: string
  completenessStatus: string
  localCount: number
  externalCount: number
  matchedCount: number
  diffCount: number
  legacyGapCount: number
  missingOrderAllowed: boolean
  errorSummary: string | null
  startedAt: number
  finishedAt: number | null
}

export type ReconcileDiffItem = {
  id: string
  runId: string
  partnerCode: string
  environment: string
  accountCode: string
  bizKey: string
  diffType: string
  severity: string
  status: string
  version: number
  localSnapshot: unknown
  externalSnapshot: unknown
  fieldDiffs: Record<string, unknown> | unknown[] | string | null
  exceptionCaseId: string | null
  note: string | null
  resolvedBy: string | null
  resolvedAt: number | null
  updatedAt: number
}

export type DiffResolutionResult = {
  commandId: string
  diffId: string
  runId: string
  outcome: DiffOutcome
  idempotentReplay: boolean
  newStatus: string
  version: number
  externalSend: boolean
  message: string
  executedAt: number
}

export type TriggerRunRequest = {
  accountCode: string
  windowStart: number
  windowEnd: number
  dryRun: boolean
  sampleLocal?: Record<string, unknown>[]
  sampleExternal?: Record<string, unknown>[]
}

export type ResolveDiffRequest = {
  outcome: DiffOutcome
  note: string
  createException?: boolean
}

export class CustomReconcileError extends ApiError {
  readonly transient: boolean
  constructor(message: string, status?: number, code?: string) {
    super(message, status, code)
    this.name = "CustomReconcileError"
    this.transient =
      status === undefined || status === 408 || status === 429 || status >= 500
  }
}

export const COMPLETENESS_LABELS: Record<string, string> = {
  COMPLETE: "完整可信",
  INCOMPLETE_EXTERNAL: "外部取数不完整",
  UNPROVEN_TRUST_TIER: "分页可信等级未证实",
  INCOMPLETE_LEGACY_TIME_GAP: "历史时间/账号缺口",
  UNAUTHORIZED_MIXED_DATA: "跨账号混杂已隔离",
}

export const DIFF_TYPE_LABELS: Record<string, string> = {
  MISSING_EXTERNAL: "外部缺单",
  MISSING_LOCAL: "本地缺单",
  PRELIMINARY_MISSING: "疑似缺单（待复核）",
  FIELD_MISMATCH: "字段差异",
  MULTI_CANDIDATE: "重复候选冲突",
}

export const TIME_FIELD_LABELS: Record<string, string> = {
  RECEIVED_AT: "首次收件时间 (received_at)",
  BUSINESS_CREATED_AT: "业务订单时间 (business_created_at)",
  OMS_CREATED_AT: "OMS 建单时间 (oms_created_at)",
}

export const TRUST_TIER_LABELS: Record<string, string> = {
  SNAPSHOT_CURSOR: "快照游标（高可信）",
  IMMUTABLE_KEY_CUTOFF: "不可变键截止（高可信）",
  FROZEN_PAGE_NUM: "冻结窗口页码（需重叠复核）",
  MUTABLE_PAGE_NUM: "可变页码（禁止确定性缺单告警）",
}

export type CompletenessTone = "verified" | "warn" | "rejected"

/** 仅当 COMPLETE、无历史缺口且允许缺单判定时才可展示绿色；其余一律降级为琥珀/红色告警。 */
export function classifyCompleteness(run: ReconcileRunSummary): {
  tone: CompletenessTone
  symbol: string
  label: string
  needsBanner: boolean
} {
  if (run.completenessStatus === "UNAUTHORIZED_MIXED_DATA") {
    return {
      tone: "rejected",
      symbol: "✕",
      label: COMPLETENESS_LABELS.UNAUTHORIZED_MIXED_DATA,
      needsBanner: true,
    }
  }
  const strictlyComplete =
    run.completenessStatus === "COMPLETE" &&
    (run.legacyGapCount ?? 0) === 0 &&
    run.missingOrderAllowed === true
  if (strictlyComplete) {
    return {
      tone: "verified",
      symbol: "✓",
      label: COMPLETENESS_LABELS.COMPLETE,
      needsBanner: false,
    }
  }
  return {
    tone: "warn",
    symbol: "!",
    label:
      COMPLETENESS_LABELS[run.completenessStatus] ||
      run.completenessStatus ||
      "完整性待核对",
    needsBanner: true,
  }
}

export function parseJsonSampleArray(
  raw: string,
  fieldLabel: string
): Record<string, unknown>[] {
  const trimmed = raw.trim()
  if (!trimmed) return []
  let parsed: unknown
  try {
    parsed = JSON.parse(trimmed)
  } catch {
    throw new Error(`${fieldLabel} 不是合法 JSON 数组`)
  }
  if (!Array.isArray(parsed)) {
    throw new Error(`${fieldLabel} 必须是 JSON 数组`)
  }
  return parsed as Record<string, unknown>[]
}

async function wrapRequest<T>(fn: () => Promise<T>): Promise<T> {
  try {
    return await fn()
  } catch (e) {
    if (e instanceof ApiError) {
      throw new CustomReconcileError(e.message, e.status, e.code)
    }
    throw new CustomReconcileError(
      e instanceof Error ? e.message : "对账请求失败，请重试"
    )
  }
}

const BASE = "/ops/custom-reconcile"

export { createIdempotencyKey }

export const customReconcileApi = {
  listSchemes: (signal?: AbortSignal) =>
    wrapRequest(() =>
      api<SchemeSummary[]>(`${BASE}/schemes`, signal ? { signal } : {})
    ),
  getScheme: (id: string, signal?: AbortSignal) =>
    wrapRequest(() =>
      api<SchemeDetailResponse>(
        `${BASE}/schemes/${encodeURIComponent(id)}`,
        signal ? { signal } : {}
      )
    ),
  createScheme: (body: Record<string, unknown>, signal?: AbortSignal) =>
    wrapRequest(() =>
      api<SchemeSummary>(`${BASE}/schemes`, {
        method: "POST",
        body: JSON.stringify(body),
        ...(signal ? { signal } : {}),
      })
    ),
  createVersion: (
    schemeId: string,
    body: Record<string, unknown>,
    signal?: AbortSignal
  ) =>
    wrapRequest(() =>
      api<SchemeVersion>(
        `${BASE}/schemes/${encodeURIComponent(schemeId)}/versions`,
        {
          method: "POST",
          body: JSON.stringify(body),
          ...(signal ? { signal } : {}),
        }
      )
    ),
  publishVersion: (schemeId: string, version: number, signal?: AbortSignal) =>
    wrapRequest(() =>
      api<SchemeVersion>(
        `${BASE}/schemes/${encodeURIComponent(schemeId)}/versions/${encodeURIComponent(String(version))}/publish`,
        {
          method: "POST",
          ...(signal ? { signal } : {}),
        }
      )
    ),
  listRuns: (
    params: { schemeId?: string; partner?: string } = {},
    signal?: AbortSignal
  ) => {
    const q = new URLSearchParams()
    if (params.schemeId?.trim()) q.set("schemeId", params.schemeId.trim())
    if (params.partner?.trim()) q.set("partner", params.partner.trim())
    const suffix = q.toString() ? `?${q.toString()}` : ""
    return wrapRequest(() =>
      api<ReconcileRunSummary[]>(
        `${BASE}/runs${suffix}`,
        signal ? { signal } : {}
      )
    )
  },
  getRun: (id: string, signal?: AbortSignal) =>
    wrapRequest(() =>
      api<ReconcileRunSummary>(
        `${BASE}/runs/${encodeURIComponent(id)}`,
        signal ? { signal } : {}
      )
    ),
  listDiffs: (
    runId: string,
    params: { status?: string; diffType?: string } = {},
    signal?: AbortSignal
  ) => {
    const q = new URLSearchParams()
    if (params.status?.trim()) q.set("status", params.status.trim())
    if (params.diffType?.trim()) q.set("diffType", params.diffType.trim())
    const suffix = q.toString() ? `?${q.toString()}` : ""
    return wrapRequest(() =>
      api<ReconcileDiffItem[]>(
        `${BASE}/runs/${encodeURIComponent(runId)}/diffs${suffix}`,
        signal ? { signal } : {}
      )
    )
  },
  triggerRun: (
    schemeId: string,
    body: TriggerRunRequest,
    options: { idempotencyKey: string; signal?: AbortSignal }
  ) =>
    wrapRequest(() =>
      api<ReconcileRunSummary>(
        `${BASE}/schemes/${encodeURIComponent(schemeId)}/runs`,
        {
          method: "POST",
          headers: {
            "Idempotency-Key": options.idempotencyKey,
          },
          body: JSON.stringify(body),
          ...(options.signal ? { signal: options.signal } : {}),
        }
      )
    ),
  resolveDiff: (
    runId: string,
    diffId: string,
    body: ResolveDiffRequest,
    options: {
      idempotencyKey: string
      ifMatchVersion: number
      signal?: AbortSignal
    }
  ) =>
    wrapRequest(() =>
      api<DiffResolutionResult>(
        `${BASE}/runs/${encodeURIComponent(runId)}/diffs/${encodeURIComponent(diffId)}/resolutions`,
        {
          method: "POST",
          headers: {
            "Idempotency-Key": options.idempotencyKey,
            "If-Match": String(options.ifMatchVersion),
          },
          body: JSON.stringify({
            outcome: body.outcome,
            note: body.note.trim(),
            ...(body.outcome === "CONFIRM_DIFF"
              ? { createException: Boolean(body.createException) }
              : {}),
          }),
          ...(options.signal ? { signal: options.signal } : {}),
        }
      )
    ),
}
