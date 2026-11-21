import { useState } from "react"
/** Reset on filter changes; keep only the positions needed to navigate back to earlier pages. */
export function useCursorPages(scope: string) {
  const [history, setHistory] = useState({ scope, positions: [""] })
  const positions = history.scope === scope ? history.positions : [""]
  const page = positions.length
  return {
    page,
    cursor: positions[page - 1]!,
    reset: () => setHistory({ scope, positions: [""] }),
    move: (target: number, next?: string | null) => {
      if (target === 1) setHistory({ scope, positions: [""] })
      else if (target === page - 1)
        setHistory({ scope, positions: positions.slice(0, -1) })
      else if (target === page + 1 && next)
        setHistory({ scope, positions: [...positions, next] })
    },
  }
}
export function defaultArchiveDates() {
  const end = new Date(),
    start = new Date(end)
  start.setDate(start.getDate() - 30)
  const date = (v: Date) =>
    `${v.getFullYear()}-${String(v.getMonth() + 1).padStart(2, "0")}-${String(v.getDate()).padStart(2, "0")}`
  return { from: date(start), to: date(end) }
}
export function archiveDate(value?: number) {
  if (value === undefined || !Number.isFinite(value)) return ""
  const date = new Date(value)
  return `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, "0")}-${String(date.getDate()).padStart(2, "0")}`
}
export function archiveWindow(from: string, to: string) {
  return {
    ...(from ? { since: String(new Date(from + "T00:00:00").getTime()) } : {}),
    ...(to ? { until: String(new Date(to + "T23:59:59.999").getTime()) } : {}),
  }
}
