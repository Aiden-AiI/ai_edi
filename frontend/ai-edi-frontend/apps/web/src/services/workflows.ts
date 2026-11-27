import { api, jsonRequest } from "./api"
export interface WorkflowDefinition {
  code: string
  name: string
  installed: boolean
  enabled: boolean
  revision: number
  nodes: string[]
}
const path = (code: string) => "/workflows/partners/" + encodeURIComponent(code)
export const workflowsApi = {
  list: (code: string) => api<WorkflowDefinition[]>(path(code)),
  update846: (code: string, enabled: boolean, revision: number) =>
    api(path(code) + "/846", jsonRequest("PUT", { enabled, revision })),
  update856: (code: string, enabled: boolean, revision: number) =>
    api(path(code) + "/856", jsonRequest("PUT", { enabled, revision })),
  update810: (code: string, enabled: boolean, revision: number) =>
    api(path(code) + "/810", jsonRequest("PUT", { enabled, revision })),
  attach855: (code: string) => api(path(code) + "/855", { method: "POST" }),
  update855: (code: string, enabled: boolean, revision: number) =>
    api(path(code) + "/855", jsonRequest("PUT", { enabled, revision })),
}
export interface WorkflowGraph {
  schemaVersion?: number
  name: string
  documentType: string
  nodes: {
    id: string
    port: string
    label: string
    x: number
    y: number
    direction?: "DECODE" | "ENCODE" | null
  }[]
  edges: { source: string; target: string }[]
}
export interface WorkflowDesign {
  code: string
  revision: number
  draft: WorkflowGraph
  published: WorkflowGraph | null
}
export const workflowDesignApi = {
  get: (partner: string, code: string) =>
    api<WorkflowDesign | null>(
      path(partner) + "/" + encodeURIComponent(code) + "/design"
    ),
  save: (
    partner: string,
    code: string,
    revision: number,
    graph: WorkflowGraph
  ) =>
    api<WorkflowDesign>(
      path(partner) + "/" + encodeURIComponent(code) + "/design",
      jsonRequest("PUT", { revision, graph })
    ),
  validate: (partner: string, code: string, graph: WorkflowGraph) =>
    api<{ executable: boolean; detail: string }>(
      path(partner) + "/" + encodeURIComponent(code) + "/validate",
      jsonRequest("POST", graph)
    ),
  publish: (partner: string, code: string, revision: number) =>
    api<WorkflowDesign>(
      path(partner) + "/" + encodeURIComponent(code) + "/publish",
      jsonRequest("POST", { revision })
    ),
}
