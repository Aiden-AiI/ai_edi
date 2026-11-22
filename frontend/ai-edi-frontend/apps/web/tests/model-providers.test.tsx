import { beforeEach, expect, it, vi } from "vitest"
import { render, screen, waitFor, within } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { SaveFeedbackToast } from "../src/components/common/SaveFeedbackToast"
import { ModelProvidersPanel } from "../src/pages/AiSettings/ModelProvidersPanel"
import type { ModelProviderDraft, ModelProviders } from "../src/services/ai"
import { saveFeedback } from "../src/services/saveFeedback"

const fetchMock = vi.fn()
const puts = (suffix: string) =>
  fetchMock.mock.calls
    .filter(([url, o]) => String(url).endsWith(suffix) && o?.method === "PUT")
    .map(([, o]) => JSON.parse(o.body as string))

beforeEach(() => {
  while (saveFeedback.snapshot()) saveFeedback.dismiss()
  vi.stubGlobal("fetch", fetchMock)
  fetchMock.mockReset()
  let savedProviders: ModelProviders | undefined
  fetchMock.mockImplementation(async (url: string, options?: RequestInit) => {
    let data: unknown
    if (url.endsWith("/ai/model/providers")) {
      if (options?.method === "PUT") {
        const request = JSON.parse(options.body as string) as {
          items: ModelProviderDraft[]
        }
        savedProviders = {
          revision: 2,
          items: request.items.map(({ apiKey, ...provider }) => ({
            ...provider,
            keyConfigured: Boolean(apiKey) || provider.id === "deepseek",
          })),
        }
      }
      data = savedProviders ?? {
        revision: 1,
        items: [
          {
            id: "deepseek",
            name: "DeepSeek",
            baseUrl: "https://api.deepseek.com",
            completionsPath: "/chat/completions",
            model: "deepseek-chat",
            models: [
              {
                id: "deepseek-chat",
                name: "DeepSeek Chat",
                contextTokens: 32768,
                maxOutputTokens: 4096,
              },
              {
                id: "deepseek-reasoner",
                name: "DeepSeek Reasoner",
                contextTokens: 65536,
                maxOutputTokens: 8192,
              },
            ],
            keyConfigured: true,
          },
        ],
      }
    } else if (url.endsWith("/ai/model/providers/deepseek/discover"))
      data = {
        metadataComplete: false,
        models: [
          {
            id: "deepseek-chat",
            name: "DeepSeek Chat",
            contextTokens: 65536,
            maxOutputTokens: 8192,
          },
          {
            id: "deepseek-reasoner",
            name: "DeepSeek Reasoner",
            contextTokens: 131072,
          },
          { id: "deepseek-coder", name: "DeepSeek Coder" },
        ],
      }
    else if (url.endsWith("/agent/model-policy"))
      data =
        options?.method === "PUT"
          ? { ...JSON.parse(options.body as string), revision: 4 }
          : {
              revision: 3,
              profiles: {
                INTENT: {
                  model: "deepseek-chat",
                  contextTokens: 8192,
                  maxOutputTokens: 512,
                  providerId: "deepseek",
                },
              },
              prices: [{ model: "deepseek-chat" }],
            }
    return new Response(JSON.stringify({ code: "0000", data }), {
      headers: { "Content-Type": "application/json" },
    })
  })
})

it("selects a registered model for a phase and saves a provider default", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  const model = await screen.findByRole("combobox", {
    name: "意图识别已配置模型",
  })
  expect(
    within(screen.getByRole("group", { name: "意图识别" })).getByText(
      "DeepSeek"
    )
  ).toBeTruthy()
  await user.click(model)
  await user.click(
    await screen.findByRole("option", { name: "DeepSeek Reasoner" })
  )
  await user.click(screen.getByRole("button", { name: "保存角色" }))
  await waitFor(() => expect(puts("/agent/model-policy")).toHaveLength(1))
  const saved = puts("/agent/model-policy")[0]
  expect(saved.revision).toBe(3)
  expect(saved.prices).toEqual([{ model: "deepseek-chat" }])
  expect(saved.profiles).toEqual({
    DEFAULT: {
      model: "deepseek-chat",
      contextTokens: 32768,
      maxOutputTokens: 4096,
      providerId: "deepseek",
    },
    INTENT: {
      model: "deepseek-reasoner",
      contextTokens: 65536,
      maxOutputTokens: 8192,
      providerId: "deepseek",
    },
  })
})

