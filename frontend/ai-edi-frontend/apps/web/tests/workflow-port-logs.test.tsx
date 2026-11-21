import { beforeEach, expect, it, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { WorkflowPortLogs } from "../src/pages/Workflow/WorkflowPortLogs"
import { WorkflowNodeConfigurationDialog } from "../src/pages/Workflow/WorkflowNodeConfiguration"
const { list, raw } = vi.hoisted(() => ({ list: vi.fn(), raw: vi.fn() }))
vi.mock("../src/services/portLogs", () => ({ portLogsApi: { list, cursor:list, raw } }))
vi.mock("../src/pages/Partners/As2Panel", () => ({
  As2Panel: () => <p>共享AS2配置</p>,
}))
vi.mock("../src/components/edi/As2TracePanel", () => ({
  As2TracePanel: () => <p>真实MDN与997日志</p>,
}))
const entry = {
  id: "abc",
  partner: "P",
  workflow: "856",
  nodeId: "as2-custom",
  port: "AS2",
  side: "OUTPUT",
  executionId: "event",
  reference: "PO1",
  format: "X12",
  status: "MDN_VERIFIED",
  timestamp: 1791300000000,
  revision: 3,
  origin: "LIVE",
  detail: "实际发送原文",
  bytes: 11,
  sha256: "hash",
  rawAvailable: true,
}
beforeEach(() => {
  vi.clearAllMocks()
  list.mockResolvedValue({
    items: [entry],
    hasMore: false,
    nextCursor: null,
    importing: false,
    importError: "",
  })
  raw.mockResolvedValue({ entry, body: "ST*856*1~", base64: btoa("ST*856*1~") })
})
it("scopes workflow node input/output, lazily reads raw and links transport receipts", async () => {
  const user = userEvent.setup()
  render(
    <WorkflowNodeConfigurationDialog
      code="P"
      workflow="856"
      node="AS2"
      nodeId="as2-custom"
      onClose={() => {}}
      onSaved={() => {}}
    />
  )
  await screen.findByText("共享AS2配置")
  expect(list).not.toHaveBeenCalled()
  await user.click(screen.getByRole("tab", { name: "输出", exact: true }))
  await screen.findByText("实际发送原文")
  expect(list).toHaveBeenCalledWith(
    "P",
    "856",
    "as2-custom",
    "OUTPUT",
    "",
    20,
    "",
    expect.any(String),
    expect.any(String),
    "ACTIVE"
  )
  expect(raw).not.toHaveBeenCalled()
  await user.click(screen.getByRole("button", { name: "查看原文" }))
  await screen.findByText("ST*856*1~")
  expect(
    screen.getByRole("dialog", { name: "AS2输出 · X12 原文" })
  ).toBeTruthy()
  await user.click(screen.getByRole("button", { name: "收发链路" }))
  await screen.findByText("真实MDN与997日志")
  await user.click(screen.getByRole("button", { name: "关闭原文" }))
  expect(
    screen.queryByRole("dialog", { name: "AS2输出 · X12 原文" })
  ).toBeNull()
  expect(
    screen.getByRole("dialog", { name: "856工作流 · AS2端口" })
  ).toBeTruthy()
  expect(raw).toHaveBeenCalledWith("P", "856", "as2-custom", "abc")
})
it("shows import state and unavailable historical output without fake body", async () => {
  list.mockResolvedValue({
    items: [
      {
        ...entry,
        rawAvailable: false,
        status: "NOT_ARCHIVED",
        origin: "ARCHIVE",
        detail: "历史输出未保存",
      },
    ],
    hasMore: false,
    nextCursor: null,
    importing: true,
    importError: "",
  })
  render(
    <WorkflowPortLogs
      partner="P"
      workflow="856"
      node="MAP"
      port="MAP"
      side="OUTPUT"
    />
  )
  await screen.findByText("历史输出未保存")
  expect(
    (screen.getByRole("button", { name: "原文未保存" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  expect(screen.getByText(/正在索引已有历史存档/)).toBeTruthy()
  expect(raw).not.toHaveBeenCalled()
})
it("searches identifier prefixes within the selected node and allows repeating the query", async () => {
  const user = userEvent.setup()
  render(
    <WorkflowPortLogs
      partner="P"
      workflow="856"
      node="map-custom"
      port="MAP"
      side="OUTPUT"
    />
  )
  await screen.findByText("实际发送原文")
  await user.type(screen.getByRole("searchbox"), "923599040_%")
  await user.click(screen.getByRole("button", { name: "查询" }))
  await screen.findByText("实际发送原文")
  expect(list).toHaveBeenLastCalledWith(
    "P",
    "856",
    "map-custom",
    "OUTPUT",
    "923599040_%",
    20,
    "",
    expect.any(String),
    expect.any(String),
    "ACTIVE"
  )
  const before = list.mock.calls.length
  await user.click(screen.getByRole("button", { name: "查询" }))
  await screen.findByText("实际发送原文")
  expect(list.mock.calls.length).toBe(before + 1)
  expect(raw).not.toHaveBeenCalled()
})

it("uses cursor navigation without a total and resets position when filters change", async () => {
  list.mockImplementation((_partner, _workflow, _node, _side, _search, _size, cursor) =>
    Promise.resolve({
      items: [{ ...entry, detail: cursor ? "第二页记录" : "第一页记录" }],
      hasMore: !cursor,
      nextCursor: cursor ? null : "position-one",
      importing: false,
      importError: "",
    })
  )
  const user = userEvent.setup()
  render(<WorkflowPortLogs partner="P" workflow="856" node="MAP" port="MAP" side="OUTPUT" />)
  await screen.findByText("第一页记录")
  expect(screen.getByText("本页 1 条")).toBeTruthy()
  await user.click(screen.getByRole("button", { name: "下一页" }))
  await screen.findByText("第二页记录")
  expect(screen.getByText("第 2 页")).toBeTruthy()
  expect(list.mock.calls.at(-1)?.[6]).toBe("position-one")
  expect((screen.getByRole("button", { name: "下一页" }) as HTMLButtonElement).disabled).toBe(true)
  await user.click(screen.getByRole("button", { name: "上一页" }))
  await screen.findByText("第一页记录")
  await user.click(screen.getByRole("button", { name: "下一页" }))
  await screen.findByText("第二页记录")
  await user.type(screen.getByRole("searchbox"), "PO")
  await user.click(screen.getByRole("button", { name: "查询" }))
  await screen.findByText("第一页记录")
  expect(screen.getByText("第 1 页")).toBeTruthy()
  expect(list.mock.calls.at(-1)?.[4]).toBe("PO")
  expect(list.mock.calls.at(-1)?.[6]).toBe("")
  expect(raw).not.toHaveBeenCalled()
})

it("queries history separately and discovers its date window without reading originals", async () => {
  list.mockResolvedValue({
    items: [entry], hasMore: false, nextCursor: null, importing: false, importError: "",
    since: new Date("2026-06-01T00:00:00").getTime(), until: new Date("2026-06-30T23:59:59.999").getTime(),
  })
  const user = userEvent.setup()
  render(<WorkflowPortLogs partner="P" workflow="856" node="MAP" port="MAP" side="OUTPUT" />)
  await screen.findByText("实际发送原文")
  await user.tab()
  expect(document.activeElement).toBe(screen.getByRole("combobox", { name: "记录范围" }))
  await user.keyboard("{ArrowDown}")
  await screen.findByRole("option", { name: "历史归档" })
  await user.keyboard("{End}")
  await user.keyboard("{Enter}")
  await waitFor(() => expect(list.mock.calls.at(-1)?.[9]).toBe("HISTORY"))
  expect(list.mock.calls.at(-1)?.[6]).toBe("")
  expect(list.mock.calls.at(-1)?.[7]).toBeUndefined()
  expect(list.mock.calls.at(-1)?.[8]).toBeUndefined()
  expect((screen.getByLabelText("开始日期") as HTMLInputElement).value).toBe("2026-06-01")
  expect(raw).not.toHaveBeenCalled()
})
