import { afterEach, expect, test, vi } from "vitest"
import { applyLiveDelta, streamChatMessage, type ChatMessage } from "@/services/ai"

afterEach(() => vi.unstubAllGlobals())

test("reads split SSE frames and ignores keepalives", async () => {
  const message = { id: "task", conversationId: "conversation", role: "assistant", text: "完成", status: "COMPLETED", planId: "", references: [], timestamp: "2026-10-14T00:00:00Z" } satisfies ChatMessage
  const encoder = new TextEncoder()
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(encoder.encode(':keepalive\r\n\r\nevent:mess'))
      controller.enqueue(encoder.encode(`age\r\ndata:${JSON.stringify(message)}\r`))
      controller.enqueue(encoder.encode('\n\r\n'))
      controller.close()
    },
  })
  const fetchMock = vi.fn().mockResolvedValue(new Response(body, { headers: { "Content-Type": "text/event-stream" } }))
  vi.stubGlobal("fetch", fetchMock)
  const received: ChatMessage[] = []
  await streamChatMessage("conversation", "task", new AbortController().signal, (item) => received.push(item))
  expect(received).toEqual([message])
  expect(fetchMock.mock.calls[0][0]).toContain("/conversations/conversation/messages/task/stream")
  expect(fetchMock.mock.calls[0][1].headers.Accept).toBe("text/event-stream")
})

test("delivers answer deltas separately from message snapshots", async () => {
  const encoder = new TextEncoder()
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      controller.enqueue(encoder.encode('event:delta\ndata:{"generation":1,"from":0,"text":"| a |\\n"}\n\n'))
      controller.close()
    },
  })
  vi.stubGlobal("fetch", vi.fn(async () => new Response(body, { headers: { "Content-Type": "text/event-stream" } })))
  const deltas: unknown[] = []
  const messages: unknown[] = []
  await streamChatMessage("c", "m", new AbortController().signal, (m) => messages.push(m), (d) => deltas.push(d))
  expect(messages).toEqual([])
  expect(deltas).toEqual([{ generation: 1, from: 0, text: "| a |\n" }])
})

test("appends contiguous live deltas and restarts on a new generation", () => {
  let live = applyLiveDelta(undefined, { generation: 1, from: 0, text: "AS2 " })
  live = applyLiveDelta(live, { generation: 1, from: 4, text: "是协议" })
  expect(live).toEqual({ generation: 1, text: "AS2 是协议" })
  expect(applyLiveDelta(live, { generation: 1, from: 2, text: "x" })).toEqual(live)
  expect(applyLiveDelta(live, { generation: 2, from: 0, text: "重写" })).toEqual({ generation: 2, text: "重写" })
  expect(applyLiveDelta(live, { generation: 3, from: 5, text: "x" })).toBeUndefined()
})
