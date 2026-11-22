import { api, jsonRequest } from "./api"
import type { AckView } from "@/components/edi/FunctionalAck"
import type { RawMessage } from "@/components/edi/RawMessageDialog"
export interface InventoryProfile {
  sku: string
  description: string
  quantity: string
  price: string
  retailPrice: string
  vendor: string
  warehouses: Record<string, string>
}
export interface InventoryConfig {
  installed: boolean
  enabled: boolean
  revision: number
  webhookEnabled: boolean
  autoSend: boolean
  profile: InventoryProfile
}
export type GateMode = "WARN_ONLY" | "BLOCK"
export type GateStatus =
  | "PASSED"
  | "WARNED"
  | "BLOCKED"
  | "APPROVED"
  | "REJECTED"

export interface GateViolation {
  errorCode: string
  metric: string
  actualValue: string
  baselineValue: string
  thresholdPct: number
  observedPct: number
  message: string
}

export interface GateSummary {
  status: GateStatus
  mode: GateMode
  skuCount: number
  prevSkuCount: number | null
  totalQty: number
  prevTotalQty: number | null
  zeroSkuRatio: number
  violationCount: number
  decidedBy: string
  decisionNote: string
}

export interface GateRecord {
  id: string
  orgId: string
  partnerCode: string
  batchId: string
  mode: GateMode
  status: GateStatus
  skuCount: number
  prevSkuCount: number | null
  totalQty: number
  prevTotalQty: number | null
  zeroSkuCount: number
  zeroSkuRatio: number
  violations: GateViolation[]
  decidedBy: string
  decisionNote: string
  createdAt: number
  decidedAt: number | null
}

export interface GatePolicyConfig {
  orgId: string
  partnerCode: string
  mode: GateMode
  skuDropPct: number
  qtyChangePct: number
  zeroRatioPct: number
  updatedBy: string
  updatedAt: number
}

export interface GateDetailResponse {
  record: GateRecord
  policy: GatePolicyConfig
}

export interface GateDecisionResponse {
  job: InventoryJob
  gate: GateRecord
}

export interface InventoryJob {
  id: string
  partner: string
  filename: string
  requestKey: string
  sha256: string
  bytes: number
  status: string
  items: number
  detail: string
  eventId: string | null
  createdAt: number
  updatedAt: number
  functionalAck: AckView | null
  gate?: GateSummary | null
}
const base = (partner: string) =>
  "/inventory846/partners/" + encodeURIComponent(partner)
const uploadFilename = (batchKey: string) => `inventory-${batchKey}.csv`
export const inventoryApi = {
  config: (p: string) => api<InventoryConfig>(base(p) + "/configuration"),
  save: (p: string, c: InventoryConfig) =>
    api<InventoryConfig>(
      base(p) + "/configuration",
      jsonRequest("PUT", {
        revision: c.revision,
        enabled: c.enabled,
        profile: c.profile,
      })
    ),
  list: (partner: string, search: string, page: number, size: number) =>
    api<{ items: InventoryJob[]; total: number; page: number; size: number }>(
      "/inventory846?" +
        new URLSearchParams({
          partner,
          search,
          page: String(page),
          size: String(size),
        })
    ),
  upload: (partner: string, file: File, batchKey: string) =>
    api<InventoryJob>(base(partner) + "/upload", {
      method: "POST",
      body: file,
      headers: {
        "Content-Type": "text/csv",
        "X-File-Name": uploadFilename(batchKey),
        "Idempotency-Key": batchKey,
      },
    }),
  send: (p: string, id: string) =>
    api<InventoryJob>(
      base(p) + "/jobs/" + id + "/send",
      jsonRequest("POST", { confirmed: true })
    ),
  raw: (p: string, id: string, stage: string) =>
    api<RawMessage>(base(p) + "/jobs/" + id + "/files/" + stage),
  gateDetail: (batchId: string) =>
    api<GateDetailResponse>(
      "/inventory846/batches/" + encodeURIComponent(batchId) + "/gate"
    ),
  approveGate: (batchId: string, reason: string) =>
    api<GateDecisionResponse>(
      "/inventory846/batches/" + encodeURIComponent(batchId) + "/gate/approve",
      jsonRequest("POST", { reason })
    ),
  rejectGate: (batchId: string, reason: string) =>
    api<GateDecisionResponse>(
      "/inventory846/batches/" + encodeURIComponent(batchId) + "/gate/reject",
      jsonRequest("POST", { reason })
    ),
  gatePolicy: (partner: string) =>
    api<GatePolicyConfig>(base(partner) + "/gate-policy"),
  saveGatePolicy: (
    partner: string,
    policy: Pick<
      GatePolicyConfig,
      "mode" | "skuDropPct" | "qtyChangePct" | "zeroRatioPct"
    >
  ) =>
    api<GatePolicyConfig>(
      base(partner) + "/gate-policy",
      jsonRequest("PUT", policy)
    ),
}
