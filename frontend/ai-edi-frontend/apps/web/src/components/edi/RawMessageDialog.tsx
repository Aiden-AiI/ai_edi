import { useMemo, useState, type ReactNode } from "react"
import { Button } from "@workspace/ui/components/button"
import {
  Dialog,
  DialogContent,
  DialogHeader,
  DialogTitle,
  DialogDescription,
} from "@workspace/ui/components/dialog"
import { Feedback, JsonViewer, Loading } from "@/components/common/Controls"
import { useAction, useRemote } from "@/hooks/useRemote"
import { downloadBlob } from "@/services/api"

export interface RawMessage {
  body: string | null
  base64: string | null
  sha256: string
  bytes: number
  headers?: Record<string, string[]>
  note?: string
  downloadUrl?: string | null
}

/** Display formatting only. Copying and downloading always use the saved original. */
export function formatMessage(body: string, format: string): string {
  if (body.length > 1024 * 1024) return body
  try {
    if (format === "JSON" || (format === "HTTP" && /^[\s]*[[{]/.test(body))) {
      JSON.parse(body) // Validate, but keep numeric lexemes (including large IDs) intact.
      const tokens =
        body.match(/"(?:[^"\\]|\\.)*"|[^\s"{}[\],:]+|[{}[\],:]/g) ?? []
      let depth = 0,
        output = ""
      const newline = () => "\n" + "  ".repeat(depth)
      tokens.forEach((token, index) => {
        if (token === "{" || token === "[") {
          output += token
          depth++
          if (tokens[index + 1] !== (token === "{" ? "}" : "]"))
            output += newline()
        } else if (token === "}" || token === "]") {
          depth--
          if (tokens[index - 1] !== (token === "}" ? "{" : "["))
            output += newline()
          output += token
        } else
          output +=
            token === "," ? "," + newline() : token === ":" ? ": " : token
      })
      return output
    }
    if (format === "XML") {
      if (/<!DOCTYPE/i.test(body)) return body
      const doc = new DOMParser().parseFromString(body, "application/xml")
      if (doc.querySelector("parsererror")) return body
      const serializer = new XMLSerializer()
      const indent = (node: Node, depth: number): void => {
        const children = Array.from(node.childNodes)
        // Preserve mixed content and CDATA without inserting significant whitespace.
        if (
          node.nodeType !== Node.ELEMENT_NODE ||
          !children.some((c) => c.nodeType === Node.ELEMENT_NODE) ||
          children.some(
            (c) =>
              c.nodeType !== Node.ELEMENT_NODE &&
              !(c.nodeType === Node.TEXT_NODE && !c.textContent?.trim())
          )
        )
          return
        children.forEach((child) => {
          if (child.nodeType !== Node.ELEMENT_NODE) node.removeChild(child)
          else {
            node.insertBefore(
              doc.createTextNode("\n" + "  ".repeat(depth + 1)),
              child
            )
            indent(child, depth + 1)
          }
        })
        node.appendChild(doc.createTextNode("\n" + "  ".repeat(depth)))
      }
      indent(doc.documentElement, 0)
      const declaration = body.match(/^\s*(<\?xml[^?]*\?>)/)?.[1]
      // Browser engines differ on retaining the XML declaration in document serialization.
      const serialized = serializer
        .serializeToString(doc)
        .replace(/^\s*<\?xml[^?]*\?>\s*/, "")
      return (declaration ? declaration + "\n" : "") + serialized
    }
    if (format === "X12") {
      const separator =
        body.startsWith("ISA") && body.length > 105
          ? body[105]
          : body.includes("~")
            ? "~"
            : body.includes("^")
              ? "^"
              : undefined
      if (separator)
        return (
          body
            .split(separator)
            .map((segment) => segment.trim())
            .filter(Boolean)
            .join(separator + "\n") + separator
        )
    }
  } catch {
    /* Invalid/non-JSON HTTP bodies remain readable as the original text. */
  }
  return body
}

