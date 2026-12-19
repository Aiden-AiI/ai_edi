import { useState } from "react"
import { ArrowUpToLineIcon } from "@hugeicons/core-free-icons"
import { HugeiconsIcon } from "@hugeicons/react"
import { Button } from "@workspace/ui/components/button"
import { Input } from "@workspace/ui/components/input"
import {
  Tooltip,
  TooltipContent,
  TooltipTrigger,
} from "@workspace/ui/components/tooltip"
import { Choice, Feedback, Field, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { aiApi } from "@/services/ai"
import { errorMessage } from "@/services/api"
import { saveFeedback } from "@/services/saveFeedback"
import type {
  DiscoveredModel,
  ModelDiscovery,
  ModelProviderDraft,
  ModelProviders,
  ModelRole,
  ModelRolePolicy,
  ModelSpec,
} from "@/services/ai"

const INHERIT = "inherit"
const MAX_OUTPUT_AUTO = 0
const MAX_PROVIDER_MODELS = 64
const isLoopbackHttp = (url: string) =>
  /^http:\/\/(127\.0\.0\.1|\[::1\])(:\d+)?(\/|$)/i.test(url.trim())
const roles: [string, string, string][] = [
  ["DEFAULT", "默认模型", "对话和未单独指定的任务阶段使用此模型"],
  ["INTENT", "意图识别", "需要语义判断时调用，适合响应快、成本低的模型"],
  ["EXECUTION_SIMPLE", "简单执行", "单步查询和工具调用"],
  ["EXECUTION_COMPLEX", "复杂执行", "多步骤推理、草稿生成"],
  ["ANSWER", "直接答复", "知识问答，不调用工具"],
  ["MAPPING", "映射生成", "EDI 字段映射，需要较大上下文"],
  ["ACTIVITY", "收发分析", "使用当前绑定的模型分析脱敏收发摘要"],
  ["INCIDENT", "异常分析", "使用当前绑定的模型分析脱敏异常摘要"],
]
const defaultSpec = (id: string): ModelSpec => ({
  id,
  name: id,
  contextTokens: 32768,
  maxOutputTokens: MAX_OUTPUT_AUTO,
})
const discoveredSpec = (model: DiscoveredModel): ModelSpec => {
  const maxOutputTokens = model.maxOutputTokens ?? MAX_OUTPUT_AUTO
  const contextTokens =
    model.contextTokens ?? Math.max(32768, maxOutputTokens + 128)
  return {
    id: model.id,
    name: model.name || model.id,
    contextTokens,
    maxOutputTokens:
      maxOutputTokens === MAX_OUTPUT_AUTO
        ? MAX_OUTPUT_AUTO
        : Math.min(maxOutputTokens, contextTokens - 1),
  }
}
const modelsOf = (provider: { model: string; models?: ModelSpec[] }) =>
  provider.models?.length
    ? provider.models
    : provider.model
      ? [defaultSpec(provider.model)]
      : []

export function ModelProvidersPanel() {
  const providers = useRemote("ai-model-providers", aiApi.providers)
  const policy = useRemote("ai-model-roles", aiApi.rolePolicy)
  if (providers.loading || policy.loading) return <Loading />
  return (
    <>
      <Feedback error={providers.error || policy.error} />
      {providers.data && (
        <ProviderList
          key={"p" + providers.data.revision}
          initial={providers.data}
          onSaved={providers.refresh}
        />
      )}
      {providers.data && policy.data && (
        <RoleBindings
          key={"r" + policy.data.revision + "-" + providers.data.revision}
          initial={policy.data}
          providers={providers.data}
          onSaved={policy.refresh}
        />
      )}
    </>
  )
}

function ProviderList({
  initial,
  onSaved,
}: {
  initial: ModelProviders
  onSaved: () => void
}) {
  const [items, setItems] = useState<
    (ModelProviderDraft & { keyConfigured: boolean })[]
  >(
    initial.items.map((p) => ({
      ...p,
      modelsPath: p.modelsPath || "/v1/models",
      models: modelsOf(p),
      apiKey: "",
    }))
  )
  const [dirty, setDirty] = useState(false)
  const [tested, setTested] = useState<Record<string, string>>({})
  const [openProvider, setOpenProvider] = useState<string>()
  const [discovering, setDiscovering] = useState("")
  const [discoveries, setDiscoveries] = useState<
    Record<string, ModelDiscovery>
  >({})
  const [selectedModels, setSelectedModels] = useState<
    Record<string, string[]>
  >({})
  const [discoveryErrors, setDiscoveryErrors] = useState<
    Record<string, string>
  >({})
  const action = useAction()
  const saved = new Set(initial.items.map((p) => p.id))
  function edit(index: number, patch: Partial<ModelProviderDraft>) {
    const id = items[index].id
    // 连接信息变更后不能继续导入原端点的模型，也不能显示旧的测试结果。
    if ("baseUrl" in patch || "modelsPath" in patch || "apiKey" in patch) {
      setDiscoveries((all) => {
        const next = { ...all }
        delete next[id]
        return next
      })
      setDiscoveryErrors((all) => ({ ...all, [id]: "" }))
    }
    setTested((all) => ({ ...all, [id]: "" }))
    setItems((all) => all.map((p, i) => (i === index ? { ...p, ...patch } : p)))
    setDirty(true)
  }
  function addProvider() {
    const id = "p" + crypto.getRandomValues(new Uint32Array(2)).join("-")
    setItems((all) => [
      ...all,
      {
        id,
        name: "",
        baseUrl: "",
        completionsPath: "/v1/chat/completions",
        modelsPath: "/v1/models",
        model: "",
        models: [],
        apiKey: "",
        keyConfigured: false,
      },
    ])
    setDirty(true)
    setOpenProvider(id)
  }
  function saveProviders() {
    return action.run(
      async () => {
        await aiApi.saveProviders(
          initial.revision,
          items.map((p) => ({
            id: p.id,
            name: p.name,
            baseUrl: p.baseUrl,
            completionsPath: p.completionsPath,
            modelsPath: p.modelsPath || "/v1/models",
            model: p.model,
            models: p.models,
            apiKey: p.apiKey,
          }))
        )
        onSaved()
      },
      "供应商已保存",
      { toast: true }
    )
  }
  async function discover(
    provider: ModelProviderDraft & { keyConfigured: boolean }
  ) {
    setDiscovering(provider.id)
    setDiscoveryErrors((all) => ({ ...all, [provider.id]: "" }))
    try {
      const result = await aiApi.discoverModels(provider.id, {
        baseUrl: provider.baseUrl,
        modelsPath: provider.modelsPath || "/v1/models",
        apiKey: provider.apiKey,
      })
      setDiscoveries((all) => ({ ...all, [provider.id]: result }))
      const configuredIds = new Set(modelsOf(provider).map((model) => model.id))
      // 新连接只预选唯一候选，避免将聚合网关返回的全部模型自动加入目录。
      const existing = result.models.filter((model) =>
        configuredIds.has(model.id)
      )
      const preselected =
        configuredIds.size === 0 && result.models.length === 1
          ? result.models
          : existing
      setSelectedModels((all) => ({
        ...all,
        [provider.id]: preselected.map((model) => model.id),
      }))
    } catch (error) {
      setDiscoveryErrors((all) => ({
        ...all,
        [provider.id]: errorMessage(error),
      }))
    } finally {
      setDiscovering("")
    }
  }
  function exceedsModelLimit(provider: ModelProviderDraft) {
    return (
      new Set([
        ...(provider.models ?? []).map((model) => model.id),
        ...(selectedModels[provider.id] ?? []),
      ]).size > MAX_PROVIDER_MODELS
    )
  }
  function importDiscovered(index: number, provider: ModelProviderDraft) {
    const discovery = discoveries[provider.id]
    const selected = new Set(selectedModels[provider.id] ?? [])
    if (!discovery || selected.size === 0) return
    const models = new Map(
      (provider.models ?? []).map((model) => [model.id, model])
    )
    let added = 0
    let updated = 0
    let conflicts = 0
    for (const model of discovery.models) {
      if (!selected.has(model.id)) continue
      const previous = models.get(model.id)
      if (!previous) {
        models.set(model.id, discoveredSpec(model))
        added++
        continue
      }
      // 缺失字段沿用现有值，避免网关只返回模型名时覆盖手动配置。
      const contextTokens = model.contextTokens ?? previous.contextTokens
      const maxOutputTokens = model.maxOutputTokens ?? previous.maxOutputTokens
      if (maxOutputTokens >= contextTokens) {
        conflicts++
        continue
      }
      if (
        contextTokens !== previous.contextTokens ||
        maxOutputTokens !== previous.maxOutputTokens
      ) {
        models.set(model.id, { ...previous, contextTokens, maxOutputTokens })
        updated++
      }
    }
    if (models.size > MAX_PROVIDER_MODELS) return
    if (added || updated) {
      edit(index, {
        model:
          provider.model.trim() ||
          discovery.models.find((model) => selected.has(model.id))?.id ||
          "",
        models: [...models.values()],
      })
    }
    const summary =
      added || updated
        ? `新增 ${added} 个模型，更新 ${updated} 个模型的容量。保存供应商后生效。`
        : "所选模型没有可应用的容量变更。"
    saveFeedback.show(
      conflicts
        ? `${summary}其中 ${conflicts} 个模型的返回容量与现有配置冲突，请手动核对。`
        : summary,
      false,
      added || updated ? "模型目录已更新" : "容量保持原值"
    )
    setDiscoveries((all) => {
      const next = { ...all }
      delete next[provider.id]
      return next
    })
  }
  return (
    <section id="model-providers" className="model-settings-section">
      <div className="model-settings-section-head">
        <div>
          <h2>模型供应商</h2>
          <p>
            支持 OpenAI
            兼容接口。每个连接独立管理地址、密钥和模型，可多次接入同一服务。
          </p>
        </div>
      </div>
      <Feedback error={action.error} notice={action.notice} />
      {items.length === 0 && (
        <p className="model-provider-empty">尚未添加模型供应商。</p>
      )}
      <div className="model-provider-list">
        {items.map((p, index) => (
          <div
            key={p.id}
            role="group"
            aria-label={p.name || "新供应商"}
            className={
              openProvider === p.id
                ? "model-provider-card is-open"
                : "model-provider-card"
            }
          >
            <button
              type="button"
              className="model-provider-heading"
              aria-expanded={openProvider === p.id}
              onClick={() =>
                setOpenProvider((current) =>
                  current === p.id ? undefined : p.id
                )
              }
            >
              <span className="model-provider-identity">
                <strong>{p.name || "新供应商"}</strong>
                <span>{saved.has(p.id) ? p.id : "OpenAI 兼容 · 未保存"}</span>
              </span>
              <span className="model-provider-summary">
                <span
                  className={
                    p.apiKey.trim() ||
                    p.keyConfigured ||
                    isLoopbackHttp(p.baseUrl)
                      ? "model-status-dot is-ready"
                      : "model-status-dot is-missing"
                  }
                  aria-hidden="true"
                />
                {p.apiKey.trim()
                  ? "密钥待保存"
                  : p.keyConfigured
                    ? "密钥已配置"
                    : isLoopbackHttp(p.baseUrl)
                      ? "本地可免密"
                      : "需要 API Key"}
                <span aria-hidden="true">·</span>
                {modelsOf(p).length} 个模型
              </span>
              <span className="model-provider-toggle" aria-hidden="true">
                <span className="model-provider-edit-closed">编辑</span>
                <span className="model-provider-edit-open">收起</span>
              </span>
              <span className="sr-only">展开编辑模型及容量 ↓</span>
            </button>
            {openProvider === p.id && (
              <div className="model-provider-editor">
                <div className="model-provider-fields">
                  <Field label="名称">
                    <Input
                      value={p.name}
                      maxLength={80}
                      placeholder="例如：研发网关"
                      onChange={(e) => edit(index, { name: e.target.value })}
                    />
                  </Field>
                  <Field
                    label="API 基础地址"
                    hint="支持 HTTPS 或后端本机 http://127.0.0.1:端口，可带 /v1。"
                  >
                    <Input
                      value={p.baseUrl}
                      disabled={discovering === p.id}
                      placeholder="https://api.example.com/v1"
                      onChange={(e) => edit(index, { baseUrl: e.target.value })}
                    />
                  </Field>
                  <Field label="API Key">
                    <Input
                      type="password"
                      autoComplete="new-password"
                      disabled={discovering === p.id}
                      value={p.apiKey}
                      placeholder={
                        p.keyConfigured
                          ? "请求地址不变时，留空保留原密钥"
                          : isLoopbackHttp(p.baseUrl)
                            ? "本机接口未启用鉴权时可留空"
                            : "输入 API Key"
                      }
                      onChange={(e) => edit(index, { apiKey: e.target.value })}
                    />
                  </Field>
                  <Field label="供应商默认模型 ID">
                    <Input
                      list={"models-" + p.id}
                      value={p.model}
                      placeholder="从已导入的模型中选择，或输入模型 ID"
                      onChange={(e) => edit(index, { model: e.target.value })}
                    />
                  </Field>
                  <datalist id={"models-" + p.id}>
                    {p.models?.map((model, i) => (
                      <option key={i} value={model.id}>
                        {model.name}
                      </option>
                    ))}
                  </datalist>
                </div>
                <details className="model-provider-paths">
                  <summary>高级设置 · 接口路径</summary>
                  <div className="model-provider-fields">
                    <Field label="请求路径">
                      <Input
                        value={p.completionsPath}
                        placeholder="/v1/chat/completions"
                        onChange={(e) =>
                          edit(index, { completionsPath: e.target.value })
                        }
                      />
                    </Field>
                    <Field label="模型列表路径">
                      <Input
                        value={p.modelsPath ?? "/v1/models"}
                        disabled={discovering === p.id}
                        placeholder="/v1/models"
                        onChange={(e) =>
                          edit(index, { modelsPath: e.target.value })
                        }
                      />
                    </Field>
                  </div>
                </details>
                <div className="model-catalog">
                  <div className="model-catalog-head">
                    <div>
                      <strong>模型</strong>
                      <p>
                        从接口获取并选择模型，也可以手动填写。保存后可测试默认模型。
                      </p>
                    </div>
                    <div className="model-catalog-actions">
                      <Button
                        variant="outline"
                        size="sm"
                        disabled={
                          !!discovering || !p.baseUrl.trim() || action.busy
                        }
                        onClick={() => void discover(p)}
                      >
                        {discovering === p.id ? "正在获取…" : "获取模型与容量"}
                      </Button>
                      <Button
                        variant="outline"
                        size="sm"
                        disabled={
                          (p.models?.length ?? 0) >= MAX_PROVIDER_MODELS
                        }
                        onClick={() =>
                          edit(index, {
                            models: [...(p.models ?? []), defaultSpec("")],
                          })
                        }
                      >
                        ＋ 手动添加
                      </Button>
                    </div>
                  </div>
                  {discoveryErrors[p.id] && (
                    <p className="model-discovery-error" role="alert">
                      {discoveryErrors[p.id]}
                    </p>
                  )}
                  {discoveries[p.id] && (
                    <div
                      className="model-discovery"
                      role="region"
                      aria-label="可导入模型"
                    >
                      <div className="model-discovery-head">
                        <div>
                          <strong>
                            发现 {discoveries[p.id].models.length} 个模型
                          </strong>
                          <p>
                            {discoveries[p.id].metadataComplete
                              ? "导入时会同步选中模型的容量。"
                              : "供应商未提供的字段会标为「未提供」。导入已有模型会保留这些字段，新模型使用可编辑的默认预算。"}
                          </p>
                        </div>
                        <button
                          type="button"
                          onClick={() =>
                            setSelectedModels((all) => ({
                              ...all,
                              [p.id]:
                                (all[p.id]?.length ?? 0) ===
                                discoveries[p.id].models.length
                                  ? []
                                  : discoveries[p.id].models.map(
                                      (model) => model.id
                                    ),
                            }))
                          }
                        >
                          {(selectedModels[p.id]?.length ?? 0) ===
                          discoveries[p.id].models.length
                            ? "取消全选"
                            : "全选"}
                        </button>
                      </div>
                      <div className="model-discovery-list">
                        {discoveries[p.id].models.map((model) => (
                          <label key={model.id}>
                            <input
                              type="checkbox"
                              checked={(selectedModels[p.id] ?? []).includes(
                                model.id
                              )}
                              onChange={(event) =>
                                setSelectedModels((all) => ({
                                  ...all,
                                  [p.id]: event.target.checked
                                    ? [...(all[p.id] ?? []), model.id]
                                    : (all[p.id] ?? []).filter(
                                        (id) => id !== model.id
                                      ),
                                }))
                              }
                            />
                            <span>
                              <strong>{model.name || model.id}</strong>
                              <small>{model.id}</small>
                            </span>
                            <small>
                              上下文{" "}
                              {model.contextTokens?.toLocaleString() ??
                                "未提供"}
                              {" · "}
                              最大输出{" "}
                              {model.maxOutputTokens?.toLocaleString() ??
                                "未提供"}
                            </small>
                          </label>
                        ))}
                      </div>
                      <div className="model-discovery-footer">
                        <span>
                          {exceedsModelLimit(p)
                            ? `导入后将超过 ${MAX_PROVIDER_MODELS} 个模型，请减少选择。`
                            : `已选择 ${selectedModels[p.id]?.length ?? 0} 个模型`}
                        </span>
                        <Button
                          size="sm"
                          disabled={
                            (selectedModels[p.id]?.length ?? 0) === 0 ||
                            exceedsModelLimit(p)
                          }
                          onClick={() => importDiscovered(index, p)}
                        >
                          导入选中模型
                        </Button>
                      </div>
                    </div>
                  )}
                  {(p.models ?? []).map((entry, modelIndex) => (
                    <div key={modelIndex} className="model-entry">
                      <Field label="模型 ID">
                        <Input
                          aria-label={`${p.name || "新供应商"}模型${modelIndex + 1} ID`}
                          value={entry.id}
                          placeholder="provider/model-id"
                          onChange={(e) =>
                            edit(index, {
                              model:
                                p.model === entry.id ? e.target.value : p.model,
                              models: (p.models ?? []).map((item, i) =>
                                i === modelIndex
                                  ? {
                                      ...item,
                                      id: e.target.value,
                                      name:
                                        item.name === item.id
                                          ? e.target.value
                                          : item.name,
                                    }
                                  : item
                              ),
                            })
                          }
                        />
                      </Field>
                      <Field label="显示名称">
                        <Input
                          aria-label={`${p.name || "新供应商"}模型${modelIndex + 1}名称`}
                          value={entry.name}
                          placeholder="显示名称"
                          onChange={(e) =>
                            edit(index, {
                              models: (p.models ?? []).map((item, i) =>
                                i === modelIndex
                                  ? { ...item, name: e.target.value }
                                  : item
                              ),
                            })
                          }
                        />
                      </Field>
                      <Field label="上下文上限">
                        <Input
                          aria-label={`${p.name || "新供应商"}模型${modelIndex + 1}上下文`}
                          type="number"
                          min={2048}
                          max={1048576}
                          value={entry.contextTokens}
                          onChange={(e) =>
                            edit(index, {
                              models: (p.models ?? []).map((item, i) =>
                                i === modelIndex
                                  ? {
                                      ...item,
                                      contextTokens: Number(e.target.value),
                                    }
                                  : item
                              ),
                            })
                          }
                        />
                      </Field>
                      <Field label="最大输出上限">
                        <Input
                          aria-label={`${p.name || "新供应商"}模型${modelIndex + 1}最大输出`}
                          type="number"
                          min={0}
                          max={384000}
                          value={
                            entry.maxOutputTokens === MAX_OUTPUT_AUTO
                              ? ""
                              : entry.maxOutputTokens
                          }
                          placeholder="留空=跟随模型默认"
                          onChange={(e) =>
                            edit(index, {
                              models: (p.models ?? []).map((item, i) =>
                                i === modelIndex
                                  ? {
                                      ...item,
                                      maxOutputTokens:
                                        e.target.value === ""
                                          ? MAX_OUTPUT_AUTO
                                          : Number(e.target.value),
                                    }
                                  : item
                              ),
                            })
                          }
                        />
                      </Field>
                      <Button
                        className="model-entry-remove"
                        variant="ghost"
                        size="sm"
                        aria-label={`移除模型 ${modelIndex + 1}`}
                        onClick={() =>
                          edit(index, {
                            model: p.model === entry.id ? "" : p.model,
                            models: (p.models ?? []).filter(
                              (_, i) => i !== modelIndex
                            ),
                          })
                        }
                      >
                        移除
                      </Button>
                    </div>
                  ))}
                </div>
                <div className="model-provider-actions">
                  <div className="model-provider-actions-left">
                    <Button
                      variant="outline"
                      size="sm"
                      aria-label="测试"
                      disabled={action.busy || dirty || !saved.has(p.id)}
                      onClick={() =>
                        void action.run(async () => {
                          const r = await aiApi.testProvider(p.id)
                          setTested((t) => ({
                            ...t,
                            [p.id]: `连接成功 · ${r.model} · ${r.elapsedMs} ms`,
                          }))
                        }, "供应商连接测试完成")
                      }
                    >
                      测试连接
                    </Button>
                    <Button
                      variant="ghost"
                      size="sm"
                      onClick={() => {
                        setItems((all) => all.filter((_, i) => i !== index))
                        setDirty(true)
                      }}
                    >
                      移除
                    </Button>
                    {tested[p.id] && <span role="status">{tested[p.id]}</span>}
                  </div>
                  <Button
                    disabled={action.busy || !!discovering || !dirty}
                    onClick={() => void saveProviders()}
                  >
                    保存供应商
                  </Button>
                </div>
              </div>
            )}
          </div>
        ))}
      </div>
      <div className="model-provider-add">
        <button
          type="button"
          className="model-provider-add-button"
          disabled={items.length >= 12 || action.busy}
          onClick={addProvider}
        >
          <span aria-hidden="true">＋</span> 添加模型供应商
        </button>
        {dirty && !items.some((p) => p.id === openProvider) && (
          <Button
            disabled={action.busy || !!discovering}
            onClick={() => void saveProviders()}
          >
            保存供应商
          </Button>
        )}
      </div>
    </section>
  )
}

type RoleDraft = {
  provider: string
  model: string
  contextTokens: number
  maxOutputTokens: number
}

function RoleBindings({
  initial,
  providers,
  onSaved,
}: {
  initial: ModelRolePolicy
  providers: ModelProviders
  onSaved: () => void
}) {
  const [draft, setDraft] = useState<Record<string, RoleDraft>>(() =>
    Object.fromEntries(
      roles.map(([phase]) => {
        const r = initial.profiles[phase]
        const bound = providers.items.find(
          (provider) =>
            provider.id === r?.providerId ||
            (!r?.providerId &&
              modelsOf(provider).some((model) => model.id === r?.model))
        )
        const selected =
          bound ?? (phase === "DEFAULT" ? providers.items[0] : undefined)
        const configuredModel =
          selected && modelsOf(selected).some((model) => model.id === r?.model)
        return [
          phase,
          {
            provider: selected?.id ?? INHERIT,
            model: selected
              ? configuredModel
                ? r!.model
                : selected.model
              : "",
            contextTokens: configuredModel
              ? r!.contextTokens
              : (modelsOf(selected ?? { model: "" }).find(
                  (model) => model.id === selected?.model
                )?.contextTokens ?? 32768),
            maxOutputTokens: configuredModel
              ? r!.maxOutputTokens
              : (modelsOf(selected ?? { model: "" }).find(
                  (model) => model.id === selected?.model
                )?.maxOutputTokens ?? MAX_OUTPUT_AUTO),
          },
        ]
      })
    )
  )
  const [dirty, setDirty] = useState(
    !initial.profiles.DEFAULT?.providerId && providers.items.length > 0
  )
  const action = useAction()
  const options: [string, string][] = [
    [INHERIT, "跟随默认模型"],
    ...providers.items.map((p): [string, string] => [p.id, p.name]),
  ]
  function edit(phase: string, patch: Partial<RoleDraft>) {
    setDraft((d) => {
      const next = { ...d[phase]!, ...patch }
      if (patch.provider && patch.provider !== d[phase]?.provider) {
        const provider = providers.items.find((p) => p.id === patch.provider)
        const spec =
          provider && modelsOf(provider).find((m) => m.id === provider.model)
        next.model = provider?.model ?? ""
        next.contextTokens = spec?.contextTokens ?? 32768
        next.maxOutputTokens = spec?.maxOutputTokens ?? MAX_OUTPUT_AUTO
      }
      if (patch.model && patch.model !== d[phase]?.model) {
        const provider = providers.items.find((p) => p.id === next.provider)
        const spec =
          provider && modelsOf(provider).find((m) => m.id === patch.model)
        if (spec) {
          next.contextTokens = spec.contextTokens
          next.maxOutputTokens = spec.maxOutputTokens
        }
      }
      return { ...d, [phase]: next }
    })
    setDirty(true)
  }
  function profiles() {
    const result: Record<string, ModelRole> = {}
    for (const [phase] of roles) {
      const r = draft[phase]!
      if (!r.model.trim()) continue
      const provider = providers.items.find((item) => item.id === r.provider)
      const spec =
        provider && modelsOf(provider).find((item) => item.id === r.model)
      if (!spec)
        throw new Error(
          `「${roles.find(([id]) => id === phase)?.[1]}」所选模型未配置`
        )
      const outputOverLimit =
        spec.maxOutputTokens !== MAX_OUTPUT_AUTO &&
        r.maxOutputTokens !== MAX_OUTPUT_AUTO &&
        r.maxOutputTokens > spec.maxOutputTokens
      if (r.contextTokens > spec.contextTokens || outputOverLimit)
        throw new Error(
          `「${roles.find(([id]) => id === phase)?.[1]}」的调用预算不能超过模型目录上限`
        )
      result[phase] = {
        model: r.model.trim(),
        contextTokens: r.contextTokens,
        maxOutputTokens: r.maxOutputTokens,
        providerId: r.provider,
      }
    }
    return result
  }
  if (providers.items.length === 0)
    return (
      <p className="model-provider-empty">
        添加并保存供应商后，即可设置默认模型和任务模型。
      </p>
    )
  return (
    <section
      id="model-roles"
      className="model-settings-section model-role-section"
    >
      <div className="model-settings-section-head">
        <div>
          <h2>任务模型</h2>
          <p>设置默认模型；需要时可为特定任务指定不同模型和调用预算。</p>
        </div>
        {!initial.profiles.DEFAULT?.providerId &&
          providers.items.length > 0 && (
            <span className="model-role-notice">默认模型尚未保存</span>
          )}
      </div>
      <Feedback error={action.error} notice={action.notice} />
      <div className="model-role-table">
        <div className="model-role-row model-role-head" aria-hidden>
          <span>角色</span>
          <span>供应商</span>
          <span>模型</span>
          <span>上下文</span>
          <span>最大输出</span>
        </div>
        {roles.map(([phase, label, hint]) => {
          const r = draft[phase]!
          const selectedProvider = providers.items.find(
            (item) => item.id === r.provider
          )
          const selectedSpec =
            selectedProvider &&
            modelsOf(selectedProvider).find((item) => item.id === r.model)
          return (
            <div
              key={phase}
              role="group"
              aria-label={label}
              className="model-role-row"
            >
              <div>
                <div className="text-sm font-medium">{label}</div>
                <div className="text-xs text-muted-foreground">{hint}</div>
              </div>
              <div className="model-role-cell" data-label="供应商">
                <Choice
                  ariaLabel={label + "供应商"}
                  value={r.provider}
                  options={
                    phase === "DEFAULT"
                      ? options.filter(([value]) => value !== INHERIT)
                      : options
                  }
                  onChange={(provider) => edit(phase, { provider })}
                />
              </div>
              <div className="model-role-cell" data-label="模型">
                {r.provider !== INHERIT && (
                  <Choice
                    ariaLabel={label + "已配置模型"}
                    value={r.model}
                    options={[
                      ...modelsOf(
                        providers.items.find((p) => p.id === r.provider) ?? {
                          model: "",
                        }
                      ).map((m): [string, string] => [m.id, m.name]),
                    ]}
                    onChange={(model) => edit(phase, { model })}
                  />
                )}
              </div>
              <div className="model-role-cell" data-label="上下文 tokens">
                {r.provider === INHERIT ? (
                  <span className="text-xs text-muted-foreground">
                    跟随默认
                  </span>
                ) : (
                  <Input
                    aria-label={label + "上下文"}
                    type="number"
                    min={2048}
                    max={selectedSpec?.contextTokens ?? 1048576}
                    value={r.contextTokens}
                    onChange={(e) =>
                      edit(phase, { contextTokens: Number(e.target.value) })
                    }
                  />
                )}
              </div>
              <div className="model-role-cell" data-label="最大输出 tokens">
                {r.provider === INHERIT ? (
                  <span className="text-xs text-muted-foreground">
                    跟随默认
                  </span>
                ) : (
                  <div className="model-role-output">
                    <Input
                      aria-label={label + "最大输出"}
                      type="number"
                      min={0}
                      max={
                        selectedSpec &&
                        selectedSpec.maxOutputTokens !== MAX_OUTPUT_AUTO
                          ? selectedSpec.maxOutputTokens
                          : 384000
                      }
                      value={
                        r.maxOutputTokens === MAX_OUTPUT_AUTO
                          ? ""
                          : r.maxOutputTokens
                      }
                      placeholder="跟随默认"
                      onChange={(e) =>
                        edit(phase, {
                          maxOutputTokens:
                            e.target.value === ""
                              ? MAX_OUTPUT_AUTO
                              : Number(e.target.value),
                        })
                      }
                    />
                    {selectedSpec && (
                      <Tooltip>
                        <TooltipTrigger
                          render={
                            <Button
                              type="button"
                              variant="outline"
                              size="icon"
                              aria-label="使用模型上限"
                              onClick={() => {
                                const { contextTokens, maxOutputTokens } =
                                  selectedSpec
                                const atLimit =
                                  r.contextTokens === contextTokens &&
                                  r.maxOutputTokens === maxOutputTokens
                                if (!atLimit)
                                  edit(phase, {
                                    contextTokens,
                                    maxOutputTokens,
                                  })
                                const outputText =
                                  maxOutputTokens === MAX_OUTPUT_AUTO
                                    ? "跟随模型默认"
                                    : `${maxOutputTokens.toLocaleString()} tokens`
                                saveFeedback.show(
                                  `${label}：上下文 ${contextTokens.toLocaleString()}，最大输出 ${outputText}。${atLimit ? "" : "保存任务模型后生效。"}`,
                                  false,
                                  atLimit
                                    ? "当前已达到模型上限"
                                    : maxOutputTokens === MAX_OUTPUT_AUTO
                                      ? "已设为跟随模型默认"
                                      : "已填入模型上限"
                                )
                              }}
                            >
                              <HugeiconsIcon
                                icon={ArrowUpToLineIcon}
                                aria-hidden
                              />
                            </Button>
                          }
                        />
                        <TooltipContent>
                          将上下文和最大输出设为模型上限
                        </TooltipContent>
                      </Tooltip>
                    )}
                  </div>
                )}
              </div>
            </div>
          )
        })}
      </div>
      <div className="model-role-footer">
        <span>任务开始后会锁定本次执行使用的模型设置。</span>
        <Button
          aria-label="保存角色"
          disabled={action.busy || !dirty}
          onClick={() =>
            void action.run(
              async () => {
                await aiApi.saveRolePolicy({ ...initial, profiles: profiles() })
                onSaved()
              },
              "模型角色已保存",
              { toast: true }
            )
          }
        >
          保存任务模型
        </Button>
      </div>
    </section>
  )
}
