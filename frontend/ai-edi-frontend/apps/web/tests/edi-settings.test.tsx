vi.mock("../src/pages/EdiSettings/ArchiveSettings", () => ({ ArchiveSettings: () => null }))
import { afterEach, expect, it, vi } from "vitest"
import {
  cleanup,
  fireEvent,
  render,
  screen,
  waitFor,
  within,
} from "@testing-library/react"
import { EdiSettingsPage } from "../src/pages/EdiSettings/EdiSettingsPage"
const active = {
  as2DataDir: "/storage/as2",
  storageRoot: "/storage/edi",
  receiveConcurrency: 8,
  orderGlobalConcurrency: 8,
  orderPerPartnerConcurrency: 2,
  orderQueueCapacity: 64,
  orderLeaseMs: 120000,
  orderPollMs: 1000,
}
const view = {
  active,
  saved: active,
  revision: "NONE",
  restartRequired: false,
  configFile: "/config/edi-runtime.properties",
  externallyManaged: [] as string[],
}
const response = (data: unknown, status = 200, info = "成功") =>
  new Response(
    JSON.stringify({
      code: status === 200 ? "0000" : String(status),
      info,
      data,
    }),
    { status, headers: { "Content-Type": "application/json" } }
  )
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})
it("saves pending settings while keeping the running values visible", async () => {
  const fetcher = vi.fn(async (_url: string, options?: RequestInit) => {
    if (options?.method === "PUT") {
      const body = JSON.parse(String(options.body))
      return response({
        ...view,
        saved: body.values,
        revision: "r2",
        restartRequired: true,
      })
    }
    return response(view)
  })
  vi.stubGlobal("fetch", fetcher)
  render(<EdiSettingsPage />)
  const concurrency = await screen.findByLabelText("接收并发上限")
  fireEvent.change(concurrency, { target: { value: "16" } })
  fireEvent.click(screen.getByRole("button", { name: "保存配置" }))
  const result = await screen.findByRole("dialog", { name: "保存成功" })
  expect(
    within(result).getByText("EDI 设置已保存；需要重启应用才能生效。")
  ).toBeTruthy()
  const write = fetcher.mock.calls.find(
    ([, options]) => options?.method === "PUT"
  )
  expect(write?.[0]).toBe("/api/admin/edi/settings")
  expect(JSON.parse(String(write?.[1]?.body))).toMatchObject({
    values: { receiveConcurrency: 16 },
    revision: "NONE",
    storageMigrationConfirmed: false,
  })
  fireEvent.click(within(result).getByRole("button", { name: "知道了" }))
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
  fireEvent.click(screen.getByRole("button", { name: "配置说明" }))
  const info = await screen.findByRole("dialog", { name: "配置说明" })
  expect(within(info).getByText("当前生效值")).toBeTruthy()
  expect(
    within(info).getByText("已保存的配置等待应用重启后生效。")
  ).toBeTruthy()
})
it("requires migration acknowledgement and preserves edits on save failure", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (_url, options) =>
      options?.method === "PUT"
        ? response(null, 409, "配置已被其他管理员修改，请刷新后重试")
        : response(view)
    )
  )
  render(<EdiSettingsPage />)
  const directory = await screen.findByLabelText("AS2 与 846 存储目录")
  fireEvent.change(directory, { target: { value: "/cloud/as2" } })
  const save = screen.getByRole("button", {
    name: "保存配置",
  }) as HTMLButtonElement
  expect(save.disabled).toBe(false)
  fireEvent.click(save)
  const confirmation = await screen.findByRole("dialog", {
    name: "确认修改存储目录",
  })
  fireEvent.click(
    within(confirmation).getByRole("button", { name: "确认保存" })
  )
  await screen.findByText("配置已被其他管理员修改，请刷新后重试")
  expect((directory as HTMLInputElement).value).toBe("/cloud/as2")
})
it("shows directory checks only in a dismissible dialog", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (_url, options) =>
      options?.method === "POST"
        ? response({
            as2: {
              path: "/storage/as2",
              type: "nfs",
              totalBytes: 1099511627776,
              usableBytes: 549755813888,
            },
            edi: {
              path: "/storage/edi",
              type: "nfs",
              totalBytes: 1099511627776,
              usableBytes: 549755813888,
            },
          })
        : response(view)
    )
  )
  render(<EdiSettingsPage />)
  await screen.findByLabelText("接收并发上限")
  fireEvent.click(screen.getByRole("button", { name: "检查存储目录" }))
  const result = await screen.findByRole("dialog", { name: "存储检查通过" })
  expect(screen.getAllByText(/总量 1 TiB · 可用 512 GiB/)).toHaveLength(2)
  fireEvent.click(within(result).getByRole("button", { name: "知道了" }))
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
  expect(screen.queryByText(/总量 1 TiB/)).toBeNull()
})
it("marks externally managed fields and does not allow edits", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () =>
      response({ ...view, externallyManaged: ["edi.as2.data-dir"] })
    )
  )
  render(<EdiSettingsPage />)
  expect(
    ((await screen.findByLabelText("AS2 与 846 存储目录")) as HTMLInputElement)
      .disabled
  ).toBe(true)
  expect(screen.queryByText(/以下字段由环境变量或启动参数管理/)).toBeNull()
  fireEvent.click(screen.getByRole("button", { name: "配置说明" }))
  expect(
    await screen.findByText(/以下字段由环境变量或启动参数管理/)
  ).toBeTruthy()
})
it("cancels a storage change without submitting and sends acknowledgement only on confirmation", async () => {
  const fetcher = vi.fn(async (_url: string, options?: RequestInit) => {
    if (options?.method === "PUT")
      return response({
        ...view,
        saved: JSON.parse(String(options.body)).values,
        revision: "r2",
        restartRequired: true,
      })
    return response(view)
  })
  vi.stubGlobal("fetch", fetcher)
  render(<EdiSettingsPage />)
  fireEvent.change(await screen.findByLabelText("AS2 与 846 存储目录"), {
    target: { value: "/nas/as2" },
  })
  fireEvent.click(screen.getByRole("button", { name: "保存配置" }))
  let dialog = await screen.findByRole("dialog", { name: "确认修改存储目录" })
  expect(
    fetcher.mock.calls.some(([, options]) => options?.method === "PUT")
  ).toBe(false)
  fireEvent.click(within(dialog).getByRole("button", { name: "取消" }))
  await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
  expect(
    (screen.getByLabelText("AS2 与 846 存储目录") as HTMLInputElement).value
  ).toBe("/nas/as2")
  fireEvent.click(screen.getByRole("button", { name: "保存配置" }))
  dialog = await screen.findByRole("dialog", { name: "确认修改存储目录" })
  fireEvent.click(within(dialog).getByRole("button", { name: "确认保存" }))
  await screen.findByRole("dialog", { name: "保存成功" })
  const write = fetcher.mock.calls.find(
    ([, options]) => options?.method === "PUT"
  )
  expect(JSON.parse(String(write?.[1]?.body)).storageMigrationConfirmed).toBe(
    true
  )
})
it("shows loading errors and invalid inputs in dialogs", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => response(null, 503, "服务不可用"))
  )
  const page = render(<EdiSettingsPage />)
  const error = await screen.findByRole("dialog", { name: "加载失败" })
  expect(within(error).getByText("服务不可用")).toBeTruthy()
  page.unmount()
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => response(view))
  )
  render(<EdiSettingsPage />)
  fireEvent.change(await screen.findByLabelText("接收并发上限"), {
    target: { value: "65" },
  })
  fireEvent.click(screen.getByRole("button", { name: "保存配置" }))
  const invalid = await screen.findByRole("dialog", { name: "输入有误" })
  expect(
    within(invalid).getByText("请检查“接收并发上限”的输入值。")
  ).toBeTruthy()
  expect(
    screen.queryByText(
      "管理文件存储、AS2 接收和 850 订单处理参数。保存后在下次启动时生效。"
    )
  ).toBeNull()
})
