export interface ApiResponse<T> {
  code: string
  info: string
  data: T
}
export interface MessageRecord {
  id: number
  messageNo: string
  partnerCode: string
  direction: string
  as2MessageId: string | null
  rawPath: string | null
  payloadPath: string | null
  payloadSize: number | null
  payloadSha256: string | null
  status: string
  mdnStatus: string
  errorCode: string | null
  errorMessage: string | null
  shadow: boolean
  createTime: string
  updateTime: string
}
export interface InterchangeRecord {
  id: number
  messageId: number
  partnerCode: string
  direction: string
  isaControl: string
  gsControl: string
  stControl: string
  docType: string
  poNumber: string | null
  status: string
  ackStatus: string | null
  ackInterchangeId: number | null
  errorDetail: string | null
  createTime: string
}
export interface ProcessLog {
  id: number
  messageId: number
  step: string
  result: string
  detail: string
  createTime: string
}
export interface MessageDetail {
  message: MessageRecord
  interchanges: InterchangeRecord[]
  logs: ProcessLog[]
}
export type RuntimeMetrics = Partial<Record<string, number>>
export interface UnifiedMessageItem {
  id: string
  partnerCode: string
  direction: string
  messageId: string
  status: string
  timestamp: string
  detail: string
  bytes: number
  docTypes: string[]
  orderNumbers: string[]
  ackStatus: string | null
}
export interface UnifiedMessagePage {
  items: UnifiedMessageItem[]
  total: number
  page: number
  size: number
}
export interface SlaTrendBucket {
  bucketStartMs: number
  totalCount: number
  successCount: number
  failedCount: number
  unconfirmedCount: number
}
export interface SlaTrendView {
  range: string
  granularity: string
  totalCount: number
  successCount: number
  failedCount: number
  unconfirmedCount: number
  successRatePct: number
  buckets: SlaTrendBucket[]
}
