import { expect, it, vi } from "vitest"
import { once, preloadPage } from "../src/services/pageModules"
it("shares preloaded page code with subsequent navigation", async () => {
  const load = vi.fn(async () => ({ default: "page" }))
  const memoized = once(load)
  const first = memoized()
  expect(memoized()).toBe(first)
  await first
  expect(memoized()).toBe(first)
  expect(load).toHaveBeenCalledTimes(1)
})
it("retries failed preloads instead of permanently breaking navigation", async () => {
  const load = vi
    .fn()
    .mockRejectedValueOnce(new Error("offline"))
    .mockResolvedValue({ default: "page" })
  const memoized = once(load)
  await expect(memoized()).rejects.toThrow("offline")
  await expect(memoized()).resolves.toEqual({ default: "page" })
  expect(load).toHaveBeenCalledTimes(2)
})
it("ignores unsupported routes", () =>
  expect(() => preloadPage("unknown")).not.toThrow())
