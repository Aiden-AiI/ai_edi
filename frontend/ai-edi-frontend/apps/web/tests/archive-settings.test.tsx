import { beforeEach, expect, it, vi } from "vitest"
import { fireEvent, render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { ArchiveSettings } from "../src/pages/EdiSettings/ArchiveSettings"
const { get, save, run, preview } = vi.hoisted(() => ({
  get: vi.fn(),
  save: vi.fn(),
  run: vi.fn(),
  preview: vi.fn(),
}))
vi.mock("../src/services/archive", () => ({
  archiveApi: { get, save, run, preview },
}))
const policy = {
  enabled: false,
  hotDays: 90,
  batchSize: 100,
  intervalMs: 60000,
  previewDays: 365,
  revision: 0,
}
const status = {
  policy,
  running: false,
  lastRun: 0,
  events: 0,
  ports: 0,
  scanned: 0,
  skipped: 0,
  error: "",
}
beforeEach(() => {
  get.mockReset().mockResolvedValue(status)
  save.mockReset().mockResolvedValue({ ...policy, hotDays: 120, revision: 1 })
  run.mockReset().mockResolvedValue({ ...status, running: true })
  preview.mockReset().mockResolvedValue([])
})
it("loads a disabled policy and saves immediate settings without a restart", async () => {
  const user = userEvent.setup()
  render(<ArchiveSettings />)
  await screen.findByText("归档空闲")
  expect(
    (screen.getByRole("checkbox", { name: "自动归档" }) as HTMLInputElement)
      .checked
  ).toBe(false)
  fireEvent.change(screen.getByLabelText("热数据保留（天）"), {
    target: { value: "120" },
  })
  await user.click(screen.getByRole("button", { name: "保存归档策略" }))
  await screen.findByRole("dialog", { name: "保存成功" })
  expect(save).toHaveBeenCalledWith({ ...policy, hotDays: 120 })
  expect(screen.getByText("归档策略已保存并立即生效。")).toBeTruthy()
})
it("preserves changed input when policy save conflicts", async () => {
  save.mockRejectedValue(new Error("归档策略已改变，请刷新后重试"))
  const user = userEvent.setup()
  render(<ArchiveSettings />)
  await screen.findByText("归档空闲")
  fireEvent.change(screen.getByLabelText("热数据保留（天）"), {
    target: { value: "180" },
  })
  await user.click(screen.getByRole("button", { name: "保存归档策略" }))
  await screen.findByRole("dialog", { name: "操作失败" })
  expect(
    (screen.getByLabelText("热数据保留（天）") as HTMLInputElement).value
  ).toBe("180")
})
it("requires explicit one-batch confirmation and does not delete data", async () => {
  const user = userEvent.setup()
  render(<ArchiveSettings />)
  await screen.findByText("归档空闲")
  await user.click(screen.getByRole("button", { name: "归档一批" }))
  await screen.findByRole("dialog", { name: "执行一批归档" })
  expect(run).not.toHaveBeenCalled()
  await user.click(screen.getByRole("button", { name: "取消" }))
  expect(run).not.toHaveBeenCalled()
  await user.click(screen.getByRole("button", { name: "归档一批" }))
  await user.click(screen.getByRole("button", { name: "确认归档" }))
  await screen.findByRole("dialog", { name: "任务已提交" })
  expect(run).toHaveBeenCalledTimes(1)
  expect(preview).not.toHaveBeenCalled()
})
it("previews references without offering a delete operation", async () => {
  preview.mockResolvedValue([
    {
      logId: "log-one",
      partner: "P",
      workflow: "850",
      timestamp: 1700000000000,
      sqlReferenced: true,
      reason: "仍存在SQL引用，不可删除",
    },
  ])
  const user = userEvent.setup()
  render(<ArchiveSettings />)
  await screen.findByText("归档空闲")
  await user.click(screen.getByRole("button", { name: "清理预览" }))
  await screen.findByText("仍存在SQL引用，不可删除")
  expect(screen.queryByRole("button", { name: /删除/ })).toBeNull()
  expect(run).not.toHaveBeenCalled()
})
it("rejects invalid retention locally and disables run when another worker owns it", async () => {
  get.mockResolvedValue({ ...status, running: true })
  const user = userEvent.setup()
  render(<ArchiveSettings />)
  await screen.findByText("归档处理中")
  expect(
    (screen.getByRole("button", { name: "归档一批" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  fireEvent.change(screen.getByLabelText("清理预览保留期（天）"), {
    target: { value: "30" },
  })
  await user.click(screen.getByRole("button", { name: "保存归档策略" }))
  await screen.findByRole("dialog", { name: "输入有误" })
  expect(save).not.toHaveBeenCalled()
})
it("shows a load error in a dialog and allows retry", async () => {
  get.mockRejectedValue(new Error("数据库暂时不可用"))
  const user = userEvent.setup()
  render(<ArchiveSettings />)
  await screen.findByRole("dialog", { name: "归档设置加载失败" })
  await user.click(screen.getByRole("button", { name: "知道了" }))
  get.mockResolvedValue(status)
  await user.click(screen.getByRole("button", { name: "重新加载归档设置" }))
  await waitFor(() => expect(screen.getByText("归档空闲")).toBeTruthy())
})
