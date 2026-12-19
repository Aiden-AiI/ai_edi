import { api, jsonRequest } from "./api"

export type ExceptionStatus = "OPEN" | "IN_PROGRESS" | "RESOLVED" | "IGNORED"

export type ExceptionCase = {
  id: string
  orgId: string
  partnerCode: string
  docType: string
  sourceStage: string
  sourceRefId: string
  orderNumber: string
  errorCode: string
  severity: string
  summary: string
  status: ExceptionStatus
  assignee: string
  resolutionNote: string
  createdAt: number
  updatedAt: number
}

export type ExceptionPage = {
  items: ExceptionCase[]
  total: number
  page: number
  size: number
}

export type ErrorCodePlaybook = {
  errorCode: string
  category: string
  title: string
  likelyCauses: string[]
  checkSteps: string[]
  replayable: boolean
  replayHint: string
}

export type ReplayStatus = "ACCEPTED" | "DISPATCHED" | "SUCCEEDED" | "FAILED"

export type ReplayAudit = {
  id: number | null
  orgId: string
  idempotencyKey: string
  exceptionId: string
  partnerCode: string
  sourceStage: string
  sourceRefId: string
  operatorAccount: string
  confirmReason: string
  status: ReplayStatus
  resultDetail: string
  createdAt: number
  completedAt: number | null
}

export type ExceptionDetailView = {
  item: ExceptionCase
  playbook: ErrorCodePlaybook
  replays: ReplayAudit[]
  aiDiagnosisAvailable: boolean
}

export type ReplayResult = {
  audit: ReplayAudit
  exceptionCase: ExceptionCase
  deduplicated: boolean
}

export type ContextualDiagnosisView = {
  exceptionId: string
  aiUsed: boolean
  modeLabel: string
  extractedHints: string[]
  partnerGuideSummary: string
  diagnosisText: string
  actionCards: {
    id: string
    type: string
    title: string
    summary: string
    actionLabel: string
    targetHash: string
  }[]
}

export type Order850RiskViolation = {
  errorCode: string
  severity: string
  message: string
  lineRef: string
}

export type Order850RiskRecord = {
  id: string
  jobId: string
  partnerCode: string
  orderId: string
  status: "PASSED" | "WARNED" | "BLOCKED" | "APPROVED" | "REJECTED"
  violations: Order850RiskViolation[]
  aiExplanation: string
  decidedBy: string
  decidedNote: string
  createdAt: number
  decidedAt: number | null
}

export type SkuMapping = {
  partnerCode: string
  externalSku: string
  upc: string
  internalSku: string
  itemName: string
  status: "SUGGESTED" | "CONFIRMED"
  confidence: number
  confirmedBy: string
  updatedAt: number
}

export type SkuSuggestion = {
  externalSku: string
  upc: string
  internalSku: string
  itemName: string
  confidence: number
  reason: string
}

export type AlertChannelType = "DINGTALK_ROBOT"

export type AlertChannelView = {
  id: string
  name: string
  channelType: AlertChannelType | string
  enabled: boolean
  webhookMasked: string
  webhookConfigured: boolean
  secretConfigured: boolean
  updatedBy: string
  updatedAt: number
}

export type AlertChannelRequest = {
  id?: string
  name: string
  channelType?: AlertChannelType
  enabled: boolean
  webhookUrl?: string
  secret?: string
  clearSecret?: boolean
}

export type AlertCategory = "EXCEPTION" | "CERT_EXPIRY" | "GATE846" | "SLA"

export type AlertSeverity = "INFO" | "WARN" | "CRITICAL"

export type AlertRule = {
  id: string
  orgId: string
  name: string
  partnerCode: string
  docType: string
  eventCategory: AlertCategory
  minSeverity: AlertSeverity
  channelId: string
  dedupWindowSeconds: number
  enabled: boolean
  updatedAt: number
}

export type AlertRuleRequest = {
  id?: string
  name: string
  partnerCode: string
  docType: string
  eventCategory: AlertCategory
  minSeverity: AlertSeverity
  channelId: string
  dedupWindowSeconds: number
  enabled: boolean
}

export type AlertDelivery = {
  id: number | null
  orgId: string
  ruleId: string
  channelId: string
  dedupKey: string
  severity: AlertSeverity
  title: string
  body: string
  suppressedCount: number
  status: "SENT" | "FAILED" | "SUPPRESSED" | string
  errorDetail: string
  createdAt: number
}

