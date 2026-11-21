import { afterEach, expect, it, vi } from "vitest"
import { api, authStore, jsonRequest } from "../src/services/api"
const reply = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    headers: { "Content-Type": "application/json" },
  })
afterEach(() => authStore.set(""))
it("shares simultaneous identical reads but fetches again after completion", async () => {
  let release!: (r: Response) => void
  const fetcher = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          release = resolve
        })
    )
    .mockResolvedValueOnce(reply({ revision: 2 }))
  vi.stubGlobal("fetch", fetcher)
  const first = api("/partners"),
    second = api("/partners")
  expect(fetcher).toHaveBeenCalledTimes(1)
  release(reply({ revision: 1 }))
  expect(await Promise.all([first, second])).toEqual([
    { revision: 1 },
    { revision: 1 },
  ])
  expect(await api("/partners")).toEqual({ revision: 2 })
  expect(fetcher).toHaveBeenCalledTimes(2)
})
it("does not share requests with separate cancellation signals", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async () => reply([]))
  )
  await Promise.all([
    api("/partners", { signal: new AbortController().signal }),
    api("/partners", { signal: new AbortController().signal }),
  ])
  expect(fetch).toHaveBeenCalledTimes(2)
})
it("isolates reads when the management token changes", async () => {
  let release!: (r: Response) => void
  const fetcher = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          release = resolve
        })
    )
    .mockResolvedValueOnce(reply("new session"))
  vi.stubGlobal("fetch", fetcher)
  const old = api("/partners")
  authStore.set("new-token")
  expect(await api("/partners")).toBe("new session")
  expect(fetcher.mock.calls[1][1].headers.Authorization).toBe(
    "Bearer new-token"
  )
  release(reply("old session"))
  await old
  expect(fetcher).toHaveBeenCalledTimes(2)
})
it("a write prevents following reads from joining an older query", async () => {
  let release!: (r: Response) => void
  const fetcher = vi
    .fn()
    .mockImplementationOnce(
      () =>
        new Promise<Response>((resolve) => {
          release = resolve
        })
    )
    .mockResolvedValueOnce(reply("saved"))
    .mockResolvedValueOnce(reply("fresh"))
  vi.stubGlobal("fetch", fetcher)
  const old = api("/partners")
  await api("/partners", jsonRequest("PUT", { name: "changed" }))
  expect(await api("/partners")).toBe("fresh")
  release(reply("old"))
  await old
  expect(fetcher).toHaveBeenCalledTimes(3)
})
it("failed queries can be retried", async () => {
  vi.stubGlobal(
    "fetch",
    vi
      .fn()
      .mockRejectedValueOnce(new TypeError("offline"))
      .mockResolvedValueOnce(reply("recovered"))
  )
  await expect(api("/partners")).rejects.toThrow("网络连接失败")
  expect(await api("/partners")).toBe("recovered")
})
