import { api, jsonRequest, partnerPath } from "./api"
export interface ConfirmationConfig {
  enabled: boolean
  autoSend: boolean
  tokenConfigured: boolean
  webhookPath: string
}
export interface ConfirmationJob {
  id: string
  partnerCode: string
  orderId: string
  purchaseOrder: string
  status: string
  eventId?: string
  detail: string
  createdAt: number
  updatedAt: number
  json?: string
  x12?: string
}
export interface ConfirmationPage {
  items: ConfirmationJob[]
  total: number
  page: number
  pageSize: number
}
export interface ConfirmationAttempt {
  id: string
  status: string
  eventId?: string
  detail: string
  reviewNote: string
  startedAt: number
  finishedAt?: number
}
const path = (code: string) => partnerPath(code) + "/order855"
export interface ConfirmationMapping {
  profile: string
  inputFormat: string
  outputFormat: string
  editable: boolean
  rules: { source: string; target: string }[]
}
export const order855Api = {
  mapping: (code: string) => api<ConfirmationMapping>(path(code) + "/map"),
  config: (code: string) => api<ConfirmationConfig>(path(code) + "/config"),
  save: (
    code: string,
    value: { enabled: boolean; autoSend: boolean; webhookToken: string }
  ) =>
    api<ConfirmationConfig>(path(code) + "/config", jsonRequest("PUT", value)),
  page: (code: string, page: number) =>
    api<ConfirmationPage>(path(code) + `/jobs?page=${page}&pageSize=20`),
  browse: (code: string, page: number, purchaseOrder = "", status = "") => {
    const query = new URLSearchParams({ page: String(page), pageSize: "20" })
    if (code) query.set("partner", code)
    if (purchaseOrder) query.set("purchaseOrder", purchaseOrder)
    if (status) query.set("status", status)
    return api<ConfirmationPage>("/confirmations?" + query.toString())
  },
  get: (code: string, id: string) =>
    api<ConfirmationJob>(path(code) + "/jobs/" + encodeURIComponent(id)),
  attempts: (code: string, id: string) =>
    api<ConfirmationAttempt[]>(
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
    api<ConfirmationJob>(
      path(code) + "/jobs/" + encodeURIComponent(id) + "/send",
      jsonRequest("POST", { confirmed: true, reviewNote })
    ),
}
export const order855Example = JSON.stringify(
  {
    OrderConfirmation: {
      ConfirmationStatus: "AC",
      OrderConfirmDate: "20261005",
      OrderDetails: {
        OrderItem: [
          {
            AcesPartName: "YHTFF00007",
            UnitPrice: "99.00000000",
            UnitOfMeasure: "EA",
            EstShipDate: "20261007",
            Quantity: "1",
            DistributorSKU: "S176192",
            LineNumber: "1",
          },
        ],
      },
      DistributorInfo: {
        SupplierID: "4659",
        DistributorOrderId: "5843944",
        DistributorOrderDate: "20261005",
        ShipVia: "STANDARD SHIPPING",
      },
      OrderSummary: {
        TotalAmountOfOrder: "99.00000000",
        TotalNumberOfItems: "1",
      },
      DocumentType: "00",
      OrderId: "SO1060528461",
    },
  },
  null,
  2
)
