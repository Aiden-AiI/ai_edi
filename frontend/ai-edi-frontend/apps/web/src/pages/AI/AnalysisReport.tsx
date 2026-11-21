import { Fragment, type ReactNode } from "react"

// Render a small, safe Markdown subset without HTML or remote image/link loading.
function inline(text: string) {
  return text.split(/(\*\*[^*]+\*\*|`[^`]+`)/g).map((part, i) =>
    part.startsWith("**") && part.endsWith("**") ? (
      <strong key={i}>{part.slice(2, -2)}</strong>
    ) : part.startsWith("`") && part.endsWith("`") ? (
      <code key={i} className="rounded bg-muted px-1 text-xs">
        {part.slice(1, -1)}
      </code>
    ) : (
      <Fragment key={i}>{part}</Fragment>
    )
  )
}
function cells(line: string) {
  return line
    .trim()
    .replace(/^\||\|$/g, "")
    .split("|")
    .map((cell) => cell.trim())
}
export function AnalysisReport({ text }: { text: string }) {
  const lines = text.split("\n"),
    blocks: ReactNode[] = []
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i]?.trim() || ""
    if (!line || /^[-*_]{3,}$/.test(line)) continue
    if (
      line.startsWith("|") &&
      /^\|?[\s:|-]+\|?$/.test(lines[i + 1]?.trim() || "")
    ) {
      const headers = cells(line),
        rows: string[][] = []
      i += 2
      while (i < lines.length && lines[i]?.trim().startsWith("|")) {
        rows.push(cells(lines[i] || ""))
        i++
      }
      i--
      blocks.push(
        <div key={i} className="max-w-full overflow-auto">
          <table className="ai-evidence-table text-xs">
            <thead>
              <tr>
                {headers.map((cell, j) => (
                  <th key={j}>{inline(cell)}</th>
                ))}
              </tr>
            </thead>
            <tbody>
              {rows.map((row, j) => (
                <tr key={j}>
                  {headers.map((_, k) => (
                    <td key={k}>{inline(row[k] || "")}</td>
                  ))}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )
    } else if (/^#{1,6}\s/.test(line)) {
      blocks.push(
        <h4 key={i} className="pt-2 font-semibold">
          {inline(line.replace(/^#{1,6}\s+/, ""))}
        </h4>
      )
    } else if (/^[-*]\s/.test(line)) {
      const items: string[] = []
      while (i < lines.length && /^[-*]\s/.test(lines[i]?.trim() || "")) {
        items.push((lines[i] || "").trim().replace(/^[-*]\s+/, ""))
        i++
      }
      i--
      blocks.push(
        <ul key={i} className="list-disc space-y-2 pl-4">
          {items.map((item, j) => (
            <li key={j}>{inline(item)}</li>
          ))}
        </ul>
      )
    } else blocks.push(<p key={i}>{inline(line)}</p>)
  }
  return (
    <div className="min-w-0 space-y-3 text-sm leading-6 break-words">
      {blocks}
    </div>
  )
}
