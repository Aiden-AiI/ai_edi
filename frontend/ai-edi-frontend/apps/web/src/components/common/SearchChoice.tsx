import { useEffect, useId, useRef, useState } from "react"
import { Input } from "@workspace/ui/components/input"
export function SearchChoice({
  label,
  name,
  value,
  options,
  onChange,
  required = false,
}: {
  label?: string
  name?: string
  value?: string
  options: (string | [string, string])[]
  onChange?: (s: string) => void
  required?: boolean
}) {
  const id = useId(),
    root = useRef<HTMLDivElement>(null),
    input = useRef<HTMLInputElement>(null)
  const [open, setOpen] = useState(false),
    [query, setQuery] = useState(""),
    [active, setActive] = useState(0)
  const items = options.map((o) => (Array.isArray(o) ? o : [o, o]))
  const filtered = items.filter(([v, t]) =>
    (v + " " + t).toLocaleLowerCase().includes(query.trim().toLocaleLowerCase())
  )
  const selected = items.find(([v]) => v === value)
  useEffect(() => {
    if (!open) return
    input.current?.focus()
    const close = (e: PointerEvent) => {
      if (!root.current?.contains(e.target as Node)) setOpen(false)
    }
    document.addEventListener("pointerdown", close)
    return () => document.removeEventListener("pointerdown", close)
  }, [open])
  function pick(v: string) {
    onChange?.(v)
    setOpen(false)
    root.current
      ?.querySelector<HTMLButtonElement>("button[role=combobox]")
      ?.focus()
  }
  return (
    <div className="field relative min-w-[240px]" ref={root}>
      {label && <label htmlFor={id}>{label}</label>}
      {name && <input type="hidden" name={name} value={value || ""} />}
      <button
        id={id}
        type="button"
        role="combobox"
        aria-expanded={open}
        aria-controls={id + "-list"}
        aria-haspopup="listbox"
        aria-required={required}
        className="flex h-9 w-full items-center justify-between rounded-md border bg-background px-3 text-left text-sm"
        onClick={() => {
          setQuery("")
          setActive(0)
          setOpen(!open)
        }}
        onKeyDown={(e) => {
          if (e.key === "ArrowDown") {
            e.preventDefault()
            setOpen(true)
          }
        }}
      >
        <span className="truncate">{selected?.[1] || "请选择交易伙伴"}</span>
        <span aria-hidden="true">⌄</span>
      </button>
      {open && (
        <div className="absolute top-full left-0 z-50 mt-1 w-full min-w-[280px] rounded-md border bg-background p-2 shadow-md">
          <div className="field inline-filter">
            <label htmlFor={id + "-search"}>搜索</label>
            <Input
              id={id + "-search"}
              ref={input}
              aria-label="搜索交易伙伴名称或编码"
              placeholder="搜索名称或编码…"
              value={query}
              onChange={(e) => {
                setQuery(e.target.value)
                setActive(0)
              }}
              onKeyDown={(e) => {
                if (e.key === "Escape") {
                  setOpen(false)
                  root.current
                    ?.querySelector<HTMLButtonElement>("button[role=combobox]")
                    ?.focus()
                }
                if (e.key === "ArrowDown" || e.key === "ArrowUp") {
                  e.preventDefault()
                  setActive(
                    Math.max(
                      0,
                      Math.min(
                        filtered.length - 1,
                        active + (e.key === "ArrowDown" ? 1 : -1)
                      )
                    )
                  )
                }
                if (e.key === "Enter" && filtered[active]) {
                  e.preventDefault()
                  pick(filtered[active][0])
                }
              }}
              aria-controls={id + "-list"}
              aria-activedescendant={
                filtered[active] ? id + "-option-" + active : undefined
              }
            />
          </div>
          <div
            id={id + "-list"}
            role="listbox"
            aria-label={label || "交易伙伴"}
            className="mt-2 max-h-64 overflow-y-auto"
          >
            {filtered.map(([v, t], i) => (
              <button
                id={id + "-option-" + i}
                key={v}
                type="button"
                role="option"
                aria-selected={v === value}
                className={
                  "block w-full rounded px-2 py-2 text-left text-sm " +
                  (i === active ? "bg-muted" : "hover:bg-muted")
                }
                onClick={() => pick(v)}
              >
                {t}
                {v === value ? " ✓" : ""}
              </button>
            ))}
            {!filtered.length && (
              <p className="p-3 text-sm text-muted-foreground">
                没有匹配的交易伙伴
              </p>
            )}
          </div>
          <p className="px-2 pt-2 text-xs text-muted-foreground">
            匹配 {filtered.length} 项 / 共 {items.length} 项
          </p>
        </div>
      )}
    </div>
  )
}
