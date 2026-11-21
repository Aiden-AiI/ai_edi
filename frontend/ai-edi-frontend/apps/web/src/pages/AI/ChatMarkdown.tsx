import { Children, isValidElement, memo, useMemo, useState } from "react"
import ReactMarkdown from "react-markdown"
import remarkGfm from "remark-gfm"
import remarkBreaks from "remark-breaks"

export function safeChatUrl(url: string) {
  return /^(https?:|mailto:|#|\/(?!\/)|\.\.?\/)/i.test(url) ? url : ""
}
export function ChatCopy({
  text,
  label = "复制",
}: {
  text: string
  label?: string
}) {
  const [status, setStatus] = useState("")
  return (
    <span className="chat-copy">
      <button
        type="button"
        aria-label={label}
        onClick={async () => {
          try {
            await navigator.clipboard.writeText(text)
            setStatus("已复制")
          } catch {
            setStatus("请选中文字复制")
          }
        }}
      >
        {label}
      </button>
      <span role="status">{status}</span>
    </span>
  )
}
/**
 * User input is shown as typed: EDI segments such as `ISA*00*` or `N1*ST*` must not turn into emphasis.
 * Only fenced code blocks get monospace framing.
 */
export function UserText({ text }: { text: string }) {
  const parts = text.split(/^```[^\n]*\n([\s\S]*?)^```[ \t]*$/m)
  return (
    <div className="chat-user-text">
      {parts.map((part, i) =>
        i % 2 === 1 ? (
          <div key={i} className="chat-code">
            <div className="chat-code-header">
              <span>代码</span>
              <ChatCopy text={part.replace(/\n$/, "")} label="复制代码" />
            </div>
            <pre>{part.replace(/\n$/, "")}</pre>
          </div>
        ) : part.trim() ? (
          <p key={i}>{part.replace(/^\n+|\n+$/g, "")}</p>
        ) : null
      )}
    </div>
  )
}
const LOG_START = /^(\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z) · ([^·\n]+) · ([\s\S]*)$/
const LOG_BOUNDARY = /(?=^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?Z · )/m
const STACK_START = /(?:^|\n)(?:[\w.$]+(?:Exception|Error):|\tat )/m

type ChatPart =
  | { kind: "markdown"; text: string }
  | {
      kind: "log"
      time: string
      service: string
      prose: string
      json: string[]
      stack: string
      truncated: boolean
    }

export function arrangeEvidence(text: string): ChatPart[] {
  const parts: ChatPart[] = []
  for (const segment of splitFences(text)) {
    if (segment.fenced) {
      pushMarkdown(parts, segment.text)
      continue
    }
    for (const chunk of segment.text.split(LOG_BOUNDARY)) {
      const match = chunk.match(LOG_START)
      if (!match) {
        pushMarkdown(parts, chunk)
        continue
      }
      let body = match[3]
      const truncated = body.includes("[日志已截断]")
      body = body.replace(/\n?\[日志已截断\]\s*$/, "").trim()
      const stackAt = body.search(STACK_START)
      const stack = stackAt >= 0 ? body.slice(body.charAt(stackAt) === "\n" ? stackAt + 1 : stackAt).trim() : ""
      if (stackAt >= 0) body = body.slice(0, stackAt).trim()
      const extracted = pullJson(body)
      parts.push({
        kind: "log",
        time: match[1],
        service: match[2].trim(),
        prose: extracted.prose,
        json: extracted.json,
        stack,
        truncated,
      })
    }
  }
  return parts.filter((part) => part.kind === "log" || part.text.trim())
}

function pushMarkdown(parts: ChatPart[], text: string) {
  const previous = parts.at(-1)
  if (previous?.kind === "markdown") previous.text += text
  else parts.push({ kind: "markdown", text })
}

function splitFences(text: string) {
  const segments: { fenced: boolean; text: string }[] = []
  const pattern = /```[\s\S]*?```/g
  let cursor = 0
  for (const match of text.matchAll(pattern)) {
    const index = match.index ?? 0
    if (index > cursor) segments.push({ fenced: false, text: text.slice(cursor, index) })
    segments.push({ fenced: true, text: match[0] })
    cursor = index + match[0].length
  }
  if (cursor < text.length) segments.push({ fenced: false, text: text.slice(cursor) })
  return segments
}

function pullJson(source: string) {
  let prose = ""
  const json: string[] = []
  let index = 0
  while (index < source.length) {
    const start = source.slice(index).search(/[[{]/)
    if (start < 0) {
      prose += source.slice(index)
      break
    }
    const at = index + start
    const end = balancedEnd(source, at)
    const raw = end < 0 ? source.slice(at) : source.slice(at, end)
    if (raw.length < 24) {
      prose += source.slice(index, at + 1)
      index = at + 1
      continue
    }
    prose += source.slice(index, at)
    try {
      json.push(JSON.stringify(JSON.parse(raw), null, 2))
    } catch {
      json.push(raw.trim())
    }
    if (end < 0) break
    index = end
  }
  return { prose: prose.trim(), json }
}

function balancedEnd(source: string, start: number) {
  const stack: string[] = []
  let inString = false
  let escaped = false
  for (let index = start; index < source.length; index++) {
    const char = source[index]
    if (inString) {
      if (escaped) escaped = false
      else if (char === "\\") escaped = true
      else if (char === '"') inString = false
      continue
    }
    if (char === '"') inString = true
    else if (char === "{" || char === "[") stack.push(char === "{" ? "}" : "]")
    else if (char === "}" || char === "]") {
      if (stack.pop() !== char) return -1
      if (!stack.length) return index + 1
    }
  }
  return -1
}

function CodeFrame({ label, code }: { label: string; code: string }) {
  return (
    <div className="chat-code">
      <div className="chat-code-header">
        <span>{label}</span>
        <ChatCopy text={code} label="复制代码" />
      </div>
      <pre>
        <code>{code}</code>
      </pre>
    </div>
  )
}

function LogCard({ log }: { log: Extract<ChatPart, { kind: "log" }> }) {
  return (
    <article className="chat-log">
      <header>
        <time>{log.time.replace("T", " ").replace("Z", " UTC")}</time>
        <span>{log.service}</span>
      </header>
      {log.prose && <p>{log.prose}</p>}
      {log.json.map((code, index) => (
        <CodeFrame key={index} label="JSON" code={code} />
      ))}
      {log.stack && <CodeFrame label="异常" code={log.stack} />}
      {log.truncated && <p className="chat-log-note">日志已截断，完整内容请打开内部日志。</p>}
    </article>
  )
}

/** Raw HTML in model output is shown as literal text (react-markdown escapes it), never dropped or executed. */
export const ChatMarkdown = memo(function ChatMarkdown({ text, streaming = false }: { text: string; streaming?: boolean }) {
  const parts = useMemo(() => streaming ? [{ kind: "markdown" as const, text }] : arrangeEvidence(text), [streaming, text])
  return (
    <div className={"chat-markdown" + (streaming ? " is-streaming" : "")}>
      {parts.map((part, index) =>
        part.kind === "log" ? (
          <LogCard key={part.time + part.service + index} log={part} />
        ) : (
          <ReactMarkdown
            key={index}
        remarkPlugins={[remarkGfm, remarkBreaks]}
        urlTransform={safeChatUrl}
        components={{
          a: ({ href, children }) =>
            href ? (
              <a
                href={href}
                target={/^https?:/i.test(href) ? "_blank" : undefined}
                rel="noopener noreferrer"
              >
                {children}
              </a>
            ) : (
              <span>{children}</span>
            ),
          img: ({ src, alt }) =>
            src ? (
              <a href={src} target="_blank" rel="noopener noreferrer">
                图片：{alt || "打开图片"}
              </a>
            ) : (
              <span>{alt}</span>
            ),
          table: ({ children }) => (
            <div className="chat-table" tabIndex={0} aria-label="Markdown 表格">
              <table>{children}</table>
            </div>
          ),
          pre: ({ children }) => {
            const child = Children.toArray(children)[0]
            const props = isValidElement<{
              children?: string
              className?: string
            }>(child)
              ? child.props
              : undefined
            const code = String(props?.children || "").replace(/\n$/, "")
            return (
              <div className="chat-code">
                <div className="chat-code-header">
                  <span>
                    {props?.className?.replace("language-", "") || "代码"}
                  </span>
                  <ChatCopy text={code} label="复制代码" />
                </div>
                <pre>{children}</pre>
              </div>
            )
          },
        }}
      >
        {part.text}
      </ReactMarkdown>
        )
      )}
    </div>
  )
})
