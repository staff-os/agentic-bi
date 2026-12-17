import type { ReactNode } from 'react'

export interface PageShellProps {
  as?: 'main' | 'section'
  className?: string
  ariaLabel?: string
  children: ReactNode
}

/**
 * Single canonical page container for every non-chat workspace view.
 * Guarantees pixel-identical width (`w-full max-w-[1360px]`), horizontal alignment,
 * and padding across personal and enterprise pages — preventing flex-column shrink-to-fit
 * drift or per-page max-width inconsistencies.
 */
export function PageShell({ as = 'main', className = '', ariaLabel, children }: PageShellProps) {
  const Tag = as
  return (
    <Tag
      aria-label={ariaLabel}
      className={`bi-page-shell mx-auto w-full max-w-[1360px] min-w-0 px-6 py-6 ${className}`.trim()}
    >
      {children}
    </Tag>
  )
}
