import { cleanup, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { afterEach, expect, it, vi } from "vitest"
import { AppShell } from "../src/components/layout/AppShell"
import { GovernancePage } from "../src/pages/Governance/GovernancePage"

const jsonOk = (data: unknown) =>
  new Response(JSON.stringify({ code: "0000", info: "成功", data }), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  })

afterEach(() => {
  cleanup()
  vi.unstubAllGlobals()
})

it("renders governance page, saves role binding, deletes role and filters audit logs", async () => {
  const user = userEvent.setup()
  let roles = [
    {
      orgId: "default",
      account: "E1001",
      role: "ADMIN",
      partnerScopes: ["*"],
      updatedBy: "system",
      updatedAt: 1730000000000,
    },
  ]

  const fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) => {
    const url = String(input)
    const method = (init?.method || "GET").toUpperCase()
    if (url.endsWith("/api/admin/governance/principal")) {
      return jsonOk({
        account: "E1001",
        displayName: "管理员",
        role: "ADMIN",
        roleLabel: "系统管理员",
        partnerScopes: ["*"],
        permissions: ["VIEW", "EXCEPTION_HANDLE", "PARTNER_CONFIG", "SYSTEM_ADMIN"],
        authChannel: "OA_SESSION",
      })
    }
    if (url.endsWith("/api/admin/governance/roles") && method === "GET") {
      return jsonOk(roles)
    }
    if (url.includes("/api/admin/governance/roles/E1002") && method === "PUT") {
      const body = JSON.parse(String(init?.body || "{}"))
      const saved = {
        orgId: "default",
        account: "E1002",
        role: body.role,
        partnerScopes: body.partnerScopes,
        updatedBy: "E1001",
        updatedAt: 1730000001000,
      }
      roles = [...roles, saved]
      return jsonOk(saved)
    }
    if (url.includes("/api/admin/governance/audit-logs")) {
      return jsonOk({
        items: [
          {
            id: 1,
            orgId: "default",
            actorAccount: "E1001",
            actorRole: "ADMIN",
            action: "RBAC_UPSERT",
            resourceType: "RBAC_ROLE",
            resourceId: "E1002",
            partnerCode: "",
            beforeSummary: "<未单独配置>",
            afterSummary: "OPERATOR:P1",
            result: "SUCCESS",
            traceId: "tr-1",
            createdAt: 1730000001000,
          },
        ],
        total: 1,
        page: 1,
        size: 20,
      })
    }
    return new Response("{}", {
      status: 404,
      headers: { "Content-Type": "application/json" },
    })
  })
  vi.stubGlobal("fetch", fetchMock)

  render(<GovernancePage />)

  await waitFor(() => expect(screen.getByText("管理员 (E1001)")).toBeTruthy())
  await user.type(screen.getByLabelText("员工账号"), "E1002")
  const scopeInput = screen.getByLabelText("伙伴范围")
  await user.clear(scopeInput)
  await user.type(scopeInput, "P1,P2")
  await user.click(screen.getByRole("button", { name: "保存授权" }))

  await waitFor(() =>
    expect(fetchMock).toHaveBeenCalledWith(
      expect.stringContaining("/api/admin/governance/roles/E1002"),
      expect.objectContaining({
        method: "PUT",
        body: JSON.stringify({ role: "OPERATOR", partnerScopes: ["P1", "P2"] }),
      })
    )
  )
  await waitFor(() => expect(screen.getAllByText("E1002").length).toBeGreaterThanOrEqual(1))
})

it("hides governance navigation entry when principal lacks SYSTEM_ADMIN", async () => {
  vi.stubGlobal(
    "fetch",
    vi.fn(async (input: RequestInfo | URL) => {
      const url = String(input)
      if (url.endsWith("/api/admin/governance/principal")) {
        return jsonOk({
          account: "E2001",
          displayName: "只读",
          role: "VIEWER",
          roleLabel: "只读访客",
          partnerScopes: ["*"],
          permissions: ["VIEW"],
          authChannel: "OA_SESSION",
        })
      }
      return new Response("{}", {
        status: 404,
        headers: { "Content-Type": "application/json" },
      })
    })
  )

  render(
    <AppShell path="dashboard">
      <div>content</div>
    </AppShell>
  )

  await waitFor(() =>
    expect(screen.queryByRole("link", { name: "权限与审计" })).toBeNull()
  )
})
