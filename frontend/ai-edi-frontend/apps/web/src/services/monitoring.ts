import { api } from "./api"
import type {
  MessageRecord,
  MessageDetail,
  RuntimeMetrics,
} from "@/types/monitoring"
export const monitoringApi = {
  messages: (partnerCode: string) => {
    const query = new URLSearchParams({ limit: "200" })
    if (partnerCode) query.set("partnerCode", partnerCode)
    return api<MessageRecord[]>("/messages?" + query)
  },
  detail: (messageNo: string) =>
    api<MessageDetail>("/messages/" + encodeURIComponent(messageNo)),
  metrics: () => api<RuntimeMetrics>("/order850/metrics"),
}
