export type Tone = "ok" | "warn" | "danger" | "info" | "neutral"
export interface Partner {
  id?: number
  partnerCode: string
  partnerName: string
  status: string
  mode: string
  platformChannel?: string
  as2Id: string
  selfAs2Id: string
  as2Url: string
  signAlgorithm: string
  encryptAlgorithm: string
  compress: boolean
  mdnMode: string
  mdnSigned: boolean
  connectTimeoutMs: number
  readTimeoutMs: number
  isaQualifier?: string
  isaId?: string
  selfIsaQualifier?: string
  selfIsaId?: string
  gsId?: string
  selfGsId?: string
  x12Version: string
  gsVersion: string
  usageIndicator: string
  elementSeparator: string
  segmentTerminator: string
  componentSeparator: string
}
export interface Certificate {
  subjectDn: string
  status: string
  fingerprintSha256: string
  notBefore: string
  notAfter: string
}
export interface DocumentRule {
  docType: string
  ruleKey: string
  ruleValue: string
  remark?: string
}
export interface SelfIdentity {
  configured: boolean
  keyStorePasswordConfigured: boolean
  as2Id?: string
  publicBaseUrl?: string
  receiveUrl?: string
  fingerprint?: string
  expiresAt?: string
}
export interface HttpAuthConfig {
  type: "NONE" | "BASIC" | "BEARER"
  username?: string
  secret?: string
}
export interface Policy {
  certificateFingerprint: string
  compressBeforeSigning: boolean
  sendSigned: boolean
  sendEncrypted: boolean
  requireSigned: boolean
  requireEncrypted: boolean
  allowedCidrs: string[]
  allowedAsyncMdnUrls?: string[]
  maxInboundBytes?: number | null
  outboundHttpAuth?: HttpAuthConfig
  inboundHttpAuth?: HttpAuthConfig
}
export interface As2Event {
  id: string
  partnerCode: string
  direction: string
  messageId: string
  status: string
  timestamp: string
  detail: string
  bytes: number
}
export interface Readiness {
  ready: boolean
  message: string
}
export interface TestMessage {
  direction: string
  content: string
  filename: string
  senderId: string
  receiverId: string
  controlNumber: string
}
export interface HttpNodeConfig {
  enabled: boolean
  autoPush: boolean
  url: string
  method: string
  bodyMode: string
  authType: string
  authHeader: string
  username: string
  secret?: string
  secretConfigured?: boolean
  headers: Record<string, string>
  timeoutMs: number
  successMode: string
  legacy?: boolean
}
export interface OrderConfig {
  autoPush?: boolean
  forceBatch?: boolean
  enabled: boolean
  endpoint: string
  distributorId: string
  supplierId: string
  country: string
  shipVia: string
  storeName: string
  detailArray: boolean
  tokenConfigured?: boolean
  token?: string
}
export interface OrderLine {
  order_id?: string
  distributor_id?: string
  line_number?: string
  distributor_sku?: string
  aces_part_name?: string
  quantity?: string | number
  unit_price?: string | number
  unit_of_measure?: string
  description?: string
}
export interface OrderBody {
  yt_order: {
    order_id: string
    order_date: string
    distributor_id: string
    order_type?: string
    yt_order_detail?: OrderLine | OrderLine[]
    yt_shipping_info?: {
      recipient_name?: string
      city?: string
      province?: string
      country?: string
      [key: string]: unknown
    }
    [key: string]: unknown
  }
}
export interface OrderJob {
  reconcileBadge?: {
    status: "ALIGNED" | "OVERDUE" | "MISMATCH" | string
    label: string
    openIssues: number
    ruleCodes: string[]
  }
  shipmentState?: {
    progress?: import("@/services/order856").ShipmentProgress
    label: string
    deliveryStatus: string
    id: string
    notices: number
    updatedAt: number
  }
  currentState?: {
    label: string
    confirmationStatus?: string
    deliveryStatus?: string
    confirmationId?: string
    detail: string
    updatedAt?: number
  }
  id: string
  sourceId: string
  partnerCode: string
  orderId: string
  usageIndicator: string
  body: OrderBody
  status: string
  detail: string
  timestamp: string
}
export interface OrderSource {
  id: string
  partnerCode: string
  messageId: string
  status: string
  detail: string
  timestamp: string
  xml?: string
}
export interface Page<T> {
  items: T[]
  total: number
  page: number
  size: number
  counts: Record<string, number>
}
export interface Step {
  node: string
  status: string
  detail: string
}
export interface Run {
  id: string
  partnerCode: string
  messageId: string
  revision: number
  steps: Step[]
  timestamp: string
}
export interface Workflow {
  partnerCode: string
  enabled: boolean
  revision: number
  nodes: string[]
}
export interface Preview {
  orders: { json: OrderBody }[]
  xml: string
}

export interface EventPage {
  items: {
    event: As2Event
    metadata: { docTypes: string[]; orderNumbers: string[] }
  }[]
  total: number
  page: number
  size: number
}
export interface DeliveryAttempt {
  id: string
  status: string
  detail: string
  startedAt: string
  finishedAt: string | null
  requestHash: string
  idempotencyKey: string
}
export interface OrderTrace {
  mapping?: {
    partnerCode: string
    revision: number
    sourceXml: string
    targetXml: string
  } | null
  job: OrderJob
  source: OrderSource | null
  event: As2Event | null
  rawX12: string | null
  run: Run | null
  attempts: DeliveryAttempt[]
  responses?: Record<
    string,
    {
      partnerCode: string
      httpStatus: number | null
      body: string | null
      truncated: boolean
      error: string | null
      timestamp: string
    }
  >
  requests: Record<
    string,
    { partnerCode: string; endpoint: string; body: unknown; timestamp: string }
  >
}

export interface X12Configuration {
  autoReply997: boolean
  require997: boolean
  ackTimeoutMinutes: number
}
export interface X12AckRecord {
  id: string
  sourceId: string
  status: string
  detail: string
  updatedAt: number
}

export interface HttpPreset {
  id: string
  name: string
  url: string
  method: string
  bodyMode: string
  authType: string
  authHeader: string
  timeoutMs: number
  successMode: string
  builtin: boolean
}
