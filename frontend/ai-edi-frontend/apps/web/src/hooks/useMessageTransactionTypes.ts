import { useRemote } from "./useRemote"
import { monitoringApi } from "@/services/monitoring"

const resolvedTypes = new Map<string, string[]>()
const pendingTypes = new Map<string, Promise<string[]>>()

function readTransactionTypes(messageNo: string): Promise<string[]> {
  const cached = resolvedTypes.get(messageNo)
  if (cached) return Promise.resolve(cached)
  const pending = pendingTypes.get(messageNo)
  if (pending) return pending
  const request = monitoringApi.detail(messageNo).then((detail) => {
    const types = [...new Set(detail.interchanges.map((interchange) => interchange.docType))]
    // 历史报文类型不会因列表轮询改变；只缓存成功结果，失败仍可在下次进入页面时重试。
    resolvedTypes.delete(messageNo)
    resolvedTypes.set(messageNo, types)
    if (resolvedTypes.size > 200) {
      const oldest = resolvedTypes.keys().next().value
      if (oldest) resolvedTypes.delete(oldest)
    }
    return types
  }).finally(() => pendingTypes.delete(messageNo))
  pendingTypes.set(messageNo, request)
  return request
}

/** 当前页统一驱动类型查询，避免每个单元格创建独立的轮询与生命周期。 */
export function useMessageTransactionTypes(messageNos: string[]) {
  const pageKey = messageNos.join("\u0000")
  return useRemote("message-types:" + pageKey, async () => {
    const types: Record<string, string[]> = {}
    let nextIndex = 0
    // 后端暂无批量类型接口；最多 6 个并发，防止 50 条/页时瞬间打满连接。
    const workers = Array.from({ length: Math.min(6, messageNos.length) }, async () => {
      while (nextIndex < messageNos.length) {
        const messageNo = messageNos[nextIndex++]
        types[messageNo] = await readTransactionTypes(messageNo)
      }
    })
    await Promise.all(workers)
    return types
  })
}
