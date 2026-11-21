import { api, jsonRequest, partnerPath } from "./api"
export interface ShipmentConfig {
  enabled: boolean
  autoSend: boolean
  tokenConfigured: boolean
  webhookPath: string
}
export interface ShipmentJob {
  id: string
  partnerCode: string
  packageCount?: number
  itemCount?: number
  shipment?: ShipmentNotice
  progress?: ShipmentProgress
  mappingProfile?: string
  asnNumber: string
  purchaseOrder: string
  status: string
  eventId?: string
  detail: string
  createdAt: number
  updatedAt: number
  json?: string
  x12?: string
}
export interface ShipmentPage {
  items: ShipmentJob[]
  total: number
  page: number
  pageSize: number
}
export interface ShipmentAttempt {
  id: string
  status: string
  eventId?: string
  detail: string
  reviewNote: string
  startedAt: number
  finishedAt?: number
}
const path = (code: string) => partnerPath(code) + "/order856"
export const order856Api = {
  config: (code: string) => api<ShipmentConfig>(path(code) + "/config"),
  save: (
    code: string,
    value: { enabled: boolean; autoSend: boolean; webhookToken: string }
  ) => api<ShipmentConfig>(path(code) + "/config", jsonRequest("PUT", value)),
  page: (code: string, page: number, purchaseOrder = "", status = "") =>
    api<ShipmentPage>(
      path(code) +
        `/jobs?page=${page}&pageSize=20&purchaseOrder=${encodeURIComponent(purchaseOrder)}&status=${encodeURIComponent(status)}`
    ),
  browse: (code: string, page: number, purchaseOrder = "", status = "") =>
    api<ShipmentPage>(
      `/shipments?${new URLSearchParams({ partner: code, page: String(page), pageSize: "20", purchaseOrder, status })}`
    ),
  get: (code: string, id: string) =>
    api<ShipmentJob>(path(code) + "/jobs/" + encodeURIComponent(id)),
  attempts: (code: string, id: string) =>
    api<ShipmentAttempt[]>(
      path(code) + "/jobs/" + encodeURIComponent(id) + "/attempts"
    ),
  preview: (code: string, source: string) =>
    api<{
      x12: string
      profile: string
      businessSegments?: { tag: string; elements: string[] }[]
    }>(path(code) + "/preview", {
      method: "POST",
      body: source,
    }),
  send: (code: string, id: string, reviewNote: string) =>
    api<ShipmentJob>(
      path(code) + "/jobs/" + encodeURIComponent(id) + "/send",
      jsonRequest("POST", { confirmed: true, reviewNote })
    ),
}
export const order856Example =
  '{\n  "ASN": {\n    "SupplierId": "4659",\n    "AsnTime": "1304",\n    "TotalWeight": "1",\n    "DistributorOrderId": "5844557",\n    "Packages": [\n      {\n        "Tracking": {\n          "TrackingNumber": "9235990407538200948438",\n          "ShipVia": "USPS"\n        },\n        "WeightUnit": "LB",\n        "Items": [\n          {\n            "ACESPartName": "APAPT014",\n            "QtyShipped": 1,\n            "DistributorSKU": "SD56821"\n          }\n        ],\n        "ShipDate": "20261006",\n        "Weight": "1"\n      }\n    ],\n    "AsnNumber": "SP1598836963",\n    "TotalWeightUnit": "LB",\n    "AsnDate": "20261005",\n    "OrderId": "SO1060495434"\n  }\n}\n'

export interface ShipmentNotice {
  asnNumber: string
  purchaseOrder: string
  usageIndicator: string
  asnDate: string
  error: string
  packages: {
    number: number
    trackingNumber: string
    carrier: string
    shipDate: string
    items: { sku: string; part: string; unit: string; quantity: number }[]
  }[]
}
export interface ShipmentProgress {
  status: string
  label: string
  notices: number
  issues: string[]
  lines: {
    sku: string
    part: string
    unit: string
    ordered: number
    shipped: number
    remaining: number
    overShipped: number
  }[]
}
