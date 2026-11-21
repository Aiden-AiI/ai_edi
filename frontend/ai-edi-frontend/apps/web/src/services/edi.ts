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
