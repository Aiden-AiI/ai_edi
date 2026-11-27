import { api, jsonRequest } from "./api"

export type RbacRole = "VIEWER" | "OPERATOR" | "IMPLEMENTER" | "ADMIN"

export type PermissionCode =
  | "VIEW"
  | "EXCEPTION_HANDLE"
  | "PARTNER_CONFIG"
  | "SYSTEM_ADMIN"

export type PrincipalInfo = {
  account: string
  displayName: string
  role: RbacRole | string
  roleLabel: string
  partnerScopes: string[]
  permissions: string[]
  authChannel: string
}

export type UserRoleBinding = {
  orgId: string
  account: string
  role: RbacRole | string
  partnerScopes: string[]
  updatedBy: string
  updatedAt: number
}

export type AuditLogEntry = {
  id: number | null
  orgId: string
  actorAccount: string
  actorRole: string
  action: string
  resourceType: string
  resourceId: string
  partnerCode: string
  beforeSummary: string
  afterSummary: string
  result: string
  traceId: string
  createdAt: number
}

export type AuditLogPage = {
  items: AuditLogEntry[]
  total: number
  page: number
  size: number
}

export type AiGatewayState = "AI_ON" | "DEGRADED" | "HALF_OPEN" | "AI_OFF"

export type CapabilityHealth = {
  id: string
  name: string
  featureFlag: string
  enabled: boolean
  deterministicFallback: string
  verificationGate: string
  readOnly: boolean
}

export type AiHealthSnapshot = {
  state: AiGatewayState
  reason: string
  dailyTokensUsed: number
  dailyTokenBudget: number
  nextProbeAt: string | null
  consecutiveFailures: number
  capabilities: CapabilityHealth[]
}

export type DailyCapabilityUsage = {
  usageDate: string
  orgId: string
  providerId: string
  capabilityId: string
  promptTokens: number
  completionTokens: number
  requestCount: number
  updatedAt: number
}

export const governanceApi = {
  principal: () => api<PrincipalInfo>("/governance/principal"),
  roles: () => api<UserRoleBinding[]>("/governance/roles"),
  saveRole: (account: string, role: RbacRole | string, partnerScopes: string[]) =>
    api<UserRoleBinding>(
      `/governance/roles/${encodeURIComponent(account.trim())}`,
      jsonRequest("PUT", { role, partnerScopes })
    ),
  deleteRole: (account: string) =>
    api<void>(`/governance/roles/${encodeURIComponent(account.trim())}`, {
      method: "DELETE",
    }),
  auditLogs: (params: {
    actor?: string
    partner?: string
    action?: string
    from?: number
    to?: number
    page?: number
    size?: number
  }) => {
    const qs = new URLSearchParams()
    if (params.actor?.trim()) qs.set("actor", params.actor.trim())
    if (params.partner?.trim()) qs.set("partner", params.partner.trim())
    if (params.action?.trim()) qs.set("action", params.action.trim())
    if (params.from !== undefined) qs.set("from", String(params.from))
    if (params.to !== undefined) qs.set("to", String(params.to))
    qs.set("page", String(params.page ?? 1))
    qs.set("size", String(params.size ?? 20))
    return api<AuditLogPage>(`/governance/audit-logs?${qs.toString()}`)
  },
  dataPolicy: () => api<DataGovernanceView>("/governance/data-policy"),
  saveDataPolicy: (payload: UpdateDataGovernanceRequest) =>
    api<DataGovernanceView>(
      "/governance/data-policy",
      jsonRequest("PUT", payload)
    ),
  localUsers: (status?: string) =>
    api<Array<{
      id: string
      account: string
      authSource: string
      displayName: string
      email: string
      status: string
      mustChangePassword: boolean
      failedAttempts: number
      createdAt: number
    }>>(`/governance/local-users${status ? `?status=${encodeURIComponent(status)}` : ""}`),
  approveLocalUser: (id: string, role: string, partnerScopes: string[]) =>
    api<void>(`/governance/local-users/${encodeURIComponent(id)}/approve`, jsonRequest("POST", { role, partnerScopes })),
  updateLocalUserStatus: (id: string, status: string) =>
    api<void>(`/governance/local-users/${encodeURIComponent(id)}/status`, jsonRequest("POST", { status })),
  resetLocalUserPassword: (id: string, temporaryPassword: string) =>
    api<void>(`/governance/local-users/${encodeURIComponent(id)}/reset-password`, jsonRequest("POST", { temporaryPassword })),
  invites: () =>
    api<Array<{
      id: string
      presetRole: string
      partnerScopes: string
      maxUses: number
      usedCount: number
      expiresAt: number
      createdBy: string
    }>>("/governance/invites"),
  createInvite: (payload: { role: string; partnerScopes: string[]; maxUses: number; ttlHours: number }) =>
    api<{ rawCode: string }>("/governance/invites", jsonRequest("POST", payload)),
  previewRedaction: (
    sampleText: string,
    policy?: UpdateDataGovernanceRequest
  ) =>
    api<RedactionPreviewResult>(
      "/governance/data-policy/preview-redaction",
      jsonRequest("POST", { sampleText, policy })
    ),
}

export type AiOutboundMode = "LOCAL_ONLY" | "REDACTED_ONLY" | "FULL_SANITIZED"

export type DataGovernancePolicy = {
  orgId: string
  revision: number
  hotRetentionDays: number
  coldArchiveDays: number
  auditRetentionDays: number
  aiOutboundMode: AiOutboundMode
  maskEmail: boolean
  maskPhone: boolean
  maskTaxId: boolean
  maskBankAccount: boolean
  allowRawPayloadToAi: boolean
  allowExternalWebSearch: boolean
  allowedAiFields: string[]
  updatedBy: string
  updatedAt: number
}

export type ArchiveRuntimeSummary = {
  available: boolean
  enabled: boolean
  hotDays: number
  previewDays: number
  running: boolean
  lastRun: number
}

export type DataGovernanceView = {
  policy: DataGovernancePolicy
  archive: ArchiveRuntimeSummary
}

export type UpdateDataGovernanceRequest = {
  revision: number
  hotRetentionDays: number
  coldArchiveDays: number
  auditRetentionDays: number
  aiOutboundMode: AiOutboundMode
  maskEmail: boolean
  maskPhone: boolean
  maskTaxId: boolean
  maskBankAccount: boolean
  allowRawPayloadToAi: boolean
  allowExternalWebSearch: boolean
  allowedAiFields: string[]
}

export type RedactionPreviewResult = {
  aiOutboundMode: AiOutboundMode
  maskedFieldCount: number
  appliedRules: string[]
  sanitizedText: string
}

export const aiHealthApi = {
  health: () => api<AiHealthSnapshot>("/ai/health"),
  todayUsage: () => api<DailyCapabilityUsage[]>("/ai/usage/today"),
  resetCircuit: () => api<AiHealthSnapshot>("/ai/circuit/reset", { method: "POST" }),
}
