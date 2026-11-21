import { afterEach, expect, it, vi } from "vitest"
import {
  act,
  cleanup,
  fireEvent,
  render,
  renderHook,
  screen,
} from "@testing-library/react"
import { useAction } from "../src/hooks/useRemote"
import { saveFeedback } from "../src/services/saveFeedback"
import { SaveFeedbackToast } from "../src/components/common/SaveFeedbackToast"
afterEach(() => {
  vi.useRealTimers()
  cleanup()
  while (saveFeedback.snapshot()) saveFeedback.dismiss()
})
it("keeps save feedback visible after the saving form unmounts", async () => {
  const hook = renderHook(() => useAction())
  await act(async () => {
    await hook.result.current.run(
      async () => {
        hook.unmount()
      },
      "HTTP节点配置已保存",
      { toast: true }
    )
  })
  render(<SaveFeedbackToast />)
  expect(screen.getByText("保存成功")).toBeTruthy()
  expect(screen.getByText("HTTP节点配置已保存")).toBeTruthy()
  fireEvent.click(screen.getByRole("button", { name: "关闭保存提示" }))
  expect(saveFeedback.snapshot()).toBeNull()
})
it("shows the returned save error in a toast", async () => {
  const hook = renderHook(() => useAction())
  await act(async () => {
    await hook.result.current.run(
      async () => {
        throw new Error("接口地址格式错误")
      },
      "配置已保存",
      { toast: true }
    )
  })
  render(<SaveFeedbackToast />)
  expect(screen.getByText("保存失败")).toBeTruthy()
  expect(screen.getByText("接口地址格式错误")).toBeTruthy()
  hook.unmount()
})
it("does not open a save toast for ordinary actions", async () => {
  const hook = renderHook(() => useAction())
  await act(async () => {
    await hook.result.current.run(async () => {}, "预览完成")
  })
  expect(saveFeedback.snapshot()).toBeNull()
  hook.unmount()
})

it("automatically dismisses success without confirmation and pauses on hover", async () => {
  vi.useFakeTimers()
  render(<SaveFeedbackToast />)
  act(() => saveFeedback.show("REST 节点配置已保存"))
  expect(screen.queryByText("知道了")).toBeNull()
  const toast = screen.getByRole("status").parentElement!
  fireEvent.mouseEnter(toast)
  await act(async () => {
    await vi.advanceTimersByTimeAsync(5000)
  })
  expect(screen.getByText("保存成功")).toBeTruthy()
  fireEvent.mouseLeave(toast)
  await act(async () => {
    await vi.advanceTimersByTimeAsync(4000)
  })
  expect(screen.queryByRole("status")).toBeNull()
})
