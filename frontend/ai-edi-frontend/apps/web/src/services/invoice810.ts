import { api, jsonRequest } from "./api"
import type { AckView } from "@/components/edi/FunctionalAck"

export interface Invoice810Config {
  enabled: boolean
  autoSend: boolean
  tokenConfigured: boolean
  requireOrderMatch: boolean
  amountTolerance: string
  webhookPath?: string
}

export interface Invoice810Job {
  id: string
  partnerCode: string
  invoiceNo: string
  poNumber: string
  asnNumber: string
  idempotencyKey: string
  environment: string
  status: string
  eventId: string | null
  totalAmount: string
  currencyCode: string
  lineCount: number
  mappingProfile: string
  detail: string
  createdAt: number
  updatedAt: number
  functionalAck?: AckView | null
}

export interface Invoice810Attempt {
  id: string
  jobId: string
  status: string
  eventId: string | null
  detail: string
  reviewNote: string
  startedAt: number
  finishedAt: number | null
}

export interface Invoice810Page {
  items: Invoice810Job[]
  total: number
  page: number
  pageSize: number
}

export const invoicesApi = {
  list: (params: {
    partner?: string
    invoiceNo?: string
    poNumber?: string
    status?: string
    environment?: string
    page?: number
    size?: number
  }) => {
    const q = new URLSearchParams()
    if (params.partner?.trim()) q.set("partner", params.partner.trim())
    if (params.invoiceNo?.trim()) q.set("invoiceNo", params.invoiceNo.trim())
    if (params.poNumber?.trim()) q.set("poNumber", params.poNumber.trim())
    if (params.status?.trim()) q.set("status", params.status.trim())
    if (params.environment?.trim())
      q.set("environment", params.environment.trim())
    q.set("page", String(params.page || 1))
    q.set("pageSize", String(params.size || 20))
    return api<Invoice810Page>(`/invoices?${q.toString()}`)
  },
  config: (partner: string) =>
    api<Invoice810Config>(
      `/as2/partners/${encodeURIComponent(partner)}/invoice810/config`
    ),
  saveConfig: (
    partner: string,
    body: {
      enabled: boolean
      autoSend: boolean
      webhookToken?: string
      requireOrderMatch: boolean
      amountTolerance: string
    }
  ) =>
    api<Invoice810Config>(
      `/as2/partners/${encodeURIComponent(partner)}/invoice810/config`,
      jsonRequest("PUT", body)
    ),
  send: (partner: string, id: string, reviewNote: string) =>
    api<Invoice810Job>(
      `/as2/partners/${encodeURIComponent(partner)}/invoice810/jobs/${encodeURIComponent(id)}/send`,
      jsonRequest("POST", { confirmed: true, reviewNote })
    ),
  attempts: (partner: string, id: string) =>
    api<Invoice810Attempt[]>(
      `/as2/partners/${encodeURIComponent(partner)}/invoice810/jobs/${encodeURIComponent(id)}/attempts`
    ),
  raw: (partner: string, id: string) =>
    api<{ x12: string; payloadJson: string }>(
      `/as2/partners/${encodeURIComponent(partner)}/invoice810/jobs/${encodeURIComponent(id)}`
    ),
}