export type AlertDeliveryPage = {
  items: AlertDelivery[]
  total: number
  page: number
  size: number
}

export type CertificateExpiryItem = {
  subjectId: string
  ownerType: "SELF" | "PARTNER" | string
  partnerCode: string
  subjectName: string
  fingerprintSha256: string
  certStatus: string
  expiresAt: string
  daysRemaining: number
  alertBucket: "OK" | "30D" | "7D" | "1D" | "EXPIRED" | string
}

export type CertificateScanResult = {
  scannedAt: number
  totalCertificates: number
  expiredCount: number
  within1dCount: number
  within7dCount: number
  within30dCount: number
  alertsTriggered: number
  items: CertificateExpiryItem[]
}

export type AlertTestResult = {
  success: boolean
  detail: string
}

export const opsApi = {
  exceptions: (params: {
    partner?: string
    docType?: string
    status?: string
    errorCode?: string
    page?: number
    size?: number
  }) => {
    const q = new URLSearchParams()
    if (params.partner?.trim()) q.set("partner", params.partner.trim())
    if (params.docType?.trim()) q.set("docType", params.docType.trim())
    if (params.status?.trim()) q.set("status", params.status.trim())
    if (params.errorCode?.trim()) q.set("errorCode", params.errorCode.trim())
    q.set("page", String(params.page || 1))
    q.set("size", String(params.size || 20))
    return api<ExceptionPage>(`/ops/exceptions?${q.toString()}`)
  },
  exceptionDetail: (id: string) =>
    api<ExceptionDetailView>(`/ops/exceptions/${encodeURIComponent(id)}`),
  updateException: (
    id: string,
    body: {
      status: ExceptionStatus
      assignee: string
      resolutionNote: string
    }
  ) =>
    api<ExceptionCase>(
      `/ops/exceptions/${encodeURIComponent(id)}`,
      jsonRequest("PUT", body)
    ),
  replayException: (
    id: string,
    body: {
      idempotencyKey: string
      reason: string
      confirmed: boolean
    }
  ) =>
    api<ReplayResult>(
      `/ops/exceptions/${encodeURIComponent(id)}/replay`,
      jsonRequest("POST", body)
    ),
  diagnoseException: (id: string) =>
    api<ContextualDiagnosisView>(
      `/ops/exceptions/${encodeURIComponent(id)}/diagnose`,
      jsonRequest("POST", {})
    ),
  order850Risks: (partner = "", status = "") => {
    const q = new URLSearchParams()
    if (partner) q.set("partner", partner)
    if (status) q.set("status", status)
    return api<Order850RiskRecord[]>(`/order850/risks?${q.toString()}`)
  },
  approveOrder850Risk: (jobId: string, note: string) =>
    api<Order850RiskRecord>(
      `/order850/risks/${encodeURIComponent(jobId)}/approve`,
      jsonRequest("POST", { note })
    ),
  rejectOrder850Risk: (jobId: string, note: string) =>
    api<Order850RiskRecord>(
      `/order850/risks/${encodeURIComponent(jobId)}/reject`,
      jsonRequest("POST", { note })
    ),
  skuMappings: (partner = "", status = "") => {
    const q = new URLSearchParams()
    if (partner) q.set("partner", partner)
    if (status) q.set("status", status)
    return api<SkuMapping[]>(`/sku-mappings?${q.toString()}`)
  },
  suggestSkuMappings: (body: {
    partnerCode: string
    externalSku: string
    upc?: string
    itemName?: string
  }) => api<SkuSuggestion[]>("/sku-mappings/suggest", jsonRequest("POST", body)),
  confirmSkuMapping: (body: {
    partnerCode: string
    externalSku: string
    upc?: string
    internalSku: string
    itemName?: string
  }) => api<SkuMapping>("/sku-mappings/confirm", jsonRequest("POST", body)),
  playbooks: () => api<ErrorCodePlaybook[]>("/ops/playbooks"),

  alertChannels: () => api<AlertChannelView[]>("/ops/alert-channels"),
  saveAlertChannel: (body: AlertChannelRequest) =>
    body.id?.trim()
      ? api<AlertChannelView>(
          `/ops/alert-channels/${encodeURIComponent(body.id.trim())}`,
          jsonRequest("PUT", body)
        )
      : api<AlertChannelView>("/ops/alert-channels", jsonRequest("POST", body)),
  deleteAlertChannel: (id: string) =>
    api<void>(`/ops/alert-channels/${encodeURIComponent(id)}`, {
      method: "DELETE",
    }),
  testAlertChannel: (id: string) =>
    api<AlertTestResult>(
      `/ops/alert-channels/${encodeURIComponent(id)}/test`,
      jsonRequest("POST", {})
    ),

  alertRules: () => api<AlertRule[]>("/ops/alert-rules"),
  saveAlertRule: (body: AlertRuleRequest) =>
    body.id?.trim()
      ? api<AlertRule>(
          `/ops/alert-rules/${encodeURIComponent(body.id.trim())}`,
          jsonRequest("PUT", body)
        )
      : api<AlertRule>("/ops/alert-rules", jsonRequest("POST", body)),
  deleteAlertRule: (id: string) =>
    api<void>(`/ops/alert-rules/${encodeURIComponent(id)}`, {
      method: "DELETE",
    }),

  alertDeliveries: (page = 1, size = 20) =>
    api<AlertDeliveryPage>(`/ops/alert-deliveries?page=${page}&size=${size}`),

  certificateExpiry: () =>
    api<CertificateScanResult>("/ops/certificates/expiry"),
  triggerCertificateScan: () =>
    api<CertificateScanResult>(
      "/ops/certificates/scan",
      jsonRequest("POST", {})
    ),
}

