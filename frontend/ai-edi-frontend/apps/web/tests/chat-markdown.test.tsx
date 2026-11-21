import { fireEvent, render, screen } from "@testing-library/react"
import { describe, expect, it, vi } from "vitest"
import { ChatMarkdown, UserText } from "../src/pages/AI/ChatMarkdown"

describe("chat Markdown", () => {
  it("renders headings, lists, tables and copyable fenced code", async () => {
    const copy = vi.fn().mockResolvedValue(undefined)
    vi.stubGlobal("navigator", { clipboard: { writeText: copy } })
    render(
      <ChatMarkdown
        text={
          '## 订单结果\n\n- **成功**\n\n| 订单 | 状态 |\n| --- | --- |\n| 850 | 完成 |\n\n```json\n{"ok":true}\n```'
        }
      />
    )
    expect(screen.getByRole("heading", { name: "订单结果" })).toBeTruthy()
    expect(screen.getByRole("listitem").textContent).toContain("成功")
    expect(screen.getByRole("table").textContent).toContain("850")
    fireEvent.click(screen.getByRole("button", { name: "复制代码" }))
    expect(copy).toHaveBeenCalledWith('{"ok":true}')
    expect(await screen.findByText("已复制")).toBeTruthy()
  })
  it("does not execute HTML, unsafe links or load remote images", () => {
    const { container } = render(
      <ChatMarkdown
        text={
          "<script>alert(1)</script>\n\n[危险](javascript:alert%281%29)\n\n![示例](https://example.com/pixel.png)\n\n[订单](#/orders)"
        }
      />
    )
    expect(container.querySelector("script")).toBeNull()
    expect(container.querySelector("img")).toBeNull()
    expect(screen.getByText("危险").closest("a")).toBeNull()
    expect(
      screen.getByRole("link", { name: "订单" }).getAttribute("href")
    ).toBe("#/orders")
    expect(
      screen.getByRole("link", { name: "图片：示例" }).getAttribute("rel")
    ).toBe("noopener noreferrer")
  })
})

describe("user text", () => {
  it("keeps EDI separators, underscores and angle brackets exactly as typed", () => {
    const { container } = render(
      <UserText text={"查一下 UI_TEST 的报文\nISA*00*          *00*<ZZ>*SENDER_ID~\nN1*ST*_WAREHOUSE_~"} />
    )
    expect(container.querySelector("em, strong")).toBeNull()
    expect(container.textContent).toContain("ISA*00*          *00*<ZZ>*SENDER_ID~")
    expect(container.textContent).toContain("N1*ST*_WAREHOUSE_~")
  })
  it("frames fenced blocks as copyable code without parsing the rest", () => {
    render(<UserText text={"请看:\n```\nST*850*0001~\n```\n**不是加粗**"} />)
    expect(screen.getByText("ST*850*0001~").tagName).toBe("PRE")
    expect(screen.getByText("**不是加粗**")).toBeTruthy()
  })
})

describe("order evidence", () => {
  it("separates each log and frames JSON and stack traces as code", () => {
    render(
      <ChatMarkdown
        text={
          "请核对不完整证据或补充明确查询条件后重新发起。\n\n### 已取得的工具结果\n\nOMS核对：EVIDENCE_FOUND\n\n2026-10-05T08:38:28.871Z · yangteng-trading-platform-service · 订单不存在：TEST850\n\n2026-10-05T08:38:28.733Z · yangteng-trading-platform-service · 开始同步订单信息到OMS:{\"ytOrder\":{\"orderId\":\"TEST850\"}}\n\n2026-10-05T08:38:28.922Z · yangteng-trading-platform-service · 数据库中未查询到订单数据\ncom.alibaba.cola.exception.BizException: 数据库中未查询到订单数据\n\tat com.yt.app.order.service.OrderServiceImpl.syncOrderToOms(OrderServiceImpl.java:190)\n[日志已截断]"
        }
      />
    )
    expect(screen.getByRole("heading", { name: "已取得的工具结果" })).toBeTruthy()
    const logs = document.querySelectorAll(".chat-log")
    expect(logs).toHaveLength(3)
    expect(logs[0]?.textContent).toContain("订单不存在：TEST850")
    expect(logs[1]?.querySelector("pre")?.textContent).toContain('"orderId": "TEST850"')
    expect(logs[2]?.textContent).toContain("OrderServiceImpl.java:190")
    expect(logs[2]?.textContent).toContain("日志已截断")
    expect(logs[1]?.querySelector(".chat-code pre")?.tagName).toBe("PRE")
  })
})

describe("assistant Markdown", () => {
  it("shows raw HTML-like EDI tokens as text instead of dropping them", () => {
    const { container } = render(<ChatMarkdown text={"分隔符为 <GS> 段"} />)
    expect(container.textContent).toContain("<GS>")
  })
})
