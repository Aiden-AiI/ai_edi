import { cleanup, render, screen } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { ReadableX12View } from "../src/pages/Messages/ReadableX12View"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it("loads human-readable X12 dictionary view, shows truncation warning, and filters violating segments", async () => {
  const user = userEvent.setup()
  const fetchMock = vi.fn(async (input: RequestInfo | URL) => {
    const url = String(input)
    if (url.includes("/api/admin/as2/partners/NORTHWIND/events/ev-100/readable")) {
      return jsonOk({
        docType: "846",
        interchangeControlNumber: "000000777",
        senderId: "NORTHWIND",
        receiverId: "YTSUPPLY",
        totalSegments: 4500,
        displayedSegments: 2000,
        truncated: true,
        guideApplied: true,
        guideSummary: "已应用实施指南 NORTHWIND/846 (OUTBOUND) v2 · 违规动作: WARN",
        segments: [
          {
            segmentPosition: 1,
            transactionSetCode: "",
            transactionControlNumber: "",
            tag: "ISA",
            tagName: "交换控制头 (Interchange Header)",
            elements: [
              {
                position: 15,
                code: "ISA15",
                name: "测试/生产标志 (T/P)",
                value: "P",
                codeMeaning: "生产环境",
                hasError: false,
                errorMessage: "",
              },
            ],
            errors: [],
          },
          {
            segmentPosition: 6,
            transactionSetCode: "846",
            transactionControlNumber: "0001",
            tag: "QTY",
            tagName: "数量信息段 (Quantity)",
            elements: [
              {
                position: 1,
                code: "QTY01",
                name: "数量限定符",
                value: "99",
                codeMeaning: "",
                hasError: true,
                errorMessage: "违反实施指南：码表值不合规（code value QTY01=\"99\"，允许值: 33/17）",
              },
            ],
            errors: [
              {
                position: 6,
                segmentTag: "QTY",
                location: "1",
                code: "X12_GUIDE_CODE_INVALID",
                message: "违反实施指南：码表值不合规（code value QTY01=\"99\"，允许值: 33/17）",
              },
            ],
          },
        ],
        errors: [
          {
            position: 6,
            segmentTag: "QTY",
            location: "1",
            code: "X12_GUIDE_CODE_INVALID",
            message: "违反实施指南：码表值不合规（code value QTY01=\"99\"，允许值: 33/17）",
          },
        ],
      })
    }
    throw new Error(`Unexpected fetch: ${url}`)
  })
  vi.stubGlobal("fetch", fetchMock)

  render(<ReadableX12View partnerCode="NORTHWIND" eventId="ev-100" />)
  await user.click(screen.getByRole("button", { name: "加载可读化 X12 视图" }))

  await screen.findByText("大报文保护已触发：当前仅展示前 2000 段（总计 4500 段），完整原文请使用原文下载功能。")
  expect(screen.getByText("交换控制头 (Interchange Header)")).toBeTruthy()
  expect(screen.getByText("数量信息段 (Quantity)")).toBeTruthy()
  expect(screen.getByText("生产环境")).toBeTruthy()

  await user.click(screen.getByLabelText("仅看异常段"))
  expect(screen.queryByText("交换控制头 (Interchange Header)")).toBeNull()
  expect(screen.getByText("数量信息段 (Quantity)")).toBeTruthy()
})
