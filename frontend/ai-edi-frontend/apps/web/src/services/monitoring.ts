import { api } from "./api"
import type {
  MessageRecord,
  MessageDetail,
  RuntimeMetrics,
  UnifiedMessagePage,
  SlaTrendView,
} from "@/types/monitoring"
export const monitoringApi = {
  messages: (partnerCode: string) => {
    const query = new URLSearchParams({ limit: "200" })
    if (partnerCode) query.set("partnerCode", partnerCode)
    return api<MessageRecord[]>("/messages?" + query)
  },
  unifiedMessages: (params: URLSearchParams) =>
    api<UnifiedMessagePage>("/messages/unified?" + params),
  detail: (messageNo: string) =>
    api<MessageDetail>("/messages/" + encodeURIComponent(messageNo)),
  metrics: () => api<RuntimeMetrics>("/order850/metrics"),
  slaTrends: (range: "24h" | "7d" | "30d" = "24h", partner = "") => {
    const query = new URLSearchParams({ range })
    if (partner) query.set("partner", partner)
    return api<SlaTrendView>("/monitoring/sla-trends?" + query)
  },
}
