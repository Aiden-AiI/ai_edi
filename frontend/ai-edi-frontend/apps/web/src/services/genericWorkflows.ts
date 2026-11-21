import { api, jsonRequest } from "./api"
export type JsonValue =
  null | boolean | number | string | JsonValue[] | { [key: string]: JsonValue }
export type NodeStatus =
  | "RUNNING"
  | "SUCCESS"
  | "FAILED"
  | "RETRYABLE"
  | "WAITING_EXTERNAL"
  | "UNCONFIRMED"
  | "SKIPPED"
export interface GenericNode {
  id: string
  type: string
  name: string
  configuration: JsonValue
  x: number
  y: number
}
export interface GenericDefinition {
  code: string
  name: string
  description: string
  direction: "OUTBOUND"
  partnerId: string
  transactionSet: string
  x12Version: string
  usageIndicator: "T"
  nodes: GenericNode[]
  edges: { source: string; target: string; branch: string | null }[]
}
export interface GenericDraft {
  enabled: boolean
  revision: number
  status: "DRAFT" | "VALIDATED" | "PUBLISHED" | "DISABLED"
  publishedRevision: number
  definition: GenericDefinition
}
export interface ArtifactReference {
  artifactId: string
  mediaType: string
  size: number
}
export interface NodeEvidence {
  nodeId: string
  type: string
  status: NodeStatus
  attempt: number
  input?: ArtifactReference
  output?: ArtifactReference
  error?: string
  startedAt?: string
  endedAt?: string
  branch?: string
}
export interface GenericExecution {
  executionId: string
  partner: string
  workflow: string
  revision: number
  status: NodeStatus
  nodes: Record<string, NodeEvidence>
  error?: string
  startedAt: string
  endedAt?: string
}
const prefix = "/generic-workflows"
const path = (partner: string, code: string) =>
  `${prefix}/partners/${encodeURIComponent(partner)}/${encodeURIComponent(code)}`
export const genericWorkflowsApi = {
  template: () => api<GenericDefinition>(prefix + "/templates/invoice"),
  sample: () => api<JsonValue>(prefix + "/samples/invoice"),
  get: (partner: string, code: string) =>
    api<GenericDraft | null>(path(partner, code)),
  save: (
    partner: string,
    code: string,
    revision: number,
    definition: GenericDefinition
  ) =>
    api<GenericDraft>(
      path(partner, code),
      jsonRequest("PUT", { revision, definition })
    ),
  validate: (partner: string, code: string, revision: number) =>
    api<GenericDraft>(
      path(partner, code) + "/validate",
      jsonRequest("POST", { revision })
    ),
  publish: (partner: string, code: string, revision: number) =>
    api<GenericDraft>(
      path(partner, code) + "/publish",
      jsonRequest("POST", { revision })
    ),
  disable: (partner: string, code: string, revision: number) =>
    api<GenericDraft>(
      path(partner, code) + "/disable",
      jsonRequest("POST", { revision })
    ),
  run: (
    partner: string,
    code: string,
    revision: number,
    idempotencyKey: string,
    payload: JsonValue
  ) =>
    api<GenericExecution>(
      path(partner, code) + "/test",
      jsonRequest("POST", { revision, idempotencyKey, payload })
    ),
  history: (partner: string, code: string) =>
    api<GenericExecution[]>(path(partner, code) + "/executions"),
  artifact: (
    partner: string,
    code: string,
    execution: string,
    artifact: string
  ) =>
    api<JsonValue>(
      `${path(partner, code)}/executions/${encodeURIComponent(execution)}/artifacts/${encodeURIComponent(artifact)}`
    ),
  schema: (id: string, revision: number) =>
    api<JsonValue>(`${prefix}/schemas/${encodeURIComponent(id)}/${revision}`),
  saveSchema: (id: string, revision: number, document: JsonValue) =>
    api<JsonValue>(
      `${prefix}/schemas/${encodeURIComponent(id)}/${revision}`,
      jsonRequest("PUT", document)
    ),
}
