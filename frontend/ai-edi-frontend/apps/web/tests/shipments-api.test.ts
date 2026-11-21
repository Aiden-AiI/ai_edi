import { afterEach, expect, it, vi } from "vitest"
import { order856Api } from "../src/services/order856"
afterEach(() => vi.unstubAllGlobals())
it("uses the shared admin prefix once for standalone shipment queries", async () => {
  const fetch = vi.fn().mockResolvedValue(new Response(JSON.stringify({ code: "0000", data: { items: [], total: 0, page: 1, pageSize: 20 } }), { headers: { "Content-Type": "application/json" } }))
  vi.stubGlobal("fetch", fetch)
  await order856Api.browse("", 1, "PO&1", "SENT")
  const url = new URL(fetch.mock.calls[0]![0], "http://localhost")
  expect(url.pathname).toBe("/api/admin/shipments")
  expect(url.searchParams.get("partner")).toBe("")
  expect(url.searchParams.get("purchaseOrder")).toBe("PO&1")
  expect(url.searchParams.get("status")).toBe("SENT")
})
