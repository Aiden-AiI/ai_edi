import { api, jsonRequest, partnerPath } from "./api"
import type { MappingConfig, MappingPreview } from "@/types/mapping"
const path = (partner: string, workflow: string) =>
  partnerPath(partner) +
  "/workflows/" +
  encodeURIComponent(workflow) +
  "/mapping"
export const mappingApi = {
  get: (partner: string, workflow: string) =>
    api<MappingConfig>(path(partner, workflow)),
  save: (partner: string, workflow: string, draft: MappingConfig) =>
    api<MappingConfig>(path(partner, workflow), jsonRequest("PUT", draft)),
  source: (partner: string, workflow: string, body: FormData) =>
    api<MappingPreview>(path(partner, workflow) + "/source-template", {
      method: "POST",
      body,
    }),
  target: (partner: string, workflow: string, body: FormData) =>
    api<{
      template: Record<string, unknown>
      outputFormat: "X12" | "JSON"
      targetXmlTemplate?: string
    }>(path(partner, workflow) + "/target-template", { method: "POST", body }),
  preview: (partner: string, workflow: string, body: FormData) =>
    api<MappingPreview>(path(partner, workflow) + "/preview", {
      method: "POST",
      body,
    }),
}
