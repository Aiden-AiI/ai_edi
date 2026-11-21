import { randomUUID } from 'node:crypto'
import { renameSync, rmSync, writeFileSync } from 'node:fs'
import { isAbsolute } from 'node:path'

export const name = 'ai-edi-model-capacities'

async function mapBatches(entries, read) {
  const results = []
  for (let offset = 0; offset < entries.length; offset += 8) {
    results.push(...await Promise.allSettled(entries.slice(offset, offset + 8).map(read)))
  }
  return results
}

export function apply(ctx, { endpoint, snapshot }) {
  const url = new URL(endpoint)
  if (url.protocol !== 'http:' || !['127.0.0.1', '[::1]'].includes(url.hostname)
    || url.pathname !== '/v1/models' || url.username || url.password || url.search || url.hash
    || !isAbsolute(snapshot)) {
    throw new Error('AI EDI 容量导出需要本地 /v1/models 地址和容量文件的绝对路径')
  }

  ctx.inject(['llm'], scoped => {
    let stopped = false
    let refreshing = false
    let pending = false
    let timer

    async function refresh() {
      if (stopped) return
      if (refreshing) {
        pending = true
        return
      }

      refreshing = true
      try {
        const groups = await mapBatches(scoped.llm.listProviders(), async ({ id: provider }) => {
          const models = await scoped.llm.listModels(provider)
          return models.map(({ id }) => ({ provider, id }))
        })
        if (stopped || pending) return
        const models = groups.flatMap(group => group.status === 'fulfilled' ? group.value : [])
        // 宿主列表只含摘要，实际窗口和每次输出预算来自渠道的模型详情。
        const details = await mapBatches(models, async ({ provider, id }) => {
          const info = await scoped.llm.resolveModelInfo(provider, id, AbortSignal.timeout(8000))
          const context = info.context?.contextWindow
          const output = info.defaultMaxTokens
          const limits = {}
          if (Number.isSafeInteger(context) && context > 0) limits.context_window = context
          if (Number.isSafeInteger(output) && output > 0) limits.max_tokens = output
          return [`${provider}/${id}`, limits]
        })
        if (stopped || pending) return
        const capacities = Object.fromEntries(details.flatMap(detail =>
          detail.status === 'fulfilled' && Object.keys(detail.value[1]).length ? [detail.value] : []))
        const failures = groups.filter(result => result.status === 'rejected').length
          + details.filter(result => result.status === 'rejected').length
        if (failures) scoped.logger.warn(`AI EDI 容量导出有 ${failures} 项渠道或模型详情读取失败`)

        const temporary = `${snapshot}.${randomUUID()}.tmp`
        try {
          writeFileSync(temporary, JSON.stringify({ endpoint: url.href, generatedAt: Date.now(), models: capacities }),
            { flag: 'wx', mode: 0o600 })
          renameSync(temporary, snapshot)
        } finally {
          rmSync(temporary, { force: true })
        }
      } catch (error) {
        scoped.logger.warn(`AI EDI 容量导出失败（${error.code ?? error.name}）`)
      } finally {
        refreshing = false
        if (pending) {
          pending = false
          void refresh()
        }
      }
    }

    function scheduleRefresh() {
      clearTimeout(timer)
      timer = setTimeout(() => void refresh(), 1000)
    }

    scoped.on('llm/adapters-updated', scheduleRefresh)
    const interval = setInterval(scheduleRefresh, 4 * 60 * 1000)
    scheduleRefresh()
    scoped.effect(() => () => {
      stopped = true
      clearTimeout(timer)
      clearInterval(interval)
    }, name)
  })
}
