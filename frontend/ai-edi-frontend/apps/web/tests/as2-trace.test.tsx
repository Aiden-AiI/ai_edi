import { afterEach, expect, it, vi } from "vitest"
import { cleanup, fireEvent, render, screen } from "@testing-library/react"
import { As2TracePanel } from "../src/components/edi/As2TracePanel"
afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})
it("shows real MDN and received/sent 997 directions and loads raw bytes only on request", async () => {
  const entries = [
    {
      id: "mdn:E1",
      eventId: "E1",
      type: "MDN",
      direction: "IN",
      status: "MDN_VERIFIED",
      timestamp: "2026-10-07T00:00:00Z",
      messageId: "M1",
      detail: "actual MIME",
      httpStatus: 200,
      rawAvailable: true,
    },
    {
      id: "payload:E2",
      eventId: "E2",
      type: "997",
      direction: "OUT",
      status: "MDN_VERIFIED",
      timestamp: "2026-10-07T00:00:00Z",
      messageId: "M2",
      detail: "response to inbound",
      httpStatus: null,
      rawAvailable: true,
    },
    {
      id: "payload:E3",
      eventId: "E3",
      type: "997",
      direction: "IN",
      status: "RECEIVED",
      timestamp: "2026-10-07T00:00:00Z",
      messageId: "M3",
      detail: "partner ACK",
      httpStatus: null,
      rawAvailable: true,
    },
  ]
  const fetch = vi.fn().mockImplementation(
    async (url: string) =>
      new Response(
        JSON.stringify({
          code: "0000",
          data: url.includes("/raw?")
            ? {
                body: "--boundary\r\nOriginal-Message-ID: M1\r\n",
                base64: "YQ==",
                sha256: "HASH",
                bytes: 36,
                headers: { "Content-Type": ["multipart/signed"] },
                note: "真实HTTP响应正文",
              }
            : {
                entries,
                functionalAck: {
                  status: "ACK_REJECTED",
                  required: true,
                  groups: [],
                },
              },
        }),
        { headers: { "Content-Type": "application/json" } }
      )
  )
  vi.stubGlobal("fetch", fetch)
  render(<As2TracePanel partner="P" eventId="E1" />)
  await screen.findByText("发送 → 997")
  expect(screen.getByText("接收 ← 997")).toBeTruthy()
  expect(screen.getByText("接收 ← MDN")).toBeTruthy()
  expect(screen.getByText(/997已拒绝/)).toBeTruthy()
  expect(fetch).toHaveBeenCalledTimes(1)
  fireEvent.click(screen.getByRole("button", { name: "查看MDN原文" }))
  await screen.findByText(/Original-Message-ID: M1/)
  expect(screen.getByRole("button", { name: "复制原文" })).toBeTruthy()
  expect(screen.getByRole("button", { name: "下载原消息文件" })).toBeTruthy()
  const url = new URL(fetch.mock.calls[1]![0], "http://localhost")
  expect(url.searchParams.get("entry")).toBe("mdn:E1")
  expect(fetch.mock.calls.every((call) => !call[1]?.method)).toBe(true)
})
it("legacy missing MDN never offers generated replacement raw text", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn().mockResolvedValue(
      new Response(
        JSON.stringify({
          code: "0000",
          data: {
            entries: [
              {
                id: "mdn:OLD",
                eventId: "OLD",
                type: "MDN",
                direction: "IN",
                status: "MDN_VERIFIED",
                timestamp: null,
                messageId: "M",
                detail: "未保存原文",
                httpStatus: null,
                rawAvailable: false,
              },
            ],
            functionalAck: null,
          },
        }),
        { headers: { "Content-Type": "application/json" } }
      )
    )
  )
  render(<As2TracePanel partner="P" eventId="OLD" />)
  await screen.findByText("未保存原文")
  expect(screen.queryByRole("button", { name: "查看MDN原文" })).toBeNull()
})
