import { afterEach, expect, it, vi } from "vitest"
import { order855Api } from "../src/services/order855"
afterEach(() => vi.unstubAllGlobals())
it("uses one admin prefix and encodes confirmation filters", async () => {
  const fetch = vi
    .fn()
    .mockImplementation(
      async () =>
        new Response(
          JSON.stringify({
            code: "0000",
            data: { items: [], total: 0, page: 1, pageSize: 20 },
          }),
          { headers: { "Content-Type": "application/json" } }
        )
    )
  vi.stubGlobal("fetch", fetch)
  await order855Api.browse("", 1, "PO&1", "SENT")
  const url = new URL(fetch.mock.calls[0]![0], "http://localhost")
  expect(url.pathname).toBe("/api/admin/confirmations")
  expect(url.searchParams.has("partner")).toBe(false)
  expect(url.searchParams.get("purchaseOrder")).toBe("PO&1")
  await order855Api.browse("OTHER", 2)
  expect(
    new URL(fetch.mock.calls[1]![0], "http://localhost").searchParams.get(
      "partner"
    )
  ).toBe("OTHER")
})
