import { api, authHeaders, jsonRequest } from "./api"
export type AiModelView = {
  revision: number
  enabled: boolean
  provider: string
  baseUrl: string
  completionsPath: string
  model: string
  contextTokens: number
  maxOutputTokens: number
  temperature: number
  topP: number
  timeoutMs: number
  keyConfigured: boolean
  source: string
}
export const aiApi = {
  get: () => api<AiModelView>("/ai/model"),
  save: (config: AiModelView, apiKey: string) =>
    api<AiModelView>("/ai/model", jsonRequest("PUT", { ...config, apiKey })),
  test: () =>
    api<{ model: string; reply: string; elapsedMs: number }>("/ai/model/test", {
      method: "POST",
    }),
  providers: () =>
    api<ModelProviders>("/ai/model/providers").then((p) => ({
      revision: p?.revision ?? 0,
      items: Array.isArray(p?.items) ? p.items : [],
    })),
  saveProviders: (revision: number, items: ModelProviderDraft[]) =>
    api<ModelProviders>(
      "/ai/model/providers",
      jsonRequest("PUT", { revision, items })
    ),
  testProvider: (id: string) =>
    api<{ model: string; reply: string; elapsedMs: number }>(
      "/ai/model/providers/" + encodeURIComponent(id) + "/test",
      { method: "POST" }
    ),
  discoverModels: (
    id: string,
    draft: { baseUrl: string; modelsPath: string; apiKey: string }
  ) =>
    api<ModelDiscovery>(
      "/ai/model/providers/" + encodeURIComponent(id) + "/discover",
      jsonRequest("POST", draft)
    ),
  rolePolicy: () =>
    api<ModelRolePolicy>("/ai/agent/model-policy").then((p) => ({
      revision: p?.revision ?? 0,
      profiles: p?.profiles ?? {},
      prices: Array.isArray(p?.prices) ? p.prices : [],
    })),
  saveRolePolicy: (policy: ModelRolePolicy) =>
    api<ModelRolePolicy>("/ai/agent/model-policy", jsonRequest("PUT", policy)),
}

export type ModelProvider = {
  id: string
  name: string
  baseUrl: string
  completionsPath: string
  modelsPath?: string
  model: string
  keyConfigured: boolean
  models?: ModelSpec[]
}
export type ModelSpec = {
  id: string
  name: string
  contextTokens: number
  maxOutputTokens: number
}
export type ModelProviderDraft = Omit<ModelProvider, "keyConfigured"> & {
  apiKey: string
}
export type ModelProviders = { revision: number; items: ModelProvider[] }
export type DiscoveredModel = {
  id: string
  name: string
  contextTokens?: number
  maxOutputTokens?: number
}
export type ModelDiscovery = {
  models: DiscoveredModel[]
  metadataComplete: boolean
}
export type ModelRole = {
  model: string
  contextTokens: number
  maxOutputTokens: number
  providerId?: string
}
export type ModelRolePolicy = {
  revision: number
  profiles: Record<string, ModelRole>
  prices: unknown[]
}

export type IncidentView = {
  automatic: boolean
  running: boolean
  lastScan: string
  error: string
  findings: {
    incident: {
      key: string
      partner: string
      reference: string
      stage: string
      status: string
      timestamp: string
      category: string
      summary: string
    }
    playbook: {
      category: string
      model: string
      revision: number
      analysis: string
      analyzedAt: string
    } | null
  }[]
}
export const incidentAiApi = {
  get: () => api<IncidentView>("/ai/incidents"),
  configure: (automatic: boolean) =>
    api<IncidentView>(
      "/ai/incidents/config",
      jsonRequest("PUT", { automatic })
    ),
  scan: () => api<IncidentView>("/ai/incidents/scan", { method: "POST" }),
}