it("edits a saved model limit and lets a role use that configured limit", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  const provider = await screen.findByRole("group", { name: "DeepSeek" })
  await user.click(within(provider).getByText("展开编辑模型及容量 ↓"))
  const limit = within(provider).getByRole("spinbutton", {
    name: "DeepSeek模型1最大输出",
  })
  await user.clear(limit)
  await user.type(limit, "6000")
  await user.click(screen.getByRole("button", { name: "保存供应商" }))
  await waitFor(() => expect(puts("/ai/model/providers")).toHaveLength(1))
  expect(
    puts("/ai/model/providers")[0].items[0].models[0].maxOutputTokens
  ).toBe(6000)

  const intent = screen.getByRole("group", { name: "意图识别" })
  await user.click(within(intent).getByRole("button", { name: "使用模型上限" }))
  await user.click(screen.getByRole("button", { name: "保存角色" }))
  await waitFor(() => expect(puts("/agent/model-policy")).toHaveLength(1))
  expect(puts("/agent/model-policy")[0].profiles.INTENT.maxOutputTokens).toBe(
    6000
  )
})

it("imports new entries and refreshes only the returned capacities of existing models", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  const provider = await screen.findByRole("group", { name: "DeepSeek" })
  await user.click(within(provider).getByText("展开编辑模型及容量 ↓"))
  await user.click(
    within(provider).getByRole("button", { name: "获取模型与容量" })
  )
  expect(await within(provider).findByText("发现 3 个模型")).toBeTruthy()
  expect(
    within(provider).getByText(/上下文 131[,.]072 · 最大输出 未提供/)
  ).toBeTruthy()
  expect(
    within(provider).getByText("上下文 未提供 · 最大输出 未提供")
  ).toBeTruthy()
  await user.click(
    within(provider).getByRole("checkbox", { name: /DeepSeek Coder/ })
  )
  await user.click(
    within(provider).getByRole("button", { name: "导入选中模型" })
  )
  expect(
    (
      within(provider).getByRole("textbox", {
        name: "DeepSeek模型3 ID",
      }) as HTMLInputElement
    ).value
  ).toBe("deepseek-coder")
  expect(
    (
      within(provider).getByRole("spinbutton", {
        name: "DeepSeek模型3上下文",
      }) as HTMLInputElement
    ).value
  ).toBe("32768")
  await user.click(screen.getByRole("button", { name: "保存供应商" }))
  await waitFor(() => expect(puts("/ai/model/providers")).toHaveLength(1))
  expect(puts("/ai/model/providers")[0].items[0].models).toEqual([
    {
      id: "deepseek-chat",
      name: "DeepSeek Chat",
      contextTokens: 65536,
      maxOutputTokens: 8192,
    },
    {
      id: "deepseek-reasoner",
      name: "DeepSeek Reasoner",
      contextTokens: 131072,
      maxOutputTokens: 8192,
    },
    {
      id: "deepseek-coder",
      name: "DeepSeek Coder",
      contextTokens: 32768,
      maxOutputTokens: 0,
    },
  ])
  expect(
    fetchMock.mock.calls.some(([url]) =>
      String(url).endsWith("/ai/model/providers/deepseek/discover")
    )
  ).toBe(true)
})

