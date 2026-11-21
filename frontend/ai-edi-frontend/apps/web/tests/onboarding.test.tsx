import { it, expect } from "vitest"
import { render, screen, fireEvent } from "@testing-library/react"
import {
  OnboardingPage,
  onboardingProblems,
} from "../src/pages/Onboarding/OnboardingPage"
it("keeps simulated provisioning gated by configuration, readiness and fresh evidence", async () => {
  render(<OnboardingPage />)
  expect(
    (screen.getByRole("button", { name: "搭建测试通道" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  fireEvent.click(screen.getByRole("button", { name: "填入示例配置" }))
  fireEvent.click(screen.getByRole("button", { name: "使用演示证书" }))
  fireEvent.click(screen.getByRole("button", { name: "校验配置" }))
  fireEvent.click(screen.getByRole("button", { name: "搭建测试通道" }))
  const test = screen.getByRole("button", {
    name: "运行模拟测试",
  }) as HTMLButtonElement
  expect(test.disabled).toBe(true)
  fireEvent.click(
    screen.getByRole("checkbox", { name: "分销商已配置本方资料，并同意测试" })
  )
  fireEvent.click(test)
  expect(
    (screen.getByRole("button", { name: "查看启用确认" }) as HTMLButtonElement)
      .disabled
  ).toBe(false)
  fireEvent.change(screen.getByLabelText("伙伴 AS2 ID"), {
    target: { value: "NEW_ID" },
  })
  expect(
    (screen.getByRole("button", { name: "查看启用确认" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  expect(
    (
      screen.getByRole("checkbox", {
        name: "分销商已配置本方资料，并同意测试",
      }) as HTMLInputElement
    ).checked
  ).toBe(false)
})
it("requires conditional credentials, valid CIDR and HTTPS", () => {
  const errors = onboardingProblems(
    {
      mdn: "异步",
      network: "限制 IP",
      ips: "300.0.0.1/33",
      auth: "Basic",
      mtls: "要求",
      url: "http://example.com",
      as2Id: "has space",
      timeout: "oops",
      retry: "oops",
    },
    false
  )
  expect(errors).toContain("本方异步MDN地址")
  expect(errors).toContain("HTTP凭据引用")
  expect(errors).toContain("TLS身份引用")
  expect(errors).toContain("来源IP / CIDR格式无效")
  expect(errors).toContain("AS2 ID必须为无空格ASCII")
})