export type ReconcileRuleCode =
  | "ACK855_OVERDUE"
  | "ASN856_OVERDUE"
  | "ASN856_QTY_MISMATCH"
  | "INV810_AMOUNT_MISMATCH"
  | "X12_997_OVERDUE_OR_REJECTED"

export type ReconcileIssue = {
  id: string
  orgId: string
  partnerCode: string
  poNumber: string
  environment: string
  ruleCode: ReconcileRuleCode | string
  severity: string
  status: "OPEN" | "RESOLVED" | string
  sourceDocType: string
  sourceRefId: string
  relatedRefId: string
  expectedSummary: string
  actualSummary: string
  detail: string
  exceptionCaseId: string
  detectedAt: number
  updatedAt: number
  resolvedAt: number | null
}

export type ReconcileIssuePage = {
  items: ReconcileIssue[]
  total: number
  page: number
  size: number
  ruleCounts: Record<string, number>
}

export type ReconcileReport = {
  id: string
  orgId: string
  reportDate: string
  windowStart: number
  windowEnd: number
  totalOrders: number
  alignedOrders: number
  overdueCount: number
  mismatchCount: number
  openIssueCount: number
  metricsJson: string
  summaryText: string
  createdAt: number
}

export type ReconcileSummary = {
  openTotal: number
  overdueCount: number
  mismatchCount: number
  byRule: Record<string, number>
  latestReport: ReconcileReport | null
}

export type ReconcileScanResult = {
  scannedOrders: number
  scanned997: number
  openedIssues: number
  refreshedIssues: number
  autoResolvedIssues: number
  finishedAt: number
}

export const reconcileApi = {
  summary: () => api<ReconcileSummary>("/ops/reconcile/summary"),
  issues: (params: {
    partner?: string
    poNumber?: string
    ruleCode?: string
    status?: string
    page?: number
    size?: number
  }) => {
    const q = new URLSearchParams()
    if (params.partner?.trim()) q.set("partner", params.partner.trim())
    if (params.poNumber?.trim()) q.set("poNumber", params.poNumber.trim())
    if (params.ruleCode?.trim()) q.set("ruleCode", params.ruleCode.trim())
    if (params.status?.trim()) q.set("status", params.status.trim())
    q.set("page", String(params.page || 1))
    q.set("size", String(params.size || 20))
    return api<ReconcileIssuePage>(`/ops/reconcile/issues?${q.toString()}`)
  },
  scan: () => api<ReconcileScanResult>("/ops/reconcile/scan", jsonRequest("POST", {})),
  resolve: (id: string, note: string) =>
    api<ReconcileIssue>(
      `/ops/reconcile/issues/${encodeURIComponent(id)}/resolve`,
      jsonRequest("POST", { note })
    ),
  reports: (limit = 14) =>
    api<ReconcileReport[]>(`/ops/reconcile/reports?limit=${limit}`),
  generateReport: () =>
    api<ReconcileReport>(
      "/ops/reconcile/reports/generate",
      jsonRequest("POST", {})
    ),
}
