import { ChevronDown } from 'lucide-react'
import type { SelectHTMLAttributes } from 'react'

export interface BiSelectProps extends Omit<SelectHTMLAttributes<HTMLSelectElement>, 'size'> {
  size?: 'sm' | 'md'
  wrapperClassName?: string
}

/**
 * HeroUI-styled native `<select>` that preserves native keyboard/accessibility behavior and
 * Playwright `.selectOption()` compatibility across all BI forms and filter bars.
 */
export function BiSelect({
  size = 'md',
  className = '',
  wrapperClassName = '',
  children,
  ...rest
}: BiSelectProps) {
  const sizeClass = size === 'sm' ? 'bi-select-sm' : ''
  return (
    <span className={`bi-select-wrap ${wrapperClassName}`.trim()}>
      <select className={`bi-select ${sizeClass} ${className}`.trim()} {...rest}>
        {children}
      </select>
      <ChevronDown aria-hidden="true" className="bi-select-icon" />
    </span>
  )
}
