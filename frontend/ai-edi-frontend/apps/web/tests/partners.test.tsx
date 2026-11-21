import { it, expect, vi } from "vitest"
import { render, screen, fireEvent, waitFor } from "@testing-library/react"
import { PartnersPage } from "../src/pages/Partners/PartnersPage"
const partner = {
  id: 10,
  partnerCode: "P",
  partnerName: "Partner",
  status: "ENABLED",
  mode: "SHADOW",
  as2Id: "PEER",
  selfAs2Id: "SELF",
  as2Url: "https://peer.example/as2",
  signAlgorithm: "SHA-256",
  encryptAlgorithm: "AES256_CBC",
  compress: true,
  mdnMode: "SYNC",
  mdnSigned: true,
  connectTimeoutMs: 30000,
  readTimeoutMs: 120000,
  x12Version: "00401",
  gsVersion: "004010",
  usageIndicator: "T",
  elementSeparator: "*",
  segmentTerminator: "~",
  componentSeparator: ">",
  selfIsaId: "SELF",
  isaId: "PEER",
  selfIsaQualifier: "ZZ",
  isaQualifier: "ZZ",
  gsId: "PEER",
  selfGsId: "SELF",
}
it("retains partner form semantics and exact save payload without database id", async () => {
  const fetch = vi.fn((url: string, options?: RequestInit) => {
    const data = url.includes("/workflows/partners/")
      ? [{ code: "850", installed: true, nodes: ["AS2", "X12", "MAP", "REST"] }]
      : url === "/api/admin/partners"
        ? [partner]
        : url.endsWith("/certificates") ||
            url.endsWith("/rules") ||
            url.endsWith("/events")
          ? []
          : url.endsWith("/self")
            ? {
                configured: true,
                as2Id: "SELF",
                publicBaseUrl: "https://self.example",
                receiveUrl: "https://self.example/api/as2/receive",
              }
            : url.endsWith("/readiness")
              ? { ready: false, message: "not ready" }
              : url.endsWith("/policy")
                ? null
                : partner
    if (options?.method === "PUT")
      return Promise.resolve(
        new Response(JSON.stringify({ code: "0000", data: partner }), {
          headers: { "content-type": "application/json" },
        })
      )
    return Promise.resolve(
      new Response(JSON.stringify({ code: "0000", data }), {
        headers: { "content-type": "application/json" },
      })
    )
  })
  vi.stubGlobal("fetch", fetch)
  render(<PartnersPage partner="P" />)
  await screen.findByRole("button", { name: "保存伙伴配置" })
  fireEvent.change(screen.getByLabelText("伙伴名称"), {
    target: { value: "Changed" },
  })
  const button = screen.getByRole("button", { name: "保存伙伴配置" })
  fireEvent.submit(button.closest("form")!)
  await waitFor(() =>
    expect(fetch.mock.calls.some(([, o]) => o?.method === "PUT")).toBe(true)
  )
  const [url, options] = fetch.mock.calls.find(([, o]) => o?.method === "PUT")!
  expect(url).toBe("/api/admin/partners/P")
  const body = JSON.parse(String(options?.body))
  expect(body.partnerName).toBe("Changed")
  expect(body.signAlgorithm).toBe("SHA-256")
  expect(body.encryptAlgorithm).toBe("AES256_CBC")
  expect(body.compress).toBe(true)
  expect(body.mdnSigned).toBe(true)
  expect(body.connectTimeoutMs).toBe(30000)
  expect(body).not.toHaveProperty("id")
  expect(fetch.mock.calls.some(([url]) => url.includes("/send-test"))).toBe(
    false
  )
})
