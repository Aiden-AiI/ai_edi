import { api, jsonRequest } from "./api"
export interface WebhookConfig {
  nodeId: string
  workflow: string
  enabled: boolean
  autoSend: boolean
  workflowEnabled: boolean
  authenticationRequired: boolean
  ipRestricted: boolean
  allowedIps: string[]
  tokenConfigured: boolean
  publicBaseUrl: string
  webhookPath: string
  legacyPath: string
  method: string
  contentType: string
  authorizationHeader: string
  maxBodyBytes: number
}
export interface WebhookInput {
  enabled: boolean
  autoSend: boolean
  authenticationRequired: boolean
  ipRestricted: boolean
  allowedIps: string[]
  webhookToken: string
  publicBaseUrl: string
}
const path = (partner: string, workflow: string, node: string) =>
  `/workflows/partners/${encodeURIComponent(partner)}/${encodeURIComponent(workflow)}/webhooks/${encodeURIComponent(node)}`
export const webhookApi = {
  get: (partner: string, workflow: string, node: string) =>
    api<WebhookConfig>(path(partner, workflow, node)),
  save: (
    partner: string,
    workflow: string,
    node: string,
    value: WebhookInput
  ) =>
    api<WebhookConfig>(
      path(partner, workflow, node),
      jsonRequest("PUT", value)
    ),
}
