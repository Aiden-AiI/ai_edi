import { afterEach, beforeEach, expect, it, vi } from "vitest"
import { act, renderHook } from "@testing-library/react"
import { useRemote } from "../src/hooks/useRemote"
vi.mock("../src/services/api", () => ({
  authStore: { subscribe: () => () => {}, snapshot: () => "" },
  errorMessage: (error: Error) => error.message,
}))
beforeEach(() => { vi.useFakeTimers(); vi.spyOn(document, "visibilityState", "get").mockReturnValue("visible") })
afterEach(() => { vi.useRealTimers(); vi.restoreAllMocks() })
async function tick(ms = 0) { await act(async () => { await vi.advanceTimersByTimeAsync(ms) }) }
it("refreshes quietly and retains the previous list when a poll fails", async () => {
  const load = vi.fn().mockResolvedValueOnce(["old"]).mockRejectedValueOnce(new Error("offline")).mockResolvedValue(["new"])
  const { result, unmount } = renderHook(() => useRemote("page:2", load, { pollIntervalMs: 5000 }))
  await tick()
  expect(result.current.data).toEqual(["old"])
  await tick(5000)
  expect(result.current.data).toEqual(["old"])
  expect(result.current.loading).toBe(false)
  expect(result.current.error).toBe("offline")
  await tick(5000)
  expect(result.current.data).toEqual(["new"])
  expect(result.current.error).toBe("")
  unmount()
  await tick(10000)
  expect(load).toHaveBeenCalledTimes(3)
})
it("pauses hidden pages and updates immediately on returning", async () => {
  const visibility = vi.spyOn(document, "visibilityState", "get")
  const load = vi.fn().mockResolvedValue([])
  const { unmount } = renderHook(() => useRemote("records", load, { pollIntervalMs: 5000 }))
  await tick()
  visibility.mockReturnValue("hidden")
  act(() => document.dispatchEvent(new Event("visibilitychange")))
  await tick(15000)
  expect(load).toHaveBeenCalledTimes(1)
  visibility.mockReturnValue("visible")
  act(() => document.dispatchEvent(new Event("visibilitychange")))
  await tick()
  expect(load).toHaveBeenCalledTimes(2)
  unmount()
})
it("does not overlap slow requests and stops polling when disabled", async () => {
  let resolve!: (value: string[]) => void
  const load = vi.fn().mockImplementation(() => new Promise<string[]>((done) => { resolve = done }))
  const { result, rerender, unmount } = renderHook(({ interval }) => useRemote("records", load, { pollIntervalMs: interval }), { initialProps: { interval: 5000 } })
  await tick(15000)
  expect(load).toHaveBeenCalledTimes(1)
  await act(async () => { resolve(["done"]) })
  await tick(5000)
  expect(load).toHaveBeenCalledTimes(2)
  rerender({ interval: 0 })
  await tick()
  expect(load).toHaveBeenCalledTimes(3)
  await act(async () => { resolve(["stopped"]) })
  await tick(10000)
  expect(result.current.data).toEqual(["stopped"])
  expect(load).toHaveBeenCalledTimes(3)
  unmount()
})
