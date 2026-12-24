import { Chip, type ChipRootProps } from '@heroui/react'
import type { ReactNode } from 'react'

export interface StatusChipProps {
  color?: ChipRootProps['color']
  variant?: ChipRootProps['variant']
  className?: string
  children: ReactNode
}

/** Semantic HeroUI Chip carrying the `.badge` hook for consistent typography and E2E selectors. */
export function StatusChip({
  color = 'default',
  variant = 'soft',
  className = '',
  children,
}: StatusChipProps) {
  return (
    <Chip
      size="sm"
      color={color}
      variant={variant}
      className={`badge font-medium ${className}`.trim()}
    >
      {children}
    </Chip>
  )
}