export type AiScope = {
  partner: string
  start: number
  end: number
  type: string
  order: string
  page: number
  size: number
}
export type Activity = {
  scope: AiScope
  indexComplete: boolean
  indexError: string
  total: number
  incoming: number
  outgoing: number
  duplicateReceipts: number
  httpErrors: number
  unconfirmed: number
  statuses: Record<string, number>
  duplicates: {
    kind: string
    partner: string
    reference: string
    receipts: number
    extra: number
    messageIds: number
    first: string
    last: string
  }[]
  events: import("@/types/edi").As2Event[]
  orders: import("@/types/edi").OrderJob[]
}
export type AiAnalysis = {
  id: string
  status: string
  scope: AiScope
  text: string
  error: string
  updatedAt: string
  evidence: LogResult[]
}
export type LogConnector = {
  revision: number
  enabled: boolean
  baseUrl: string
  organization: string
  stream: string
  authType: string
  username: string
  secretConfigured: boolean
  messageField: string
  serviceField: string
  orderField: string
  traceField: string
}
export type LogResult = {
  orderId: string
  start: number
  end: number
  status: string
  detail: string
  logs: {
    id: string
    timestamp: string
    service: string
    summary: string
    level: string
    trace?: string
    sourceLink?: string
  }[]
  sourceLink: string
  truncated: boolean
}
export type Conversation = {
  id: string
  partner: string
  title: string
  timestamp: string
}
export type AgentActionCard = {
  id: string
  type: string
  title: string
  summary: string
  actionLabel: string
  targetHash: string
  severity: string
  partnerCode: string
  docType: string
  targetId: string
}
export type ChatMessage = {
  intent?: AgentIntent | null
  execution?: AgentExecution | null
  modelSelection?: ModelRole | null
  id: string
  conversationId: string
  role: string
  text: string
  status: string
  planId: string
  references: { label: string; url: string }[]
  actionCards?: AgentActionCard[] | null
  timestamp: string
}
/** Instance-local answer preview; `from` is the offset of `text` within the current generation. */
export type LiveDelta = { generation: number; from: number; text: string }
export type LiveText = { generation: number; text: string }
export function applyLiveDelta(
  current: LiveText | undefined,
  delta: LiveDelta
): LiveText | undefined {
  if (delta.from === 0)
    return { generation: delta.generation, text: delta.text }
  if (!current || delta.generation !== current.generation) return undefined
  if (delta.from !== current.text.length) return current
  return { generation: current.generation, text: current.text + delta.text }
}
export async function streamChatMessage(
  conversationId: string,
  messageId: string,
  signal: AbortSignal,
  onMessage: (message: ChatMessage) => void,
  onDelta?: (delta: LiveDelta) => void
): Promise<void> {
  const path = `/api/admin/ai/conversations/${encodeURIComponent(conversationId)}/messages/${encodeURIComponent(messageId)}/stream`
  const response = await fetch(path, {
    headers: { ...authHeaders(), Accept: "text/event-stream" },
    signal,
  })
  if (
    !response.ok ||
    !response.body ||
    !(response.headers.get("content-type") || "").includes("text/event-stream")
  )
    throw new Error(`实时连接失败（HTTP ${response.status}）`)
  const reader = response.body.getReader()
  const decoder = new TextDecoder()
  let buffer = ""
  const consume = (frame: string) => {
    const lines = frame.split("\n")
    const event = lines
      .find((line) => line.startsWith("event:"))
      ?.slice(6)
      .trim()
    const data = lines
      .filter((line) => line.startsWith("data:"))
      .map((line) => line.slice(5).replace(/^ /, ""))
      .join("\n")
    if (!data) return
    if (event === "message") onMessage(JSON.parse(data) as ChatMessage)
    else if (event === "delta") onDelta?.(JSON.parse(data) as LiveDelta)
  }
  try {
    while (!signal.aborted) {
      const { value, done } = await reader.read()
      buffer = (buffer + decoder.decode(value, { stream: !done })).replace(
        /\r\n/g,
        "\n"
      )
      if (buffer.length > 1_048_576) throw new Error("实时消息超过大小上限")
      let boundary: number
      while ((boundary = buffer.indexOf("\n\n")) >= 0) {
        consume(buffer.slice(0, boundary))
        buffer = buffer.slice(boundary + 2)
      }
      if (done) break
    }
  } finally {
    await reader.cancel().catch(() => undefined)
  }
}
export type AgentPlan = {
  parentPlanId?: string | null
  id: string
  conversationId: string
  kind: string
  status: string
  fields: Record<string, string | boolean | number>
  missing: string[]
  detail: string
  timestamp: string
}
export type ConversationTaskState = {
  sourceMessageId: string
  expiresAt: number
  goal: AgentIntent["goals"][number] | null
  query: { hasMore: boolean; window: { page: number } } | null
  activeDraftId: string
  draftFields?: Record<string, unknown> | null
}
export const workbenchApi = {
  activity: (s: AiScope) =>
    api<Activity>(
      "/ai/activity?" +
        new URLSearchParams(Object.entries(s).map(([k, v]) => [k, String(v)]))
    ),
  analyze: (scope: AiScope) =>
    api<AiAnalysis>("/ai/analyses", jsonRequest("POST", scope)),
  analyses: (partner: string) =>
    api<AiAnalysis[]>("/ai/analyses?partner=" + encodeURIComponent(partner)),
  analysis: (id: string) =>
    api<AiAnalysis>("/ai/analyses/" + encodeURIComponent(id)),
  connector: () => api<LogConnector>("/ai/connectors/openobserve"),
  saveConnector: (c: LogConnector, secret: string) =>
    api<LogConnector>(
      "/ai/connectors/openobserve",
      jsonRequest("PUT", { ...c, secret })
    ),
  logs: (order: string, start: number, end: number) =>
    api<LogResult>(
      "/ai/order-logs",
      jsonRequest("POST", { order, start, end })
    ),
  conversations: (partner: string) =>
    api<Conversation[]>(
      "/ai/conversations?partner=" + encodeURIComponent(partner)
    ),
  createConversation: (partner: string) =>
    api<Conversation>("/ai/conversations", jsonRequest("POST", { partner })),
  messages: (id: string) =>
    api<ChatMessage[]>(
      "/ai/conversations/" + encodeURIComponent(id) + "/messages"
    ),
  send: (
    id: string,
    text: string,
    webSearch = false,
    providerId?: string,
    model?: string
  ) =>
    api<ChatMessage>(
      "/ai/conversations/" + encodeURIComponent(id) + "/messages",
      jsonRequest("POST", {
        text,
        webSearch,
        ...(providerId && model ? { providerId, model } : {}),
      })
    ),
  taskState: (id: string) =>
    api<ConversationTaskState>(
      "/ai/conversations/" + encodeURIComponent(id) + "/task-state"
    ),
  plan: (id: string) => api<AgentPlan>("/ai/plans/" + encodeURIComponent(id)),
  apply: (id: string) =>
    api<AgentPlan>(
      "/ai/plans/" + encodeURIComponent(id) + "/apply",
      jsonRequest("POST", { confirmed: true })
    ),
  supplement: (id: string, fields: Record<string, string | boolean>) =>
    api<AgentPlan>(
      "/ai/plans/" + encodeURIComponent(id) + "/fields",
      jsonRequest("POST", { fields })
    ),
}

