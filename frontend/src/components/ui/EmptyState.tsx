import type { ReactNode } from 'react'

export interface EmptyStateProps {
  icon?: ReactNode
  title: string
  description?: string
  action?: ReactNode
  className?: string
}

/** Clean HeroUI-inspired empty state surface for lists, tables, and workspaces. */
export function EmptyState({ icon, title, description, action, className = '' }: EmptyStateProps) {
  return (
    <div
      className={`empty flex flex-col items-center justify-center rounded-2xl border border-dashed border-border bg-surface/60 px-6 py-12 text-center ${className}`.trim()}
    >
      {icon && (
        <div className="mb-3 flex h-11 w-11 items-center justify-center rounded-xl bg-surface-secondary text-muted">
          {icon}
        </div>
      )}
      <p className="m-0 text-sm font-medium text-foreground">{title}</p>
      {description && (
        <p className="mt-1.5 mb-0 max-w-md text-xs leading-relaxed text-muted">{description}</p>
      )}
      {action && <div className="mt-4">{action}</div>}
    </div>
  )
}
