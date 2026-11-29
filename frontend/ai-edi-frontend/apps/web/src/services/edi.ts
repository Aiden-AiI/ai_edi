import type {
  AiSampleResult,
  MappingConfig,
  MappingPreview,
} from "@/types/mapping"
import { api, jsonRequest, partnerPath } from "./api"
import type {
  Partner,
  X12Configuration,
  X12AckRecord,
  OrderTrace,
  EventPage,
  Certificate,
  DocumentRule,
  SelfIdentity,
  Policy,
  As2Event,
  Readiness,
  TestMessage,
  OrderConfig,
  HttpNodeConfig,
  HttpPreset,
  OrderJob,
  OrderSource,
  Page,
  Run,
  Preview,
  Workflow,
} from "@/types/edi"
export const partnersApi = {
  list: () => api<Partner[]>("/partners"),
  get: (code: string) => api<Partner>("/partners/" + encodeURIComponent(code)),
  save: (p: Partner, editing: boolean) =>
    api<Partner>(
      "/partners" + (editing ? "/" + encodeURIComponent(p.partnerCode) : ""),
      jsonRequest(editing ? "PUT" : "POST", p)
    ),
  certificates: (c: string) =>
    api<Certificate[]>("/partners/" + encodeURIComponent(c) + "/certificates"),
  uploadCertificate: (c: string, data: FormData) =>
    api<Certificate>("/partners/" + encodeURIComponent(c) + "/certificates", {
      method: "POST",
      body: data,
    }),
  rules: (c: string) =>
    api<DocumentRule[]>("/partners/" + encodeURIComponent(c) + "/rules"),
  saveRule: (c: string, rule: DocumentRule) =>
    api<DocumentRule>(
      "/partners/" + encodeURIComponent(c) + "/rules",
      jsonRequest("PUT", rule)
    ),
}
export const as2Api = {
  self: () => api<SelfIdentity>("/as2/self"),
  create: (body: FormData) =>
    api<SelfIdentity>("/as2/self", { method: "POST", body }),
  address: (publicBaseUrl: string) =>
    api<SelfIdentity>(
      "/as2/self/address",
      jsonRequest("PUT", { publicBaseUrl })
    ),
  restartTunnel: () =>
    api<SelfIdentity>("/as2/self/tunnel", { method: "POST" }),
  policy: (c: string) => api<Policy | null>(partnerPath(c) + "/policy"),
  savePolicy: (c: string, p: Policy) =>
    api<Policy>(partnerPath(c) + "/policy", jsonRequest("PUT", p)),
  eventsCursor: (c: string, params: URLSearchParams) =>
    api<{
      items: EventPage["items"]
      nextCursor: string | null
      hasMore: boolean
      since: number
      until: number
    }>(partnerPath(c) + "/events-cursor?" + params),
  eventsPage: (c: string, params: URLSearchParams) =>
    api<EventPage>(partnerPath(c) + "/events-page?" + params),
  events: (c: string) => api<As2Event[]>(partnerPath(c) + "/events"),
  readiness: (c: string) => api<Readiness>(partnerPath(c) + "/readiness"),
  sample: (c: string, direction: string) =>
    api<TestMessage>(
      partnerPath(c) +
        "/test-message?direction=" +
        encodeURIComponent(direction),
      { method: "POST" }
    ),
  send: (c: string, body: FormData) =>
    api<{ status: string }>(partnerPath(c) + "/send-test", {
      method: "POST",
      body,
    }),
}
export const ordersApi = {
  mapping: (c: string) =>
    api<MappingConfig>(partnerPath(c) + "/order850/workflow/mapping"),
  saveMapping: (c: string, body: MappingConfig) =>
    api<MappingConfig>(
      partnerPath(c) + "/order850/workflow/mapping",
      jsonRequest("PUT", body)
    ),
  mappingSourceTemplate: (c: string, body: FormData) =>
    api<MappingPreview>(
      partnerPath(c) + "/order850/workflow/mapping/source-template",
      { method: "POST", body }
    ),
  mappingPreview: (c: string, body: FormData) =>
    api<MappingPreview>(partnerPath(c) + "/order850/workflow/mapping/preview", {
      method: "POST",
      body,
    }),
  mappingAiFromSample: (c: string, body: FormData) =>
    api<AiSampleResult>(
      partnerPath(c) + "/order850/workflow/mapping/ai-from-sample",
      { method: "POST", body }
    ),
  mappingAiStatus: (c: string) =>
    api<{ configured: boolean; model?: string }>(
      partnerPath(c) + "/order850/workflow/mapping/ai-status"
    ),
  mappingAiDraft: (c: string, instruction: string, draft: MappingConfig) =>
    api<MappingConfig>(
      partnerPath(c) + "/order850/workflow/mapping/ai-draft",
      jsonRequest("POST", { instruction, draft })
    ),

  trace: (c: string, id: string) =>
    api<OrderTrace>(
      "/order850/jobs/" +
        encodeURIComponent(id) +
        "/trace?partner=" +
        encodeURIComponent(c)
    ),
  jobs: (params: URLSearchParams) =>
    api<Page<OrderJob>>("/order850/jobs?" + params),
  sources: (params: URLSearchParams) =>
    api<Page<OrderSource>>("/order850/sources?" + params),
  run: (c: string, id: string) =>
    api<Run>(
      "/order850/runs/" +
        encodeURIComponent(id) +
        "?partner=" +
        encodeURIComponent(c)
    ),
  config: (c: string) => api<OrderConfig>(partnerPath(c) + "/order850/config"),
  saveConfig: (c: string, body: OrderConfig) =>
    api<OrderConfig>(
      partnerPath(c) + "/order850/config",
      jsonRequest("PUT", body)
    ),
  preview: (c: string, body: FormData) =>
    api<Preview>(partnerPath(c) + "/order850/preview", {
      method: "POST",
      body,
    }),
  push: (c: string, id: string, confirmed: boolean) =>
    api<OrderJob>(
      partnerPath(c) + "/order850/jobs/" + encodeURIComponent(id) + "/push",
      jsonRequest("POST", { confirmed })
    ),
  batch: (c: string, ids: string[], confirmed: boolean) =>
    api<OrderJob[]>(
      partnerPath(c) + "/order850/jobs/push-batch",
      jsonRequest("POST", { ids, confirmed })
    ),
  reconcile: (
    c: string,
    id: string,
    body: { delivered: boolean; confirmed: boolean; evidence: string }
  ) =>
    api<OrderJob>(
      "/order850/jobs/" +
        encodeURIComponent(id) +
        "/reconcile?partner=" +
        encodeURIComponent(c),
      jsonRequest("POST", body)
    ),
  httpNode: (c: string) =>
    api<HttpNodeConfig>(partnerPath(c) + "/order850/workflow/http"),
  saveHttpNode: (c: string, body: HttpNodeConfig) =>
    api<HttpNodeConfig>(
      partnerPath(c) + "/order850/workflow/http",
      jsonRequest("PUT", body)
    ),
  workflow: (c: string) => api<Workflow>(partnerPath(c) + "/order850/workflow"),
  saveWorkflow: (c: string, enabled: boolean, revision: number) =>
    api<Workflow>(
      partnerPath(c) + "/order850/workflow",
      jsonRequest("PUT", { enabled, revision })
    ),
  runs: (c: string) => api<Run[]>(partnerPath(c) + "/order850/runs"),
}

