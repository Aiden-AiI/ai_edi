import { describe, it, expect, beforeEach, vi } from "vitest"

/**
 * 管理令牌必须能从浏览器发出去，否则配置 EDI_AS2_ADMIN_TOKEN 后管理台会整体 403。
 * 这里验证：默认不发、set 后发、进 sessionStorage、?token= 引导后从地址栏抹掉。
 */
describe("admin token", () => {
  beforeEach(() => {
    vi.resetModules()
    sessionStorage.clear()
    window.history.replaceState(null, "", "/")
  })

  it("默认不发 Authorization", async () => {
    const { authHeaders } = await import("../src/services/api")
    expect(authHeaders()).toEqual({})
  })

  it("set 之后带上 Bearer 并落到 sessionStorage", async () => {
    const { authStore, authHeaders } = await import("../src/services/api")
    authStore.set("  token-value  ")
    expect(authHeaders()).toEqual({ Authorization: "Bearer token-value" })
    expect(sessionStorage.getItem("ai-edi.admin-token")).toBe("token-value")

    authStore.set("")
    expect(authHeaders()).toEqual({})
    expect(sessionStorage.getItem("ai-edi.admin-token")).toBeNull()
  })

  it("重新加载后仍能从 sessionStorage 恢复", async () => {
    sessionStorage.setItem("ai-edi.admin-token", "persisted")
    const { authHeaders } = await import("../src/services/api")
    expect(authHeaders()).toEqual({ Authorization: "Bearer persisted" })
  })

  it("?token= 引导后从地址栏移除参数", async () => {
    window.history.replaceState(null, "", "/?token=boot-me#/partners")
    const { bootstrapAdminToken, authHeaders } = await import(
      "../src/services/api"
    )
    expect(bootstrapAdminToken()).toBe(true)
    expect(authHeaders()).toEqual({ Authorization: "Bearer boot-me" })
    expect(window.location.search).not.toContain("token")
  })

  it("没有 token 参数时不做任何事", async () => {
    const { bootstrapAdminToken, authHeaders } = await import(
      "../src/services/api"
    )
    expect(bootstrapAdminToken()).toBe(false)
    expect(authHeaders()).toEqual({})
  })
})