export type McpConnector = {
  revision: number
  enabled: boolean
  baseUrl: string
  gatewayId: string
  protocolVersion: string
  secretConfigured: boolean
}
export const mcpApi = {
  logs: (order: string, start: number, end: number) =>
    api<LogResult>(
      "/ai/connectors/mcp/order-logs",
      jsonRequest("POST", { order, start, end })
    ),
  get: () => api<McpConnector>("/ai/connectors/mcp"),
  save: (config: McpConnector, secret: string) =>
    api<McpConnector>(
      "/ai/connectors/mcp",
      jsonRequest("PUT", { ...config, secret })
    ),
  tools: () =>
    api<{ name: string; description: string; allowed: boolean }[]>(
      "/ai/connectors/mcp/tools",
      { method: "POST" }
    ),
}

export type AgentSettings = {
  revision: number
  maxIterations: number
  maxToolCalls: number
  timeoutMs: number
}
export type AgentIntentSettings = {
  revision: number
  mode: "OFF" | "ENFORCE"
  timeoutMs: number
}
export type AgentIntent = {
  schemaVersion: number
  source: string
  dialogueAct: string
  route: "DIRECT" | "EXECUTE" | "CLARIFY" | "UNSUPPORTED"
  reasonCode: string
  policyVersion: string
  modelCalls: number
  allowedTools: string[]
  goals: {
    goalId: string
    type: string
    dependsOn: string[]
    slots: Record<string, unknown>
    slotEvidence: { path: string; source: string; text: string }[]
    missingSlots: string[]
    ambiguities: string[]
    status: string
  }[]
}
export type AgentStep = {
  goalId?: string | null
  observationId?: string | null
  outcome?: {
    status:
      "SUCCESS" | "EMPTY" | "PARTIAL" | "ERROR" | "TIMEOUT" | "UNKNOWN_EFFECT"
    businessStatus: string
    errorCode: string
    retryable: boolean
    data?: Record<string, unknown> | null
  } | null
  sequence: number
  iteration: number
  kind: string
  status: string
  title: string
  tool: string
  summary: string
  arguments: string
  result: string
  startedAt: string
  elapsedMs: number
  modelCallId?: string | null
}
export type AgentModelCall = AgentTelemetry["modelCalls"][number]
export type AgentTelemetry = {
  replans?: {
    revision: number
    iteration: number
    goalId: string
    reason: string
    retainedGoals: string[]
    disabledGoals: string[]
    eligibleGoals: string[]
  }[]
  resume?: {
    sourceTaskId: string
    rootTaskId: string
    resumeDepth: number
    retainedGoals: number
  } | null
  modelCalls: {
    requestId: string
    phase: string
    requestedModel: string
    reportedModel?: string | null
    status: string
    elapsedMs: number
    inputBytes: number
    outputLimit: number
    usage: {
      inputTokens?: number | null
      outputTokens?: number | null
      cachedInputTokens?: number | null
      cacheWriteTokens?: number | null
      reasoningTokens?: number | null
      source: string
    }
    estimatedCost?: number | null
    currency?: string | null
    priceVersion?: string | null
    firstTokenMs?: number | null
    provider?: string | null
    streamed?: boolean | null
  }[]
  context?: {
    configuredWindow: number
    outputReserve: number
    inputByteUpperBound: number
    inputLimit: number
    compressionTrigger: number
    compressionTarget: number
    compactedResults: number
    countingMethod: string
  } | null
  plan: {
    goalId: string
    intent: string
    tool: string
    dependsOn: string[]
    status: string
    attempts: number
  }[]
  evidence: {
    id: string
    tool: string
    arguments: string
    status: string
    text: string
    truncated: boolean
  }[]
}
export type AgentExecution = {
  telemetry?: AgentTelemetry | null
  status: string
  iteration: number
  maxIterations: number
  toolCalls: number
  maxToolCalls: number
  stopReason: string
  startedAt: string
  elapsedMs: number
  steps: AgentStep[]
}
export type AgentResumeAvailability = {
  canResume: boolean
  reason: string
  completedGoals: number
  pendingGoals: number
  resumeDepth: number
  resumedMessageId: string
}
export type AgentTaskEvent = {
  version: number
  sequence: number
  taskId: string
  conversationId: string
  type: string
  timestamp: string
  stepSequence: number
  iteration: number
  goalId: string
  tool: string
  attempt: number
  previousStatus: string
  status: string
  observationId: string
  sourceTaskId: string
  outcomeStatus: string
  retryable: boolean
}
export type AgentTaskEventPage = {
  events: AgentTaskEvent[]
  nextSequence: number
  hasMore: boolean
}
export type ExternalMcp = {
  id: string
  revision: number
  name: string
  enabled: boolean
  url: string
  protocolVersion: string
  authType: string
  secretConfigured: boolean
  allowedTools: string[]
}
export type ExternalTool = {
  name: string
  description: string
  inputSchema: Record<string, unknown>
  readOnly: boolean
  allowed: boolean
}
export type ExternalCatalog = {
  serverId: string
  tools: ExternalTool[]
  discoveredAt: string
}
export type AgentArchiveKind =
  | "AGENT_TASK_EVENT"
  | "AGENT_STEP"
  | "AGENT_ATTEMPT"
  | "AGENT_EVIDENCE"
  | "AI_MODEL_USAGE"