export const x12Api = {
  config: (c: string) =>
    api<X12Configuration>("/x12/partners/" + encodeURIComponent(c) + "/config"),
  save: (c: string, value: X12Configuration) =>
    api<X12Configuration>(
      "/x12/partners/" + encodeURIComponent(c) + "/config",
      jsonRequest("PUT", value)
    ),
  records: (c: string) =>
    api<X12AckRecord[]>(
      "/x12/partners/" + encodeURIComponent(c) + "/ack-records"
    ),
}

export const httpPresetsApi = {
  list: () => api<HttpPreset[]>("/http-presets"),
  save: (preset: Omit<HttpPreset, "id" | "builtin">) =>
    api<HttpPreset>("/http-presets", jsonRequest("POST", preset)),
}

export interface PartnerGuideElementRule {
  segmentTag: string
  position: number
  required: boolean
  allowedValues: string[]
  minLength?: number | null
  maxLength?: number | null
  description?: string
}

export interface PartnerGuideSpec {
  orgId: string
  partnerCode: string
  docType: string
  direction: string
  version: number
  locked: boolean
  onViolation: "REJECT" | "WARN"
  requiredSegments: string[]
  elementRules: PartnerGuideElementRule[]
  updatedBy: string
  updatedAt: number
  persisted?: boolean
}