export function RawMessageDialog({
  id,
  title,
  format,
  filename,
  load,
  onClose,
  trace,
}: {
  id: string
  title: string
  format: string
  filename: string
  load: () => Promise<RawMessage>
  onClose: () => void
  trace?: ReactNode
}) {
  const raw = useRemote(id, load)
  const action = useAction()
  const [view, setView] = useState<"formatted" | "original" | "trace">(
    "formatted"
  )
  const formatted = useMemo(
    () => formatMessage(raw.data?.body ?? "", format),
    [raw.data?.body, format]
  )
  return (
    <Dialog
      open
      onOpenChange={(open) => {
        if (!open) onClose()
      }}
    >
      <DialogContent
        showCloseButton={false}
        className="flex h-[min(85dvh,900px)] w-[calc(100vw-2rem)] max-w-none flex-col gap-0 overflow-hidden rounded-md p-0 sm:max-w-5xl"
      >
        <DialogHeader className="shrink-0 border-b px-4 py-3 pr-4">
          <div className="flex items-center justify-between gap-2">
            <DialogTitle>{title}</DialogTitle>
            <Button variant="ghost" size="sm" onClick={onClose}>
              关闭原文
            </Button>
          </div>
          <DialogDescription>
            {raw.data?.downloadUrl ? "界面显示原文预览，下载可获取完整文件。" : "自动格式化仅影响显示；复制与下载保留存档原文及原始文件字节。"}
          </DialogDescription>
        </DialogHeader>
        <div className="flex min-h-0 flex-1 flex-col gap-3 p-4">
          <Feedback error={raw.error || action.error} notice={action.notice} />
          {raw.error && (
            <Button variant="outline" onClick={raw.refresh}>
              重新加载原文
            </Button>
          )}
          {raw.loading && <Loading />}
          {raw.data && (
            <>
              <div className="flex shrink-0 flex-wrap gap-2">
                <Button
                  variant={view === "formatted" ? "secondary" : "ghost"}
                  size="sm"
                  aria-pressed={view === "formatted"}
                  onClick={() => setView("formatted")}
                >
                  格式化显示
                </Button>
                <Button
                  variant={view === "original" ? "secondary" : "ghost"}
                  size="sm"
                  aria-pressed={view === "original"}
                  onClick={() => setView("original")}
                >
                  原始文本
                </Button>
                {trace && (
                  <Button
                    variant={view === "trace" ? "secondary" : "ghost"}
                    size="sm"
                    aria-pressed={view === "trace"}
                    onClick={() => setView("trace")}
                  >
                    收发链路
                  </Button>
                )}
                <Button
                  variant="outline"
                  size="sm"
                  disabled={action.busy || raw.data.body === null}
                  onClick={() =>
                    void action.run(
                      () => navigator.clipboard.writeText(raw.data!.body!),
                      "已复制原文"
                    )
                  }
                >
                  {raw.data.downloadUrl ? "复制预览文本" : "复制原文"}
                </Button>
                <Button
                  variant="outline"
                  size="sm"
                  disabled={raw.data.base64 === null && !raw.data.downloadUrl}
                  onClick={() =>
                    void action.run(async () => {
                      if (raw.data!.downloadUrl) {
                        const fresh = await load()
                        const link = document.createElement("a")
                        link.href = fresh.downloadUrl || raw.data!.downloadUrl
                        link.click()
                        return
                      }
                      const bytes = Uint8Array.from(
                        atob(raw.data!.base64!),
                        (char) => char.charCodeAt(0)
                      )
                      downloadBlob(
                        new Blob([bytes], { type: "application/octet-stream" }),
                        filename
                      )
                    }, "已下载原消息文件")
                  }
                >
                  下载原消息文件
                </Button>
              </div>
              <p className="shrink-0 text-xs break-all text-muted-foreground">
                {raw.data.bytes} 字节 · SHA-256：{raw.data.sha256}
              </p>
              {raw.data.note && (
                <p className="shrink-0 text-xs text-muted-foreground">
                  {raw.data.note}
                </p>
              )}
              {raw.data.headers && Object.keys(raw.data.headers).length > 0 && (
                <details className="max-h-32 shrink-0 overflow-auto">
                  <summary>HTTP / MIME 协议头</summary>
                  <JsonViewer value={raw.data.headers} />
                </details>
              )}
              {(raw.data.body?.length ?? 0) > 1024 * 1024 && (
                <p className="shrink-0 text-xs text-muted-foreground">
                  大于1MiB的报文显示原始文本，可下载后查看。
                </p>
              )}
              {view === "trace" ? (
                <div className="min-h-0 flex-1 overflow-auto">{trace}</div>
              ) : (
                <pre
                  aria-label={view === "formatted" ? "格式化报文" : "原始报文"}
                  className="code-view !m-0 min-h-0 flex-1 overflow-auto"
                  style={{
                    maxHeight: "none",
                    whiteSpace: "pre",
                    overflowWrap: "normal",
                  }}
                >
                  {view === "formatted" ? formatted : raw.data.body}
                </pre>
              )}
            </>
          )}
        </div>
      </DialogContent>
    </Dialog>
  )
}
