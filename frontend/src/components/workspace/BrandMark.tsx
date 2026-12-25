import { BarChart3 } from 'lucide-react'

/** The product mark, on the sign-in page and at the top of the side bar. */
export function BrandMark({ size = 'sm' }: { size?: 'sm' | 'lg' }) {
  const box = size === 'lg' ? 'h-11 w-11 rounded-xl' : 'h-7 w-7 rounded-lg'
  const icon = size === 'lg' ? 'h-5 w-5' : 'h-4 w-4'
  return (
    <span
      aria-hidden="true"
      className={`inline-flex ${box} shrink-0 items-center justify-center bg-accent text-accent-foreground`}
    >
      <BarChart3 className={icon} />
    </span>
  )
}
