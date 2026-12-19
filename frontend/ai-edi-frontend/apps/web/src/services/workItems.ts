import { ApiError, api } from "./api"

export type WorkItemSourceType =
  | "EXCEPTION"
  | "RISK_850"
  | "GATE_846"
  | "LATE_RECEIPT"
  | "RECONCILE_DIFF"
  | "CERT_EXPIRY"

export type WorkItemStatus = "OPEN" | "IN_PROGRESS" | "RESOLVED" | "IGNORED"

export type WorkItemView = "all" | "mine" | "unclaimed" | "expiring"

export type EvidenceLayerKey =
  | "AS2_TRANSPORT"
  | "MDN"
  | "X12_PARSE"
  | "ACK_997"
  | "OMS_DELIVERY"
  | "OMS_PERSISTENCE"
  | "RECONCILIATION"

export type EvidenceLayerState =
  | "VERIFIED"
  | "PENDING"
  | "REJECTED"
  | "MISSING"
  | "UNAVAILABLE"
  | "NOT_APPLICABLE"

export type WorkItemSummary = {
  workItemId: string
  orgId: string
  partnerCode: string
  environment: string
  sourceType: WorkItemSourceType | string
  sourceId: string
  businessRef: string | null
  docType: string | null
  riskRank: number
  status: WorkItemStatus | string
  assignee: string | null
  dueAt: number | null
  firstSeenAt: number
  lastEvidenceAt: number | null
  sourceVersion: number
  summary: string
  updatedAt: number
}

export type WorkItemCounts = {
  open: number
  inProgress: number
  mine: number
  unclaimed: number
  expiring: number
}

export type WorkItemPage = {
  items: WorkItemSummary[]
  nextCursor: string | null
  hasMore: boolean
  asOfMs: number
  counts: WorkItemCounts
}

export type EvidenceLayer = {
  layer: EvidenceLayerKey | string
  label: string
  state: EvidenceLayerState
  headline: string
  detail: string
  observedAt: number | null
  sourceRef: string | null
}

export type AttemptSummary = {
  attemptId: string
  status: string
  startedAt: number | null
  finishedAt: number | null
  detail: string
}

export type AllowedAction = {
  action: string
  label: string
  href: string
  enabled: boolean
  disabledReason: string | null
}

export type ResolutionOutcome =
  | "DELIVERED"
  | "NOT_DELIVERED"
  | "RESOLVE_EXCEPTION"
  | "IGNORE_EXCEPTION"

export type AllowedCommand = {
  outcome: ResolutionOutcome
  label: string
  danger: boolean
  requiresNote: boolean
  externalSend: boolean
  enabled: boolean
  disabledReason?: string | null
}

export type WorkItemResolutionRequest = {
  outcome: ResolutionOutcome
  note: string
  attemptId?: string
}

export type WorkItemResolutionResult = {
  commandId: string
  workItemId: string
  outcome: ResolutionOutcome
  idempotentReplay: boolean
  previousStatus: string
  newStatus: string
  sourceVersion: number
  externalSend: boolean
  message: string
  executedAt: number
}

export class WorkItemCommandError extends ApiError {
  readonly transient: boolean
  constructor(message: string, status?: number, code?: string) {
    super(message, status, code)
    this.name = "WorkItemCommandError"
    this.transient =
      status === undefined || status === 408 || status === 429 || status >= 500
  }
}

export type WorkItemDetail = {
  item: WorkItemSummary
  attemptId: string | null
  asOfMs: number
  blockingLayer: string | null
  businessImpact: string
  recommendedNextStep: string
  evidenceLayers: EvidenceLayer[]
  missingSources: string[]
  attempts: AttemptSummary[]
  allowedActions: AllowedAction[]
  allowedCommands?: AllowedCommand[]
}

export type WorkItemListParams = {
  view?: WorkItemView
  partner?: string
  sourceType?: string
  status?: string
  cursor?: string
  limit?: number
}

export const CANONICAL_EVIDENCE_LAYERS: { key: EvidenceLayerKey; label: string }[] = [
  { key: "AS2_TRANSPORT", label: "AS2 通信" },
  { key: "MDN", label: "MDN 回执" },
  { key: "X12_PARSE", label: "X12 解析" },
  { key: "ACK_997", label: "997 功能回执" },
  { key: "OMS_DELIVERY", label: "OMS 接口投递" },
  { key: "OMS_PERSISTENCE", label: "OMS 实际建单" },
  { key: "RECONCILIATION", label: "业务对账" },
]

export const SOURCE_TYPE_LABELS: Record<string, string> = {
  EXCEPTION: "异常工单",
  RISK_850: "850 风控",
  GATE_846: "846 门禁",
  LATE_RECEIPT: "迟到回执",
  RECONCILE_DIFF: "对账差异",
  CERT_EXPIRY: "证书到期",
}

export const WORK_ITEM_STATUS_LABELS: Record<string, string> = {
  OPEN: "待处理",
  IN_PROGRESS: "处理中",
  RESOLVED: "已解决",
  IGNORED: "已忽略",
}

export function normalizeWorkItemView(value: string | undefined): WorkItemView {
  if (
    value === "mine" ||
    value === "unclaimed" ||
    value === "expiring" ||
    value === "all"
  ) {
    return value
  }
  return "all"
}

