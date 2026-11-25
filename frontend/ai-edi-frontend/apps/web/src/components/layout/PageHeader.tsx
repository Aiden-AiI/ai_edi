import type { ReactNode } from "react"

/** 统一的控制面页面页眉：确保全站 16 个模块具有一致的视觉层级、语义 h1 与操作栏对齐。 */
export function PageHeader({
  eyebrow,
  title,
  description,
  badge,
  actions,
}: {
  eyebrow?: string
  title: string
  description?: string
  badge?: ReactNode
  actions?: ReactNode
}) {
  return (
    <header className="cp-page-header">
      <div className="cp-page-header-copy">
        {eyebrow && <span className="cp-page-eyebrow">{eyebrow}</span>}
        <div className="cp-page-title-row">
          <h1>{title}</h1>
          {badge}
        </div>
        {description && <p className="cp-page-desc">{description}</p>}
      </div>
      {actions && <div className="cp-page-actions">{actions}</div>}
    </header>
  )
}