export type AgentArchivePolicy = {
  enabled: boolean
  eventDays: number
  evidenceDays: number
  usageDays: number
}
export type AgentArchiveUsage = {
  kind: AgentArchiveKind
  activeRecords: number
  archivedRecords: number
  activeCharacters: number
  archivedCharacters: number
}
export type AgentArchiveRun = {
  batchId: string
  kind: AgentArchiveKind
  records: number
  archivedAt: number
}
export type AgentArchiveCheckPage = {
  batchId: string
  records: {
    id: string
    status: "VERIFIED" | "LEGACY_UNVERIFIED" | "CORRUPT"
  }[]
  nextCursor: string
  hasMore: boolean
}
export type AgentArchiveBatch = {
  dryRun: boolean
  kind: AgentArchiveKind
  batchId: string
  scanned: number
  eligible: number
  archived: number
  protectedRecords: number
  nextCursor: string
  hasMore: boolean
  eligibleIds: string[]
}
export const agentApi = {
  archivePolicy: () => api<AgentArchivePolicy>("/ai/agent/archive/config"),
  archiveUsage: () => api<AgentArchiveUsage[]>("/ai/agent/archive/stats"),
  archiveRuns: () => api<AgentArchiveRun[]>("/ai/agent/archive/runs?limit=20"),
  archiveVerify: (batchId: string, cursor = "", limit = 50) =>
    api<AgentArchiveCheckPage>(
      "/ai/agent/archive/verify?batchId=" +
        encodeURIComponent(batchId) +
        "&cursor=" +
        encodeURIComponent(cursor) +
        "&limit=" +
        limit
    ),
  archivePreview: (kind: AgentArchiveKind, cursor = "", limit = 50) =>
    api<AgentArchiveBatch>(
      "/ai/agent/archive?kind=" +
        encodeURIComponent(kind) +
        "&cursor=" +
        encodeURIComponent(cursor) +
        "&limit=" +
        limit
    ),
  archiveBatch: (kind: AgentArchiveKind, cursor = "", limit = 50) =>
    api<AgentArchiveBatch>(
      "/ai/agent/archive?kind=" +
        encodeURIComponent(kind) +
        "&cursor=" +
        encodeURIComponent(cursor) +
        "&limit=" +
        limit,
      jsonRequest("POST", {})
    ),
  taskEvents: (
    conversation: string,
    id: string,
    afterSequence = 0,
    limit = 50
  ) =>
    api<AgentTaskEventPage>(
      "/ai/conversations/" +
        encodeURIComponent(conversation) +
        "/messages/" +
        encodeURIComponent(id) +
        "/events?afterSequence=" +
        afterSequence +
        "&limit=" +
        limit
    ),
  intentSettings: () => api<AgentIntentSettings>("/ai/agent/intent/settings"),
  saveIntentSettings: (value: AgentIntentSettings) =>
    api<AgentIntentSettings>(
      "/ai/agent/intent/settings",
      jsonRequest("PUT", value)
    ),
  settings: () => api<AgentSettings>("/ai/agent/settings"),
  saveSettings: (value: AgentSettings) =>
    api<AgentSettings>("/ai/agent/settings", jsonRequest("PUT", value)),
  servers: () => api<ExternalMcp[]>("/ai/mcp/servers"),
  saveServer: (value: ExternalMcp, secret: string) =>
    api<ExternalMcp>(
      "/ai/mcp/servers",
      jsonRequest("PUT", { ...value, secret })
    ),
  catalog: (id: string) =>
    api<ExternalCatalog>(
      "/ai/mcp/servers/" + encodeURIComponent(id) + "/tools"
    ),
  discover: (id: string) =>
    api<ExternalCatalog>(
      "/ai/mcp/servers/" + encodeURIComponent(id) + "/discover",
      jsonRequest("POST", {})
    ),
  cancel: (conversation: string, id: string) =>
    api<ChatMessage>(
      "/ai/conversations/" +
        encodeURIComponent(conversation) +
        "/messages/" +
        encodeURIComponent(id) +
        "/cancel",
      jsonRequest("POST", {})
    ),
  resumeStatus: (conversation: string, id: string) =>
    api<AgentResumeAvailability>(
      "/ai/conversations/" +
        encodeURIComponent(conversation) +
        "/messages/" +
        encodeURIComponent(id) +
        "/resume"
    ),
  resume: (conversation: string, id: string) =>
    api<ChatMessage>(
      "/ai/conversations/" +
        encodeURIComponent(conversation) +
        "/messages/" +
        encodeURIComponent(id) +
        "/resume",
      jsonRequest("POST", {})
    ),
}