export function isSafeActionHref(href: string): boolean {
  const trimmed = href.trim()
  if (!trimmed.startsWith("#/")) return false
  // 禁止协议相对路径、脚本协议或控制字符混入深链。
  if (trimmed.includes("://") || /[\r\n\0]/.test(trimmed)) return false
  return true
}

/** 游标翻页时按 workItemId 稳定去重，避免后台实时变动导致行重复或跳位。 */
export function mergeWorkItems(
  existing: WorkItemSummary[],
  incoming: WorkItemSummary[]
): WorkItemSummary[] {
  const seen = new Set(existing.map((item) => item.workItemId))
  const merged = [...existing]
  for (const item of incoming) {
    if (!seen.has(item.workItemId)) {
      seen.add(item.workItemId)
      merged.push(item)
    }
  }
  return merged
}

/** 详情永远显式渲染 7 个独立事实层；缺失层保守标记为 MISSING，禁止静默隐藏或推定 VERIFIED。 */
export function normalizeEvidenceLayers(layers: EvidenceLayer[] | undefined): EvidenceLayer[] {
  const byKey = new Map<string, EvidenceLayer>()
  for (const layer of layers || []) {
    byKey.set(layer.layer, layer)
  }
  return CANONICAL_EVIDENCE_LAYERS.map(({ key, label }) => {
    const found = byKey.get(key)
    if (found) {
      return {
        ...found,
        label: found.label || label,
      }
    }
    return {
      layer: key,
      label,
      state: "MISSING",
      headline: "暂缺该层证据",
      detail: "服务端未返回该层独立事实，无法推定已完成。",
      observedAt: null,
      sourceRef: null,
    }
  })
}

export function buildWorkItemsHash(params: {
  view?: WorkItemView
  partner?: string
  sourceType?: string
  status?: string
  id?: string
  attemptId?: string
}): string {
  const search = new URLSearchParams()
  if (params.id) search.set("id", params.id)
  if (params.id && params.attemptId) search.set("attemptId", params.attemptId)
  if (params.view && params.view !== "all") search.set("view", params.view)
  if (params.partner) search.set("partner", params.partner)
  if (params.sourceType) search.set("sourceType", params.sourceType)
  if (params.status && params.status !== "ACTIVE") search.set("status", params.status)
  const qs = search.toString()
  return "#/work-items" + (qs ? "?" + qs : "")
}

export function createIdempotencyKey(): string {
  const raw =
    typeof crypto !== "undefined" && typeof crypto.randomUUID === "function"
      ? crypto.randomUUID()
      : `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 12)}`
  // 严格符合后端 Idempotency-Key 字符白名单（1..128 位 [A-Za-z0-9._:-]+）。
  return `wi-res-${raw}`.replace(/[^A-Za-z0-9._:-]/g, "").slice(0, 128)
}

export async function resolveWorkItem(
  id: string,
  req: WorkItemResolutionRequest,
  options: {
    idempotencyKey: string
    ifMatchVersion: number
    signal?: AbortSignal
  }
): Promise<WorkItemResolutionResult> {
  const payload: WorkItemResolutionRequest = {
    outcome: req.outcome,
    note: req.note.trim(),
    ...(req.attemptId?.trim() ? { attemptId: req.attemptId.trim() } : {}),
  }
  try {
    return await api<WorkItemResolutionResult>(
      `/ops/work-items/${encodeURIComponent(id)}/resolutions`,
      {
        method: "POST",
        headers: {
          "Idempotency-Key": options.idempotencyKey,
          "If-Match": String(options.ifMatchVersion),
        },
        body: JSON.stringify(payload),
        ...(options.signal ? { signal: options.signal } : {}),
      }
    )
  } catch (e) {
    if (e instanceof ApiError) {
      throw new WorkItemCommandError(e.message, e.status, e.code)
    }
    throw new WorkItemCommandError(
      e instanceof Error ? e.message : "核对提交失败，请重试"
    )
  }
}

export const workItemsApi = {
  list: (params: WorkItemListParams = {}, signal?: AbortSignal) => {
    const q = new URLSearchParams()
    q.set("view", normalizeWorkItemView(params.view))
    if (params.partner?.trim()) q.set("partner", params.partner.trim())
    if (params.sourceType?.trim()) q.set("sourceType", params.sourceType.trim())
    if (params.status?.trim()) q.set("status", params.status.trim())
    if (params.cursor?.trim()) q.set("cursor", params.cursor.trim())
    q.set("limit", String(params.limit ?? 50))
    return api<WorkItemPage>(
      `/ops/work-items?${q.toString()}`,
      signal ? { signal } : {}
    )
  },
  detail: (id: string, attemptId?: string, signal?: AbortSignal) => {
    const q = new URLSearchParams()
    if (attemptId?.trim()) q.set("attemptId", attemptId.trim())
    const suffix = q.toString() ? `?${q.toString()}` : ""
    return api<WorkItemDetail>(
      `/ops/work-items/${encodeURIComponent(id)}${suffix}`,
      signal ? { signal } : {}
    )
  },
  resolve: resolveWorkItem,
}
