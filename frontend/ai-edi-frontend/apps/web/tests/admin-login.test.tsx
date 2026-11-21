import { describe, it, expect, beforeEach, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { currentSession, login } from "../src/services/adminAuth"
import { LoginPage } from "../src/pages/Login/LoginPage"

const fetchMock = vi.fn()

beforeEach(() => {
  vi.stubGlobal("fetch", fetchMock)
  fetchMock.mockReset()
})

function respond(status: number, body: unknown) {
  return Promise.resolve({
    ok: status >= 200 && status < 300,
    status,
    json: async () => body,
  } as Response)
}

describe("admin session state", () => {
  it("未启用统一身份登录时返回 disabled，前端不弹登录页", async () => {
    fetchMock.mockReturnValue(respond(200, { code: "8004", info: "未启用" }))
    await expect(currentSession()).resolves.toEqual({ status: "disabled" })
  })

  it("401 表示需要登录", async () => {
    fetchMock.mockReturnValue(respond(401, { code: "8002", info: "未登录" }))
    await expect(currentSession()).resolves.toEqual({ status: "anonymous" })
  })

  it("已登录时带回账号信息", async () => {
    fetchMock.mockReturnValue(
      respond(200, { code: "0000", data: { account: "E1001", displayName: "张三" } })
    )
    const state = await currentSession()
    expect(state).toEqual({
      status: "authenticated",
      session: { account: "E1001", displayName: "张三" },
    })
  })

  it("网络异常不当作未登录，避免误踢人", async () => {
    fetchMock.mockRejectedValue(new TypeError("Failed to fetch"))
    const state = await currentSession()
    expect(state.status).toBe("unavailable")
  })

  it("服务端 5xx 也按不可用处理", async () => {
    fetchMock.mockReturnValue(respond(503, { code: "8003", info: "统一身份认证服务暂不可用" }))
    const state = await currentSession()
    expect(state.status).toBe("unavailable")
  })
})

describe("login", () => {
  it("成功时返回会话", async () => {
    fetchMock.mockReturnValue(
      respond(200, { code: "0000", data: { account: "E1001", displayName: "张三" } })
    )
    const outcome = await login("E1001", "secret")
    expect(outcome.ok).toBe(true)
    expect(fetchMock.mock.calls[0][0]).toBe("/api/admin/auth/login")
    expect(fetchMock.mock.calls[0][1].credentials).toBe("same-origin")
  })

  it("失败时把服务端提示原样带出（含锁定风险提示）", async () => {
    fetchMock.mockReturnValue(
      respond(200, { code: "8001", info: "账号或密码错误（连续错误 5 次将锁定 OA 账号，请确认后再试）" })
    )
    const outcome = await login("E1001", "bad")
    expect(outcome.ok).toBe(false)
    if (!outcome.ok) expect(outcome.message).toContain("5 次")
  })
})

describe("LoginPage", () => {
  it("扫码组件填充二维码容器后，状态更新不会卸载整个登录页", async () => {
    fetchMock.mockReturnValue(respond(200, { code: "0000", data: "ding-client" }))
    window.DTFrameLogin = ({ id }) => {
      document.getElementById(id)!.innerHTML = "<span>二维码内容</span>"
    }
    render(<LoginPage onSuccess={() => {}} />)
    expect(fetchMock).not.toHaveBeenCalled()
    await userEvent.click(screen.getByRole("button", { name: "钉钉扫码" }))
    await waitFor(() => expect(screen.getByText("二维码内容")).toBeTruthy())
    expect(screen.getByRole("heading", { name: "欢迎回来" })).toBeTruthy()
    delete window.DTFrameLogin
  })

  it("显示锁定风险提示且提交中禁用按钮以防重复尝试", async () => {
    let release: (value: Response) => void = () => {}
    fetchMock.mockImplementation((url: string) => url.includes("dingtalk/client-id")
      ? respond(503, { code: "8003", info: "扫码服务暂不可用" })
      : new Promise<Response>((resolve) => (release = resolve)))

    render(<LoginPage onSuccess={() => {}} />)
    expect(screen.getByText(/连续输错 5 次会锁定 OA/)).toBeTruthy()

    await userEvent.type(screen.getByLabelText("登录名"), "E1001")
    await userEvent.type(screen.getByLabelText("密码"), "secret")
    await userEvent.click(screen.getByRole("button", { name: "登录", exact: true }))

    const button = screen.getByRole("button", { name: "登录中…" }) as HTMLButtonElement
    expect(button.disabled).toBe(true)
    expect(screen.getByText("登录中…")).toBeTruthy()
    expect(fetchMock.mock.calls.filter(([url]) => url === "/api/admin/auth/login")).toHaveLength(1)

    release({
      ok: true,
      status: 200,
      json: async () => ({ code: "0000", data: { account: "E1001", displayName: "张三" } }),
    } as Response)
  })

  it("登录失败后展示错误信息", async () => {
    fetchMock.mockImplementation((url: string) => url.includes("dingtalk/client-id")
      ? respond(503, { code: "8003", info: "扫码服务暂不可用" })
      : respond(200, { code: "8003", info: "统一身份认证服务暂不可用，请稍后重试" }))
    render(<LoginPage onSuccess={() => {}} />)
    await userEvent.type(screen.getByLabelText("登录名"), "E1001")
    await userEvent.type(screen.getByLabelText("密码"), "secret")
    await userEvent.click(screen.getByRole("button", { name: "登录", exact: true }))
    expect(await screen.findByRole("alert")).toHaveProperty(
      "textContent",
      expect.stringContaining("暂不可用")
    )
  })
})
