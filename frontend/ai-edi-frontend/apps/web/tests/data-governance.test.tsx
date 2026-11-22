import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { DataGovernanceSection } from "../src/pages/Governance/DataGovernanceSection"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it("renders data governance policy, runs redaction preview, and saves LOCAL_ONLY compliance updates", async () => {
  const user = userEvent.setup()
  let policyState = {
    orgId: "default",
    revision: 1,
    hotRetentionDays: 90,
    coldArchiveDays: 365,
    auditRetentionDays: 730,
    aiOutboundMode: "REDACTED_ONLY",
    maskEmail: true,
    maskPhone: true,
    maskTaxId: true,
    maskBankAccount: true,
    allowRawPayloadToAi: false,
    allowExternalWebSearch: false,
    allowedAiFields: ["partnerCode", "orderId", "errorCode"],
    updatedBy: "system",
    updatedAt: 0,
  }
  let savedPayload: Record<string, unknown> | null = null

  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url.endsWith("/api/admin/governance/data-policy") && method === "GET") {
      return jsonOk({
        policy: policyState,
        archive: {
          available: true,
          enabled: true,
          hotDays: 90,
          previewDays: 365,
          running: false,
          lastRun: 1730000000000,
        },
      })
    }
    if (url.endsWith("/api/admin/governance/data-policy/preview-redaction") && method === "POST") {
      return jsonOk({
        aiOutboundMode: policyState.aiOutboundMode,
        maskedFieldCount: 2,
        appliedRules: ["MASK_EMAIL", "MASK_PHONE"],
        sanitizedText: "Partner contact a***@example.com phone [PHONE_REDACTED]",
      })
    }
    if (url.endsWith("/api/admin/governance/data-policy") && method === "PUT") {
      savedPayload = JSON.parse(String(init?.body || "{}"))
      policyState = {
        ...policyState,
        ...savedPayload,
        revision: 2,
        updatedBy: "admin",
      }
      return jsonOk({
        policy: policyState,
        archive: {
          available: true,
          enabled: true,
          hotDays: 90,
          previewDays: 365,
          running: false,
          lastRun: 1730000000000,
        },
      })
    }
    return new Response("{}", {
      status: 404,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  const onSaved = vi.fn()
  render(<DataGovernanceSection canEdit={true} onSaved={onSaved} />)

  await waitFor(() => expect(screen.getByText(/当前版本 v1/)).toBeTruthy())
  expect(screen.getByText(/自动归档已开启/)).toBeTruthy()

  // Preview redaction
  await user.click(screen.getByRole("button", { name: "试算脱敏效果" }))
  await waitFor(() => expect(screen.getByText(/命中脱敏项 2 处/)).toBeTruthy())
  expect(screen.getByText(/\[PHONE_REDACTED\]/)).toBeTruthy()

  // Switch outbound mode to LOCAL_ONLY and save
  await user.click(screen.getByLabelText(/仅限本地模型（LOCAL_ONLY）/))
  await user.click(screen.getByRole("button", { name: "保存数据治理策略" }))

  await waitFor(() =>
    expect(savedPayload).toMatchObject({
      revision: 1,
      aiOutboundMode: "LOCAL_ONLY",
      allowRawPayloadToAi: false,
    })
  )
  await waitFor(() => expect(onSaved).toHaveBeenCalledTimes(1))
})
