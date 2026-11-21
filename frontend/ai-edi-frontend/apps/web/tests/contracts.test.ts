import { beforeEach, describe, it, expect, vi } from "vitest"
import { partnersApi, as2Api, ordersApi } from "../src/services/edi"
import { api, authStore } from "../src/services/api"
const mock = vi.fn(() =>
  Promise.resolve(
    new Response(JSON.stringify({ code: "0000", data: {} }), {
      headers: { "content-type": "application/json" },
    })
  )
)
beforeEach(() => {
  mock.mockClear()
  vi.stubGlobal("fetch", mock)
  authStore.set("")
})
const last = () => mock.mock.calls.at(-1) as unknown as [string, RequestInit]
describe("original API contracts", () => {
  it("keeps partner code escaping and exact policy flags", async () => {
    const body = {
      certificateFingerprint: "abc",
      compressBeforeSigning: false,
      sendSigned: true,
      sendEncrypted: true,
      requireSigned: true,
      requireEncrypted: true,
      allowedCidrs: ["127.0.0.1/32"],
    }
    await as2Api.savePolicy("A / B", body)
    expect(last()[0]).toBe("/api/admin/as2/partners/A%20%2F%20B/policy")
    expect(last()[1].method).toBe("PUT")
    expect(JSON.parse(String(last()[1].body))).toEqual(body)
  })
  it("preserves single, batch and uncertain reconciliation confirmation", async () => {
    await ordersApi.push("P", "id", true)
    expect(last()[0]).toBe("/api/admin/as2/partners/P/order850/jobs/id/push")
    expect(JSON.parse(String(last()[1].body))).toEqual({ confirmed: true })
    await ordersApi.batch("P", ["a", "b"], true)
    expect(last()[0]).toBe("/api/admin/as2/partners/P/order850/jobs/push-batch")
    expect(JSON.parse(String(last()[1].body))).toEqual({
      ids: ["a", "b"],
      confirmed: true,
    })
    await ordersApi.reconcile("P", "id", {
      delivered: false,
      confirmed: true,
      evidence: "核对未收到",
    })
    expect(last()[0]).toBe("/api/admin/order850/jobs/id/reconcile?partner=P")
    expect(JSON.parse(String(last()[1].body)).delivered).toBe(false)
  })
  it("uses database pagination and original filters", async () => {
    await ordersApi.jobs(
      new URLSearchParams({
        partner: "P",
        status: "PENDING",
        query: "123",
        page: "2",
        size: "10",
      })
    )
    expect(last()[0]).toBe(
      "/api/admin/order850/jobs?partner=P&status=PENDING&query=123&page=2&size=10"
    )
  })
  it("keeps file uploads multipart and explicit confirmation", async () => {
    const data = new FormData()
    data.set("file", new File(["ST*850"], "test.edi"))
    data.set("confirmed", "true")
    await as2Api.send("P", data)
    expect(last()[1].body).toBe(data)
    expect(last()[1].headers).not.toHaveProperty("Content-Type")
    await partnersApi.uploadCertificate("P", data)
    expect(last()[0]).toBe("/api/admin/partners/P/certificates")
  })
  it("keeps token only in memory and supports clear", async () => {
    authStore.set(" test-token ")
    await api("/partners")
    expect(last()[1].headers).toHaveProperty(
      "Authorization",
      "Bearer test-token"
    )
    expect(localStorage.length).toBe(0)
    authStore.set("")
    await api("/partners")
    expect(last()[1].headers).not.toHaveProperty("Authorization")
  })
  it("surfaces backend errors instead of success UI", async () => {
    mock.mockImplementationOnce(() =>
      Promise.resolve(
        new Response(JSON.stringify({ code: "403", info: "denied" }), {
          status: 403,
          headers: { "content-type": "application/json" },
        })
      )
    )
    await expect(api("/partners")).rejects.toThrow("denied")
  })
  it("uses workflow revision for optimistic update", async () => {
    await ordersApi.saveWorkflow("P", false, 7)
    expect(last()[1].method).toBe("PUT")
    expect(JSON.parse(String(last()[1].body))).toEqual({
      enabled: false,
      revision: 7,
    })
  })
})
