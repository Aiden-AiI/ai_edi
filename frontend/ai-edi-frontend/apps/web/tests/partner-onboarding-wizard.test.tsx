import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { beforeEach, describe, expect, it, vi } from "vitest"
import { PartnersPage } from "../src/pages/Partners/PartnersPage"

describe("Partner 4-step Onboarding Wizard", () => {
  const fetchMock = vi.fn()

  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal("fetch", fetchMock)
  })

  it("guides user through Step 1 profile -> Step 2 cert -> Step 3 readiness -> Step 4 test send & receipt", async () => {
    const partnerObj = {
      partnerCode: "WIZ",
      partnerName: "Wizard Partner",
      status: "ENABLED",
      mode: "LIVE",
      as2Id: "WIZ-AS2",
      selfAs2Id: "SELF-AS2",
      as2Url: "https://wiz.example/as2",
      signAlgorithm: "SHA-256",
      encryptAlgorithm: "AES256_CBC",
      compress: false,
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
    }
    let created = false
    let enabled = false
    let savedPolicy: Record<string, unknown> | null = null
    let sendTestStatus = "MDN_VERIFIED"
    let partnerName = "Wizard Partner"

    fetchMock.mockImplementation(async (url: string, init?: RequestInit) => {
      if (url === "/api/admin/partners" && init?.method === "POST") {
        created = true
        const parsed = JSON.parse(String(init.body || "{}"))
        enabled = parsed.status === "ENABLED"
        partnerName = parsed.partnerName || partnerName
        return new Response(
          JSON.stringify({ code: "0000", data: { ...partnerObj, status: enabled ? "ENABLED" : "DISABLED", partnerName } }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url === "/api/admin/partners/WIZ" && init?.method === "PUT") {
        const parsed = JSON.parse(String(init.body || "{}"))
        enabled = parsed.status === "ENABLED"
        partnerName = parsed.partnerName || partnerName
        return new Response(
          JSON.stringify({ code: "0000", data: { ...partnerObj, status: enabled ? "ENABLED" : "DISABLED", partnerName } }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url === "/api/admin/partners") {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: created ? [{ ...partnerObj, status: enabled ? "ENABLED" : "DISABLED", partnerName }] : [],
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.endsWith("/partners/WIZ")) {
        return new Response(
          JSON.stringify({ code: "0000", data: { ...partnerObj, status: enabled ? "ENABLED" : "DISABLED", partnerName } }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.endsWith("/policy") && init?.method === "PUT") {
        savedPolicy = JSON.parse(String(init.body || "{}"))
        return new Response(JSON.stringify({ code: "0000", data: savedPolicy }), {
          headers: { "content-type": "application/json" },
        })
      }
      if (url.endsWith("/policy")) {
        return new Response(JSON.stringify({ code: "0000", data: savedPolicy }), {
          headers: { "content-type": "application/json" },
        })
      }
      if (url.endsWith("/rules")) {
        return new Response(JSON.stringify({ code: "0000", data: [] }), {
          headers: { "content-type": "application/json" },
        })
      }
      if (url.endsWith("/certificates")) {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: [
              {
                subjectDn: "CN=WIZ-AS2",
                notBefore: "2026-01-01",
                notAfter: "2027-01-01",
                fingerprintSha256: "ABCDEF123456",
                status: "ACTIVE",
              },
            ],
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.endsWith("/readiness")) {
        const ready = enabled && !!savedPolicy?.certificateFingerprint
        const message = !enabled
          ? "请先启用伙伴配置"
          : !savedPolicy?.certificateFingerprint
            ? "请先保存伙伴通信策略并选择公钥证书"
            : "AS2 配置和公钥证书均已就绪"
        return new Response(JSON.stringify({ code: "0000", data: { ready, message } }), {
          headers: { "content-type": "application/json" },
        })
      }
      if (url.includes("/test-message")) {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: {
              direction: "OUTBOUND",
              content: "ISA*00*...~ST*850*0001~IEA*1*1~",
              filename: "test-850.edi",
              senderId: "SELF",
              receiverId: "WIZ",
              controlNumber: "000000001",
            },
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.endsWith("/send-test") && init?.method === "POST") {
        return new Response(
          JSON.stringify({ code: "0000", data: { status: sendTestStatus } }),
          { headers: { "content-type": "application/json" } }
        )
      }
      if (url.endsWith("/events")) {
        return new Response(
          JSON.stringify({
            code: "0000",
            data: [
              {
                id: "ev-wiz-1",
                partnerCode: "WIZ",
                direction: "OUT",
                messageId: "<wiz@test>",
                status: sendTestStatus,
                timestamp: "2026-11-29T10:00:00Z",
                detail: "MDN OK",
                bytes: 256,
              },
            ],
          }),
          { headers: { "content-type": "application/json" } }
        )
      }
      return new Response(JSON.stringify({ code: "0000", data: {} }), {
        headers: { "content-type": "application/json" },
      })
    })

    const user = userEvent.setup()
    render(<PartnersPage partner="" />)

    await user.click(screen.getByRole("button", { name: "一键接入向导" }))
    expect(await screen.findByText("伙伴一键接入向导")).toBeTruthy()

    // Step 1: fill core partner fields (default DISABLED) and save
    fireEvent.change(screen.getByLabelText("伙伴编码"), { target: { value: "WIZ" } })
    fireEvent.change(screen.getByLabelText("伙伴名称"), { target: { value: "Wizard Partner" } })
    fireEvent.change(screen.getByLabelText("伙伴 AS2 ID"), { target: { value: "WIZ-AS2" } })
    fireEvent.change(screen.getByLabelText("本方 AS2 ID"), { target: { value: "SELF-AS2" } })
    fireEvent.change(screen.getByLabelText("伙伴接收 URL"), { target: { value: "https://wiz.example/as2" } })

    const saveBtn = screen.getByRole("button", { name: "保存伙伴配置" })
    fireEvent.submit(saveBtn.closest("form")!)

    // Auto advances to Step 2 and displays parsed certificate metadata + AS2 policy form
    expect(await screen.findByText("CN=WIZ-AS2")).toBeTruthy()
    expect(screen.getByText("ABCDEF123456")).toBeTruthy()

    // Save AS2 policy in Step 2 (ACTIVE cert + CIDR whitelist)
    fireEvent.change(screen.getByLabelText("接收 IP 白名单（每行一个 IP / CIDR）"), {
      target: { value: "203.0.113.10/32" },
    })
    const savePolicyBtn = screen.getByRole("button", { name: "保存 AS2 通信策略" })
    fireEvent.submit(savePolicyBtn.closest("form")!)
    await waitFor(() =>
      expect(
        fetchMock.mock.calls.some(
          ([u, i]) => String(u).endsWith("/policy") && (i as RequestInit | undefined)?.method === "PUT"
        )
      ).toBe(true)
    )
    expect(savedPolicy?.certificateFingerprint).toBe("ABCDEF123456")

    // Verify Step 2 -> Step 1 form re-syncs with async GET /partners/WIZ when returning
    partnerName = "Wizard Partner Synced"
    await user.click(screen.getByRole("button", { name: /上一步：基础档案/ }))
    await waitFor(() => {
      const nameInput = screen.getByLabelText("伙伴名称") as HTMLInputElement
      expect(nameInput.value).toBe("Wizard Partner Synced")
    })
    await user.click(screen.getByRole("button", { name: /跳过保存，进入第 2 步/ }))

    // Step 3: starts NOT READY because initial status is DISABLED; clicking enable makes it READY
    await user.click(screen.getByRole("button", { name: /下一步：连通性就绪度检查/ }))
    expect(await screen.findByText(/请先启用伙伴配置/)).toBeTruthy()

    // While NOT READY, verify Step 4 blocks sending (disabled button)
    await user.click(screen.getByRole("button", { name: /下一步：生成测试 X12 并连通测试/ }))
    await user.click(screen.getByRole("button", { name: "一键生成测试 X12" }))
    expect(await screen.findByText(/尚未通过第 3 步连通性就绪度检查/)).toBeTruthy()
    expect(
      (screen.getByRole("button", { name: "发送连通测试并检查回执" }) as HTMLButtonElement).disabled
    ).toBe(true)

    // Return to Step 3 and enable partner -> READY
    await user.click(screen.getByRole("button", { name: /返回第 3 步检查就绪度/ }))
    await user.click(screen.getByRole("button", { name: "启用伙伴并复检" }))
    expect(await screen.findByText(/AS2 配置和公钥证书均已就绪/)).toBeTruthy()

    // Step 4: UNCONFIRMED / SEND_FAILED must show error and NOT mark Step 4 completed with checkmark
    await user.click(screen.getByRole("button", { name: /下一步：生成测试 X12 并连通测试/ }))
    sendTestStatus = "UNCONFIRMED"
    const confirmBox = screen.getByRole("checkbox")
    await user.click(confirmBox)
    fireEvent.submit(confirmBox.closest("form")!)

    expect(await screen.findByText(/UNCONFIRMED.*严禁自动重发/)).toBeTruthy()
    const step4Btn = screen.getByRole("button", { name: /4\. 测试发送与回执/ })
    expect(step4Btn.textContent).not.toContain("✓")
    expect(screen.queryByText(/测试报文已发送，请核对下方 MDN 与 997 状态/)).toBeNull()

    // Successful MDN_VERIFIED completes Step 4 with green checkmark
    sendTestStatus = "MDN_VERIFIED"
    fireEvent.submit(confirmBox.closest("form")!)
    await waitFor(() =>
      expect(step4Btn.textContent).toContain("✓")
    )
    expect(await screen.findByText(/<wiz@test>/)).toBeTruthy()
  })
})