export interface X12ReadableElement {
  position: number
  code: string
  name: string
  value: string
  codeMeaning: string
  hasError: boolean
  errorMessage: string
}

export interface X12ValidationErrorItem {
  position: number
  segmentTag: string
  location: string
  code: string
  message: string
}

export interface X12ReadableSegment {
  segmentPosition: number
  transactionSetCode: string
  transactionControlNumber: string
  tag: string
  tagName: string
  elements: X12ReadableElement[]
  errors: X12ValidationErrorItem[]
}

export interface X12ReadableDocument {
  docType: string
  interchangeControlNumber: string
  senderId: string
  receiverId: string
  totalSegments: number
  displayedSegments: number
  truncated: boolean
  guideApplied: boolean
  guideSummary: string
  segments: X12ReadableSegment[]
  errors: X12ValidationErrorItem[]
}

export interface As2EventIndexStatus {
  available: boolean
  complete: boolean
  error: string
  querySource: string
}

export interface PartnerGuideDiffView {
  partnerCode: string
  docType: string
  direction: string
  baselineVersion: number
  diff: {
    addedRequiredSegments: string[]
    removedRequiredSegments: string[]
    observedNewSegmentsInSample: string[]
    missingRequiredInSample: string[]
    ruleChanges: { target: string; changeType: string; detail: string }[]
    mappingActionHints: string[]
  }
  aiAssisted: boolean
  mappingDraftAdvice: string
}

export const partnerGuidesApi = {
  list: (code: string) =>
    api<PartnerGuideSpec[]>(
      "/partners/" + encodeURIComponent(code) + "/guides"
    ),
  get: (code: string, docType: string, direction = "INBOUND") =>
    api<PartnerGuideSpec>(
      "/partners/" +
        encodeURIComponent(code) +
        "/guides/" +
        encodeURIComponent(docType) +
        "?direction=" +
        encodeURIComponent(direction)
    ),
  save: (
    code: string,
    docType: string,
    body: {
      version: number
      locked: boolean
      onViolation: "REJECT" | "WARN"
      requiredSegments: string[]
      elementRules: PartnerGuideElementRule[]
      direction: string
    }
  ) =>
    api<PartnerGuideSpec>(
      "/partners/" +
        encodeURIComponent(code) +
        "/guides/" +
        encodeURIComponent(docType),
      jsonRequest("PUT", body)
    ),
  dryRun: (
    code: string,
    docType: string,
    body: {
      x12Text: string
      direction?: string
      guide?: {
        version?: number
        locked?: boolean
        onViolation?: "REJECT" | "WARN"
        requiredSegments?: string[]
        elementRules?: PartnerGuideElementRule[]
        direction?: string
      }
      maxSegments?: number
    }
  ) =>
    api<X12ReadableDocument>(
      "/partners/" +
        encodeURIComponent(code) +
        "/guides/" +
        encodeURIComponent(docType) +
        "/dry-run",
      jsonRequest("POST", body)
    ),
  diff: (
    code: string,
    docType: string,
    body: {
      direction?: string
      candidateGuide?: {
        version?: number
        locked?: boolean
        onViolation?: "REJECT" | "WARN"
        requiredSegments?: string[]
        elementRules?: PartnerGuideElementRule[]
        direction?: string
      }
      sampleX12?: string
    }
  ) =>
    api<PartnerGuideDiffView>(
      "/partners/" +
        encodeURIComponent(code) +
        "/guides/" +
        encodeURIComponent(docType) +
        "/diff",
      jsonRequest("POST", body)
    ),
}

export const readableX12Api = {
  partnerEventReadable: (
    partnerCode: string,
    eventId: string,
    maxSegments = 2000
  ) =>
    api<X12ReadableDocument>(
      partnerPath(partnerCode) +
        "/events/" +
        encodeURIComponent(eventId) +
        "/readable?maxSegments=" +
        maxSegments
    ),
  eventReadable: (eventId: string, maxSegments = 2000) =>
    api<X12ReadableDocument>(
      "/as2/events/" +
        encodeURIComponent(eventId) +
        "/readable?maxSegments=" +
        maxSegments
    ),
  indexStatus: () => api<As2EventIndexStatus>("/as2/index/status"),
}
