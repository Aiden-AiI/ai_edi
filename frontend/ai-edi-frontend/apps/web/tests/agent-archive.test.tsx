import { beforeEach, expect, it, vi } from "vitest"
import { render, screen, waitFor } from "@testing-library/react"
import userEvent from "@testing-library/user-event"
import { AgentArchivePanel } from "../src/pages/AI/AgentArchivePanel"

const fetchMock = vi.fn()
let enabled = false
let archived = 0
beforeEach(() => {
  enabled = false
  archived = 0
  fetchMock.mockReset()
  vi.stubGlobal("fetch", fetchMock)
  fetchMock.mockImplementation(async (url: string, options?: RequestInit) => {
    let data: unknown
    if (url.endsWith("/archive/config"))
      data = { enabled, eventDays: 30, evidenceDays: 30, usageDays: 365 }
    else if (url.endsWith("/archive/stats"))
      data = [
        {
          kind: "AGENT_TASK_EVENT",
          activeRecords: 2 - archived,
          archivedRecords: archived,
          activeCharacters: 120,
          archivedCharacters: 60 * archived,
        },
        {
          kind: "AGENT_EVIDENCE",
          activeRecords: 0,
          archivedRecords: 0,
          activeCharacters: 0,
          archivedCharacters: 0,
        },
        {
          kind: "AI_MODEL_USAGE",
          activeRecords: 0,
          archivedRecords: 0,
          activeCharacters: 0,
          archivedCharacters: 0,
        },
      ]
    else if (url.includes("/archive/runs"))
      data = archived
        ? [
            {
              batchId: "batch-1",
              kind: "AGENT_TASK_EVENT",
              records: archived,
              archivedAt: Date.now(),
            },
          ]
        : []
    else if (url.includes("/archive/verify?")) {
      const cursor = new URL(url, "http://localhost").searchParams.get("cursor") || ""
      data = cursor
        ? { batchId: "batch-1", records: [{ id: "evt:third", status: "CORRUPT" }], nextCursor: "evt:third", hasMore: false }
        : { batchId: "batch-1", records: [{ id: "evt:first", status: "VERIFIED" }, { id: "evt:second", status: "LEGACY_UNVERIFIED" }], nextCursor: "evt:second", hasMore: true }
    }
    else if (url.includes("/archive?")) {
      const cursor =
        new URL(url, "http://localhost").searchParams.get("cursor") || ""
      const item = cursor ? "evt:second" : "evt:first"
      if (options?.method === "POST") archived++
      data = {
        dryRun: options?.method !== "POST",
        kind: "AGENT_TASK_EVENT",
        batchId: options?.method === "POST" ? "batch-1" : "",
        scanned: 1,
        eligible: 1,
        archived: options?.method === "POST" ? 1 : 0,
        protectedRecords: 0,
        eligibleIds: [item],
        nextCursor: item,
        hasMore: !cursor,
      }
    }
    return new Response(JSON.stringify({ code: "0000", data }), {
      headers: { "Content-Type": "application/json" },
    })
  })
})

it("shows counts and previews the next page without moving records while disabled", async () => {
  const user = userEvent.setup()
  render(<AgentArchivePanel />)
  expect(await screen.findByText(/归档未启用/)).toBeTruthy()
  expect(await screen.findByText("暂无归档批次。")).toBeTruthy()
  await user.click(screen.getByRole("button", { name: "预览首批" }))
  expect(await screen.findByText("evt:first")).toBeTruthy()
  await user.click(screen.getByRole("button", { name: "预览下一批" }))
  expect(await screen.findByText("evt:second")).toBeTruthy()
  await user.click(
    screen.getByRole("checkbox", { name: "我已核对本批候选记录" })
  )
  expect(
    (screen.getByRole("button", { name: "归档当前批次" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  expect(
    fetchMock.mock.calls.some(([, options]) => options?.method === "POST")
  ).toBe(false)
})

it("archives only after a fresh preview and explicit check, then refreshes audit counts", async () => {
  enabled = true
  const user = userEvent.setup()
  render(<AgentArchivePanel />)
  expect(await screen.findByText(/自动归档已启用/)).toBeTruthy()
  expect(screen.queryByRole("button", { name: "归档当前批次" })).toBeNull()
  await user.click(screen.getByRole("button", { name: "预览首批" }))
  expect(await screen.findByText("evt:first")).toBeTruthy()
  expect(
    (screen.getByRole("button", { name: "归档当前批次" }) as HTMLButtonElement)
      .disabled
  ).toBe(true)
  await user.click(
    screen.getByRole("checkbox", { name: "我已核对本批候选记录" })
  )
  await user.click(screen.getByRole("button", { name: "归档当前批次" }))
  await waitFor(() =>
    expect(
      fetchMock.mock.calls.some(([, options]) => options?.method === "POST")
    ).toBe(true)
  )
  expect(await screen.findByText("batch-1")).toBeTruthy()
  expect(screen.queryByRole("button", { name: "归档当前批次" })).toBeNull()
})

it("verifies a historical batch by bounded read-only pages", async () => {
  archived = 3
  const user = userEvent.setup()
  render(<AgentArchivePanel />)
  await user.click(await screen.findByRole("button", { name: "核验批次" }))
  expect(await screen.findByText("evt:second")).toBeTruthy()
  expect(screen.getAllByText("未核验旧记录").length).toBeGreaterThan(0)
  await user.click(screen.getByRole("button", { name: "核验下一页" }))
  expect(await screen.findByText("evt:third")).toBeTruthy()
  expect(screen.getAllByText("损坏").length).toBeGreaterThan(0)
  expect(fetchMock.mock.calls.some(([, options]) => options?.method === "POST")).toBe(false)
})
