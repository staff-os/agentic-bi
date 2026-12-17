import { Button } from '@heroui/react'
import { ArrowLeft } from 'lucide-react'
import type { ReactNode } from 'react'

export interface PageHeaderProps {
  title: ReactNode
  subtitle?: ReactNode
  badges?: ReactNode
  backLabel?: string
  onBack?: () => void
  actions?: ReactNode
  className?: string
}

/** Consistent enterprise BI page header preserving the `.page-head` semantic hook. */
export function PageHeader({
  title,
  subtitle,
  badges,
  backLabel,
  onBack,
  actions,
  className = '',
}: PageHeaderProps) {
  return (
    <div
      className={`page-head mb-4 flex flex-wrap items-start justify-between gap-4 border-b border-separator pb-4 ${className}`.trim()}
    >
      <div className="min-w-0 flex-1">
        {onBack && backLabel && (
          <Button
            type="button"
            variant="ghost"
            size="sm"
            className="back mb-1.5 -ml-2 h-7 px-2 text-xs text-muted hover:text-foreground"
            onPress={onBack}
          >
            <ArrowLeft className="h-3.5 w-3.5" aria-hidden="true" />
            <span>{backLabel}</span>
          </Button>
        )}
        <div className="flex flex-wrap items-center gap-2.5">
          <h2 className="m-0 text-xl font-semibold tracking-tight text-foreground">{title}</h2>
          {badges}
        </div>
        {subtitle && <p className="mt-1.5 mb-0 text-sm text-muted">{subtitle}</p>}
      </div>
      {actions && (
        <div className="actions flex shrink-0 flex-wrap items-center gap-2">{actions}</div>
      )}
    </div>
  )
}
