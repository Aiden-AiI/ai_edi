import type { ArchiveTier } from "./archive"
import { api } from "./api"
export type PortSide = "INPUT" | "OUTPUT"
export type PortEntry = {
  id: string
  partner: string
  workflow: string
  nodeId: string
  port: string
  side: PortSide
  executionId: string
  reference: string
  format: string
  status: string
  timestamp: number
  revision: number
  origin: string
  detail: string
  bytes: number
  sha256: string
  rawAvailable: boolean
}
export type PortPage = {
  items: PortEntry[]
  total: number
  page: number
  size: number
  importing: boolean
  importError: string
}
export type PortCursorPage = Omit<PortPage, "total" | "page" | "size"> & {
  nextCursor: string | null
  hasMore: boolean
  since: number
  until: number
}
export type PortRaw = {
  entry: PortEntry
  body: string | null
  base64: string | null
  downloadUrl?: string | null
}
const path = (partner: string, workflow: string, node: string) =>
  `/workflows/partners/${encodeURIComponent(partner)}/${encodeURIComponent(workflow)}/ports/${encodeURIComponent(node)}/logs`
export const portLogsApi = {
  cursor: (
    partner: string,
    workflow: string,
    node: string,
    side: PortSide,
    search: string,
    size: number,
    cursor: string,
    since: string | undefined,
    until: string | undefined,
    tier: ArchiveTier = "ACTIVE"
  ) =>
    api<PortCursorPage>(
      path(partner, workflow, node) +
        "/cursor?" +
        new URLSearchParams({
          side,
          search,
          size: String(size),
          cursor,
          ...(since ? { since } : {}),
          ...(until ? { until } : {}),
          tier,
        })
    ),
  list: (
    partner: string,
    workflow: string,
    node: string,
    side: PortSide,
    search: string,
    page: number,
    size: number
  ) =>
    api<PortPage>(
      path(partner, workflow, node) +
        "?" +
        new URLSearchParams({
          side,
          search,
          page: String(page),
          size: String(size),
        })
    ),
  raw: (partner: string, workflow: string, node: string, id: string) =>
    api<PortRaw>(path(partner, workflow, node) + "/" + encodeURIComponent(id)),
}
