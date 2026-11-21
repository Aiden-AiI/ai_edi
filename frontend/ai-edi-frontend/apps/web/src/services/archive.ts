import { api, jsonRequest } from "./api"
export type ArchiveTier = "ACTIVE" | "HISTORY"
export type ArchivePolicy = {
  enabled: boolean
  hotDays: number
  batchSize: number
  intervalMs: number
  previewDays: number
  revision: number
}
export type ArchiveStatus = {
  policy: ArchivePolicy
  running: boolean
  lastRun: number
  events: number
  ports: number
  scanned: number
  skipped: number
  error: string
}
export type CleanupPreview = {
  logId: string
  partner: string
  workflow: string
  timestamp: number
  payloadHash: string | null
  bytes: number
  sqlReferenced: boolean
  reason: string
}
export const archiveApi = {
  get: () => api<ArchiveStatus>("/edi/archive"),
  save: (policy: ArchivePolicy) =>
    api<ArchivePolicy>("/edi/archive", jsonRequest("PUT", policy)),
  run: () =>
    api<ArchiveStatus>(
      "/edi/archive/run",
      jsonRequest("POST", { confirmed: true })
    ),
  preview: () => api<CleanupPreview[]>("/edi/archive/cleanup-preview?limit=20"),
}
