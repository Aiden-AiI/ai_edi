import { useEffect, useMemo, useRef, useState } from "react"
import { partnersApi } from "@/services/edi"
import { preloadPage } from "@/services/pageModules"
import type { Partner } from "@/types/edi"
import { subNavigation } from "./navigation"

export interface CommandEntry {
  id: string
  group: string
  label: string
  subtitle?: string
  keywords: string
  href?: string
  route?: string
  run?: () => void
}

function navigateToHash(href: string) {
  window.location.hash = href.replace(/^#/, "")
}

export function CommandPalette({
  open,
  onClose,
  visibleNavigation,
  resolvedTheme,
  onToggleTheme,
}: {
  open: boolean
  onClose: () => void
  visibleNavigation: [string, string, string][]
  resolvedTheme: "light" | "dark"
  onToggleTheme: () => void
}) {
  const [query, setQuery] = useState("")
  const [activeIndex, setActiveIndex] = useState(0)
  const [partners, setPartners] = useState<Partner[]>([])
  const loadedPartnersRef = useRef(false)
  const loadingPartnersRef = useRef(false)
  const inputRef = useRef<HTMLInputElement>(null)
  const listRef = useRef<HTMLDivElement>(null)

  useEffect(() => {
    if (!open) return
    const timer = requestAnimationFrame(() => inputRef.current?.focus())
    if (!loadedPartnersRef.current && !loadingPartnersRef.current) {
      loadingPartnersRef.current = true
      partnersApi
        .list()
        .then((list) => {
          if (Array.isArray(list)) {
            loadedPartnersRef.current = true
            setPartners(list)
          }
        })
        .catch(() => {
          // 离线或单测未 mock 伙伴列表时静默跳过，下次打开允许重试
        })
        .finally(() => {
          loadingPartnersRef.current = false
        })
    }
    return () => cancelAnimationFrame(timer)
  }, [open])

  const entries = useMemo<CommandEntry[]>(() => {
    const items: CommandEntry[] = []

    for (const [route, name, group] of visibleNavigation) {
      items.push({
        id: `nav:${route}`,
        group: "模块导航",
        label: name,
        subtitle: group,
        keywords: `${name} ${route} ${group}`,
        href: `#/${route}`,
        route,
      })
      const subs = subNavigation[route]
      if (subs) {
        for (const [subId, subLabel] of subs) {
          items.push({
            id: `sub:${route}:${subId}`,
            group: "模块导航",
            label: `${name} · ${subLabel}`,
            subtitle: group,
            keywords: `${name} ${subLabel} ${route} ${subId}`,
            href: `#/${route}?tab=${subId}`,
            route,
          })
        }
      }
    }

    items.push(
      {
        id: "act:work-items",
        group: "快捷操作",
        label: "查看我的待办",
        subtitle: "工作台 · 统一队列与 7 层证据轨迹",
        keywords: "待办 work items queue 核对 证据",
        href: "#/work-items",
        route: "work-items",
      },
      {
        id: "act:custom-reconcile",
        group: "快捷操作",
        label: "打开自定义业务对账",
        subtitle: "工作台 · 方案版本、离线试算与差异核销",
        keywords: "对账 业务对账 custom reconcile diff 差异",
        href: "#/custom-reconcile",
        route: "custom-reconcile",
      },
      {
        id: "act:exceptions",
        group: "快捷操作",
        label: "排查待处理异常单",
        subtitle: "异常中心 · 确定性处置手册",
        keywords: "异常 报错 重放 playbook exceptions error",
        href: "#/exceptions",
        route: "exceptions",
      },
      {
        id: "act:messages",
        group: "快捷操作",
        label: "检索 AS2 报文与 X12 字典视图",
        subtitle: "报文记录 · DB 索引分页",
        keywords: "报文 x12 as2 mdn 997 readable messages",
        href: "#/messages",
        route: "messages",
      },
      {
        id: "act:theme",
        group: "快捷操作",
        label:
          resolvedTheme === "dark"
            ? "切换为浅色控制面主题"
            : "切换为深色控制面主题",
        subtitle: `当前：${resolvedTheme === "dark" ? "深色模式" : "浅色模式"}`,
        keywords: "主题 深色 浅色 dark light theme appearance",
        run: () => onToggleTheme(),
      }
    )

    for (const p of partners.slice(0, 20)) {
      items.push({
        id: `partner:${p.partnerCode}`,
        group: "交易伙伴",
        label: p.partnerName || p.partnerCode,
        subtitle: `${p.partnerCode} · ${p.status === "ENABLED" ? "已启用" : "已停用"}`,
        keywords: `${p.partnerCode} ${p.partnerName} ${p.as2Id || ""} partner 伙伴`,
        href: `#/partners?partner=${encodeURIComponent(p.partnerCode)}`,
        route: "partners",
      })
    }

    return items
  }, [visibleNavigation, partners, resolvedTheme, onToggleTheme])

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return entries.slice(0, 14)
    return entries
      .filter((item) => item.keywords.toLowerCase().includes(q))
      .slice(0, 16)
  }, [entries, query])

  const safeIndex =
    filtered.length === 0 ? 0 : Math.min(activeIndex, filtered.length - 1)

  useEffect(() => {
    if (!open) return
    const activeEl = listRef.current?.querySelector<HTMLElement>(
      `[data-cmd-index="${safeIndex}"]`
    )
    activeEl?.scrollIntoView?.({ block: "nearest" })
  }, [open, safeIndex])

  const closePalette = () => {
    setQuery("")
    setActiveIndex(0)
    onClose()
  }

  const execute = (item: CommandEntry) => {
    if (item.route) preloadPage(item.route)
    if (item.run) {
      item.run()
    } else if (item.href) {
      navigateToHash(item.href)
    }
    closePalette()
  }

  if (!open) return null

  return (
    <div
      className="cmd-backdrop"
      role="presentation"
      onClick={(e) => {
        if (e.target === e.currentTarget) {
          closePalette()
        }
      }}
    >
      <div
        className="cmd-dialog"
        role="dialog"
        aria-modal="true"
        aria-label="全局快捷命令"
        onKeyDown={(e) => {
          if (e.key === "Escape") {
            e.preventDefault()
            e.stopPropagation()
            closePalette()
          } else if (e.key === "ArrowDown") {
            e.preventDefault()
            if (filtered.length > 0) {
              setActiveIndex((i) => (i + 1) % filtered.length)
            }
          } else if (e.key === "ArrowUp") {
            e.preventDefault()
            if (filtered.length > 0) {
              setActiveIndex(
                (i) => (i - 1 + filtered.length) % filtered.length
              )
            }
          } else if (e.key === "Enter" && filtered[safeIndex]) {
            e.preventDefault()
            execute(filtered[safeIndex])
          }
        }}
      >
        <div className="cmd-input-row">
          <svg
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            strokeWidth="1.8"
            strokeLinecap="round"
            strokeLinejoin="round"
            aria-hidden="true"
          >
            <circle cx="11" cy="11" r="7" />
            <path d="m20 20-3.5-3.5" />
          </svg>
          <input
            ref={inputRef}
            className="cmd-input"
            type="search"
            value={query}
            onChange={(e) => {
              setQuery(e.target.value)
              setActiveIndex(0)
            }}
            placeholder="搜索功能模块、交易伙伴编码或快捷操作…"
            aria-label="搜索命令或页面"
            aria-controls="cmd-listbox"
          />
          <span className="cmd-esc">ESC</span>
        </div>

        <div
          id="cmd-listbox"
          ref={listRef}
          className="cmd-list"
          role="listbox"
          aria-label="快捷命令结果"
        >
          {filtered.length === 0 ? (
            <div className="cmd-empty">
              未找到与「{query.trim()}」匹配的模块或交易伙伴
            </div>
          ) : (
            filtered.map((item, idx) => {
              const showGroup =
                idx === 0 || filtered[idx - 1]!.group !== item.group
              return (
                <div key={item.id}>
                  {showGroup && (
                    <div className="cmd-group-label">{item.group}</div>
                  )}
                  <button
                    type="button"
                    role="option"
                    data-cmd-index={idx}
                    aria-selected={idx === safeIndex}
                    className={
                      "cmd-item" + (idx === safeIndex ? " selected" : "")
                    }
                    onMouseEnter={() => setActiveIndex(idx)}
                    onClick={() => execute(item)}
                  >
                    <span>{item.label}</span>
                    {item.subtitle && (
                      <span className="cmd-item-sub">{item.subtitle}</span>
                    )}
                  </button>
                </div>
              )
            })
          )}
        </div>

        <div className="cmd-footer">
          <span>↑↓ 选择 · Enter 跳转 · Esc 关闭</span>
          <span>⌘K / Ctrl+K</span>
        </div>
      </div>
    </div>
  )
}
