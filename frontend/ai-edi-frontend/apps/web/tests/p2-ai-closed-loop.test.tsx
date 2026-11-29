import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { ExceptionsPage } from "../src/pages/Exceptions/ExceptionsPage"
import { PartnerGuideTab } from "../src/pages/Partners/PartnerGuideTab"
import { OrderSyncPage } from "../src/pages/OrderSync/OrderSyncPage"

describe("P2-3 closed-loop UI interactions", () => {
  const fetchMock = vi.fn()

  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal("fetch", fetchMock)
  })

  it("triggers contextual exception diagnosis (IG + AK3/AK4) on ExceptionsPage", async () => {
    fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url.includes("/ops/exceptions/exc-1/diagnose") && init?.method === "POST") {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: {
              exceptionId: "exc-1",
              aiUsed: false,
              modeLabel: "确定性规则与实施指南基线诊断",
              extractedHints: ["AK3", "PO1"],
              partnerGuideSummary: "v2 · REJECT · 必填段=[BEG,N1,PO1,CTT]",
              diagnosisText: "第5段 PO1 缺少单价元素 PO104",
              actionCards: [
                {
                  id: "c1",
                  type: "PARTNER_GUIDE",
                  title: "查看伙伴实施指南与规则",
                  summary: "",
                  actionLabel: "前往",
                  targetHash: "#/partners?partner=TGT",
                },
              ],
            },
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.includes("/ops/exceptions/exc-1")) {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: {
              item: {
                id: "exc-1",
                partnerCode: "TGT",
                docType: "850",
                sourceStage: "X12_PARSE",
                sourceRefId: "ev-1",
                orderNumber: "PO-1",
                errorCode: "ACK997_REJECTED_AK5_R",
                severity: "HIGH",
                summary: "997 AK3*PO1*5*8",
                status: "OPEN",
                assignee: "",
                resolutionNote: "",
                createdAt: 1700000000000,
                updatedAt: 1700000000000,
              },
              playbook: {
                errorCode: "ACK997_REJECTED_AK5_R",
                category: "X12",
                title: "997 拒收",
                likelyCauses: ["段规则错误"],
                checkSteps: ["核对 AK3/AK4"],
                replayable: false,
                replayHint: "不可重放",
              },
              replays: [],
              aiDiagnosisAvailable: false,
            },
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      return new Response(
        JSON.stringify({
          code: "0000",
          data: {
            items: [
              {
                id: "exc-1",
                partnerCode: "TGT",
                docType: "850",
                sourceStage: "X12_PARSE",
                sourceRefId: "ev-1",
                orderNumber: "PO-1",
                errorCode: "ACK997_REJECTED_AK5_R",
                severity: "HIGH",
                summary: "997 AK3*PO1*5*8",
                status: "OPEN",
                assignee: "",
                resolutionNote: "",
                createdAt: 1700000000000,
                updatedAt: 1700000000000,
              },
            ],
            total: 1,
            page: 1,
            size: 20,
            counts: { OPEN: 1 },
          },
        }),
        { headers: { "content-type": "application/json" } }
      )
    })

    const user = userEvent.setup()
    render(<ExceptionsPage initialId="exc-1" />)
    const btn = await screen.findByRole("button", { name: /上下文根因诊断/ })
    await user.click(btn)
    expect(await screen.findByText(/第5段 PO1 缺少单价元素 PO104/)).toBeTruthy()
    expect(screen.getByText(/线索：AK3 · PO1/)).toBeTruthy()
  })

  it("runs guide diff & MAP assist on PartnerGuideTab", async () => {
    fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url.includes("/guides/850/diff") && init?.method === "POST") {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: {
              partnerCode: "TGT",
              docType: "850",
              direction: "INBOUND",
              baselineVersion: 1,
              diff: {
                addedRequiredSegments: ["N9"],
                removedRequiredSegments: [],
                observedNewSegmentsInSample: ["N9"],
                missingRequiredInSample: [],
                ruleChanges: [],
                mappingActionHints: ["新增必填段 N9"],
              },
              aiAssisted: false,
              mappingDraftAdvice: "建议在 MAP 补充 N9 段映射",
            },
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      return new Response(
        JSON.stringify({
          code: "0000",
          data: {
            orgId: "DEFAULT",
            partnerCode: "TGT",
            docType: "850",
            direction: "INBOUND",
            version: 1,
            locked: false,
            onViolation: "REJECT",
            requiredSegments: ["BEG", "PO1"],
            elementRules: [],
            updatedBy: "admin",
            updatedAt: 1700000000000,
            persisted: true,
          },
        }),
        { headers: { "content-type": "application/json" } }
      )
    })

    const user = userEvent.setup()
    render(<PartnerGuideTab code="TGT" />)
    const diffBtn = await screen.findByRole("button", { name: /版本\/样本差异分析/ })
    await user.click(diffBtn)
    expect(await screen.findByText(/新增必填段：N9/)).toBeTruthy()
    expect(screen.getByText(/建议在 MAP 补充 N9 段映射/)).toBeTruthy()
  })

  it("shows 850 risk queue and approves blocked order on OrderSyncPage", async () => {
    fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url.includes("/order850/risks/job-1/approve") && init?.method === "POST") {
        return new Response(JSON.stringify({ code: "0000", data: { id: "r1", jobId: "job-1", status: "APPROVED" } }), {
          headers: { "content-type": "application/json" },
        })
      }
      if (url.includes("/order850/risks")) {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: [
              {
                id: "r1",
                jobId: "job-1",
                partnerCode: "TGT",
                orderId: "PO-RISK-1",
                status: "BLOCKED",
                violations: [],
                aiExplanation: "未知 SKU: EXT-NEW-99",
                decidedBy: "",
                decidedNote: "",
                createdAt: 1700000000000,
                decidedAt: null,
              },
            ],
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.includes("/sku-mappings")) {
        return new Response(JSON.stringify({ code: "0000", data: [] }), {
          headers: { "content-type": "application/json" },
        })
      }
      if (url.includes("/partners")) {
        return new Response(JSON.stringify({ code: "0000", data: [] }), {
          headers: { "content-type": "application/json" },
        })
      }
      return new Response(
        JSON.stringify({ code: "0000", data: { items: [], total: 0, page: 1, size: 20, counts: {} } }),
        { headers: { "content-type": "application/json" } }
      )
    })

    const user = userEvent.setup()
    render(<OrderSyncPage partner="TGT" view="risks" onView={() => {}} />)
    expect(await screen.findByText(/PO-RISK-1/)).toBeTruthy()
    await user.click(screen.getByRole("button", { name: "确认放行" }))
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(([url]) => String(url).includes("/order850/risks/job-1/approve"))
      ).toBe(true)
    )
  })
})