it("shows feedback when the role already uses both directory limits", async () => {
  const user = userEvent.setup()
  render(
    <>
      <ModelProvidersPanel />
      <SaveFeedbackToast />
    </>
  )
  const role = await screen.findByRole("group", { name: "默认模型" })
  await user.click(within(role).getByRole("button", { name: "使用模型上限" }))
  expect(await screen.findByText("当前已达到模型上限")).toBeTruthy()
  expect(puts("/agent/model-policy")).toHaveLength(0)
})

it("sends a new provider's key once and never echoes the configured flag", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  await screen.findByRole("combobox", { name: "意图识别已配置模型" })
  await user.click(screen.getByRole("button", { name: "添加模型供应商" }))
  await user.click(screen.getByRole("button", { name: "添加供应商" }))
  const added = screen.getByRole("group", { name: "新供应商" })
  await user.type(within(added).getByLabelText("名称"), "Qwen")
  await user.type(
    within(added).getByLabelText("API 基础地址"),
    "https://dashscope.example"
  )
  await user.type(
    within(added).getByLabelText("供应商默认模型 ID"),
    "qwen-plus"
  )
  await user.type(within(added).getByLabelText("API Key"), "unit-test-key")
  expect(
    (within(added).getByRole("button", { name: "测试" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  await user.click(screen.getByRole("button", { name: "保存供应商" }))
  await waitFor(() => expect(puts("/ai/model/providers")).toHaveLength(1))
  const body = puts("/ai/model/providers")[0]
  expect(body.revision).toBe(1)
  expect(body.items).toHaveLength(2)
  expect(body.items[0]).toEqual({
    id: "deepseek",
    name: "DeepSeek",
    baseUrl: "https://api.deepseek.com",
    completionsPath: "/chat/completions",
    modelsPath: "/v1/models",
    model: "deepseek-chat",
    models: [
      {
        id: "deepseek-chat",
        name: "DeepSeek Chat",
        contextTokens: 32768,
        maxOutputTokens: 4096,
      },
      {
        id: "deepseek-reasoner",
        name: "DeepSeek Reasoner",
        contextTokens: 65536,
        maxOutputTokens: 8192,
      },
    ],
    apiKey: "",
  })
  expect(body.items[1]).toMatchObject({
    name: "Qwen",
    model: "qwen-plus",
    apiKey: "unit-test-key",
  })
  expect(body.items[1].id).toMatch(/^[a-z0-9][a-z0-9_-]{0,31}$/)
})

it("adds the DSH plugin as a local OpenAI-compatible provider", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  await screen.findByRole("combobox", { name: "意图识别已配置模型" })
  await user.click(screen.getByRole("button", { name: "添加模型供应商" }))
  await user.click(screen.getByRole("button", { name: "接入 DSH 插件" }))
  const dsh = screen.getByRole("group", { name: "DSH Our Free Model" })
  expect(
    (within(dsh).getByLabelText("API 基础地址") as HTMLInputElement).value
  ).toBe("http://127.0.0.1:18899")
  expect(
    (within(dsh).getByLabelText("供应商默认模型 ID") as HTMLInputElement).value
  ).toBe("kilo-auto/free")
  await user.type(within(dsh).getByLabelText("API Key"), "local-gateway-key")
  await user.click(screen.getByRole("button", { name: "保存供应商" }))
  await waitFor(() => expect(puts("/ai/model/providers")).toHaveLength(1))
  expect(puts("/ai/model/providers")[0].items[1]).toEqual({
    id: "dsh-our-free-model",
    name: "DSH Our Free Model",
    baseUrl: "http://127.0.0.1:18899",
    completionsPath: "/v1/chat/completions",
    modelsPath: "/v1/models",
    model: "kilo-auto/free",
    models: [
      {
        id: "kilo-auto/free",
        name: "kilo-auto/free",
        contextTokens: 32768,
        maxOutputTokens: 0,
      },
    ],
    apiKey: "local-gateway-key",
  })
})

it("adds the WorkBuddy international model through the channel relay", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  await screen.findByRole("combobox", { name: "意图识别已配置模型" })
  await user.click(screen.getByRole("button", { name: "添加模型供应商" }))
  await user.click(screen.getByRole("button", { name: "接入 WorkBuddy 模型" }))
  const workbuddy = screen.getByRole("group", {
    name: "WorkBuddy 国际版 (DSH)",
  })
  expect(
    (within(workbuddy).getByLabelText("API 基础地址") as HTMLInputElement).value
  ).toBe("http://127.0.0.1:18326")
  expect(
    (within(workbuddy).getByLabelText("供应商默认模型 ID") as HTMLInputElement)
      .value
  ).toBe("workbuddy-ai/deepseek-v4.1-flash")
  await user.type(
    within(workbuddy).getByLabelText("API Key"),
    "channel-relay-key"
  )
  await user.click(screen.getByRole("button", { name: "保存供应商" }))
  await waitFor(() => expect(puts("/ai/model/providers")).toHaveLength(1))
  expect(puts("/ai/model/providers")[0].items[1]).toEqual({
    id: "dsh-workbuddy-ai",
    name: "WorkBuddy 国际版 (DSH)",
    baseUrl: "http://127.0.0.1:18326",
    completionsPath: "/v1/chat/completions",
    modelsPath: "/v1/models",
    model: "workbuddy-ai/deepseek-v4.1-flash",
    models: [
      {
        id: "workbuddy-ai/deepseek-v4.1-flash",
        name: "DeepSeek V4.1 Flash · WorkBuddy 免费",
        contextTokens: 1000000,
        maxOutputTokens: 128000,
      },
    ],
    apiKey: "channel-relay-key",
  })
})

it("clears a phase binding when it follows the default model", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  const role = await screen.findByRole("group", { name: "意图识别" })
  expect(
    within(role).getByRole("combobox", { name: "意图识别已配置模型" })
  ).toBeTruthy()
  await user.click(
    within(role).getByRole("combobox", { name: "意图识别供应商" })
  )
  await user.click(await screen.findByRole("option", { name: "跟随默认模型" }))
  expect(
    within(role).queryByRole("combobox", { name: "意图识别已配置模型" })
  ).toBeNull()
  await user.click(screen.getByRole("button", { name: "保存角色" }))
  await waitFor(() => expect(puts("/agent/model-policy")).toHaveLength(1))
  expect(puts("/agent/model-policy")[0].profiles).toEqual({
    DEFAULT: {
      model: "deepseek-chat",
      contextTokens: 32768,
      maxOutputTokens: 4096,
      providerId: "deepseek",
    },
  })
})

