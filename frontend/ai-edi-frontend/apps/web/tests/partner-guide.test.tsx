import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { PartnerGuideTab } from "../src/pages/Partners/PartnerGuideTab"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it("loads partner guide, adds required segment, runs dry-run preview, and saves locked guide", async () => {
  const user = userEvent.setup()
  let guideState = {
    orgId: "DEFAULT",
    partnerCode: "TARGET",
    docType: "850",
    direction: "INBOUND",
    version: 0,
    locked: false,
    onViolation: "REJECT" as "REJECT" | "WARN",
    requiredSegments: ["BEG", "N1", "PO1"],
    elementRules: [
      {
        segmentTag: "BEG",
        position: 1,
        required: true,
        allowedValues: ["00", "05"],
        minLength: 2,
        maxLength: 2,
        description: "BEG01 交易目的代码",
      },
    ],
    updatedBy: "system",
    updatedAt: 0,
    persisted: false,
  }
  let savedBody: Record<string, unknown> | null = null

  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url.endsWith("/api/admin/partners/TARGET/guides/850?direction=INBOUND") && method === "GET") {
      return jsonOk(guideState)
    }
    if (url.endsWith("/api/admin/partners/TARGET/guides/850/dry-run") && method === "POST") {
      return jsonOk({
        docType: "850",
        interchangeControlNumber: "000000001",
        senderId: "PARTNER",
        receiverId: "SELF",
        totalSegments: 10,
        displayedSegments: 10,
        truncated: false,
        guideApplied: true,
        guideSummary: "已应用实施指南 TARGET/850 (INBOUND) v0 · 违规动作: REJECT",
        segments: [
          {
            segmentPosition: 4,
            transactionSetCode: "850",
            transactionControlNumber: "0001",
            tag: "BEG",
            tagName: "采购订单起始段 (850 Beginning)",
            elements: [
              {
                position: 1,
                code: "BEG01",
                name: "交易目的代码",
                value: "99",
                codeMeaning: "",
                hasError: true,
                errorMessage: "违反实施指南：码表值不合规（code value BEG01=\"99\"，允许值: 00/05）",
              },
            ],
            errors: [
              {
                position: 4,
                segmentTag: "BEG",
                location: "1",
                code: "X12_GUIDE_CODE_INVALID",
                message: "违反实施指南：码表值不合规（code value BEG01=\"99\"，允许值: 00/05）",
              },
            ],
          },
        ],
        errors: [
          {
            position: 4,
            segmentTag: "BEG",
            location: "1",
            code: "X12_GUIDE_CODE_INVALID",
            message: "违反实施指南：码表值不合规（code value BEG01=\"99\"，允许值: 00/05）",
          },
        ],
      })
    }
    if (url.endsWith("/api/admin/partners/TARGET/guides/850") && method === "PUT") {
      savedBody = JSON.parse(String(init?.body || "{}")) as Record<string, unknown>
      guideState = {
        ...guideState,
        version: 1,
        locked: Boolean(savedBody.locked),
        requiredSegments: (savedBody.requiredSegments as string[]) || [],
        elementRules: (savedBody.elementRules as typeof guideState.elementRules) || [],
        persisted: true,
        updatedBy: "admin",
        updatedAt: 1730000000000,
      }
      return jsonOk(guideState)
    }
    throw new Error(`Unexpected fetch: ${method} ${url}`)
  })
  vi.stubGlobal("fetch", fetchMock)

  render(<PartnerGuideTab code="TARGET" />)
  await screen.findByText("BEG")
  expect(screen.getByText("未保存默认草案")).toBeTruthy()

  await user.type(screen.getByPlaceholderText("新增段标识（如 BEG / N1）"), "REF")
  await user.click(screen.getByRole("button", { name: "添加段" }))
  expect(screen.getByText("REF")).toBeTruthy()

  await user.click(screen.getByRole("button", { name: "执行干跑校验" }))
  await screen.findByText(/采购订单起始段 \(850 Beginning\)/)
  expect(screen.getAllByText(/X12_GUIDE_CODE_INVALID/).length).toBeGreaterThan(0)

  await user.click(screen.getByRole("button", { name: "保存实施指南" }))
  await screen.findByText("伙伴实施指南已保存")
  await waitFor(() => {
    expect(savedBody?.requiredSegments).toEqual(["BEG", "N1", "PO1", "REF"])
  })
})
