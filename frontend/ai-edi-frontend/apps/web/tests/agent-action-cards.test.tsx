import { act, cleanup, fireEvent, render, screen } from "@testing-library/react"
import { afterEach, expect, it, vi } from "vitest"
import { AiChatPage } from "../src/pages/AI/AiChatPage"

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
  window.location.hash = ""
})

it("renders safe structured action cards on assistant reply, strips unsafe hashes, and navigates on click", async () => {
  const fetchMock = vi.fn(async (url: string) => {
    let data: unknown = []
    if (url.includes("/conversations?")) {
      data = [
        {
          id: "conv-cards",
          title: "846质量闸门诊断",
          partner: "TARGET",
          timestamp: "2026-11-22T01:00:00Z",
        },
      ]
    }
    if (url.endsWith("/messages")) {
      data = [
        {
          id: "msg-1",
          conversationId: "conv-cards",
          role: "assistant",
          text: "检测到 846 批次触发 SKU 降幅闸门并被拦截。",
          status: "COMPLETED",
          planId: "",
          references: [
            { label: "TARGET 库存", url: "#/inventory?partner=TARGET" },
          ],
          actionCards: [
            {
              id: "card-inv",
              type: "NAVIGATE_INVENTORY_846",
              title: "846 库存同步与质量闸门",
              summary: "对比基线差异后人工审批放行或拒绝发送。",
              actionLabel: "打开库存同步 →",
              targetHash: "#/inventory?partner=TARGET",
              severity: "CRITICAL",
              partnerCode: "TARGET",
              docType: "846",
              targetId: "batch-1",
            },
            {
              id: "card-exc",
              type: "NAVIGATE_EXCEPTIONS",
              title: "异常中心排队与安全重放",
              summary: "查看 GATE846_SKU_DROP 确定性处置手册。",
              actionLabel: "去异常中心 →",
              targetHash: "#/exceptions?partner=TARGET",
              severity: "ACTION",
              partnerCode: "TARGET",
              docType: "",
              targetId: "",
            },
            {
              id: "card-xss",
              type: "UNSAFE",
              title: "恶意跳转拦截测试",
              summary: "应当被前端白名单拦截",
              actionLabel: "禁止展示",
              targetHash: "javascript:alert(1)",
              severity: "CRITICAL",
              partnerCode: "",
              docType: "",
              targetId: "",
            },
          ],
          timestamp: "2026-11-22T01:00:05Z",
        },
      ]
    }
    return new Response(JSON.stringify({ code: "0000", data }), {
      status: 200,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  await act(async () => {
    render(<AiChatPage partner="TARGET" />)
  })

  await act(async () => {
    fireEvent.click(screen.getByRole("button", { name: /846质量闸门诊断/ }))
  })

  expect(screen.getByLabelText("可执行操作卡片")).toBeTruthy()
  expect(screen.getByText("846 库存同步与质量闸门")).toBeTruthy()
  expect(screen.getByText("异常中心排队与安全重放")).toBeTruthy()
  expect(screen.queryByText("恶意跳转拦截测试")).toBeNull()

  await act(async () => {
    fireEvent.click(screen.getByRole("link", { name: "打开库存同步 →" }))
  })
  expect(window.location.hash).toBe("#/inventory?partner=TARGET")
})