it("adds the Ollama local model provider cleanly without requiring an API key", async () => {
  const user = userEvent.setup()
  render(<ModelProvidersPanel />)
  await screen.findByRole("combobox", { name: "意图识别已配置模型" })
  await user.click(screen.getByRole("button", { name: "添加模型供应商" }))
  await user.click(screen.getByRole("button", { name: "接入 Ollama 本地模型" }))
  const ollama = await screen.findByRole("group", {
    name: "Ollama 本地模型",
  })
  expect(
    (within(ollama).getByLabelText("API 基础地址") as HTMLInputElement).value
  ).toBe("http://127.0.0.1:11434")
  expect(within(ollama).getByText(/本地可免密/)).toBeTruthy()
  await user.click(screen.getByRole("button", { name: "保存供应商" }))
  await waitFor(() => expect(puts("/ai/model/providers")).toHaveLength(1))
  expect(puts("/ai/model/providers")[0].items[1]).toEqual({
    id: "ollama",
    name: "Ollama 本地模型",
    baseUrl: "http://127.0.0.1:11434",
    completionsPath: "/v1/chat/completions",
    modelsPath: "/v1/models",
    model: "qwen2.5:14b",
    models: [
      {
        id: "qwen2.5:14b",
        name: "qwen2.5:14b",
        contextTokens: 32768,
        maxOutputTokens: 0,
      },
    ],
    apiKey: "",
  })
})
