import { Button } from '@heroui/react'
import { X } from 'lucide-react'
import { useEffect, useId, useRef, type ReactNode } from 'react'

export interface BiDialogProps {
  title: string
  subtitle?: string
  ariaLabel?: string
  role?: 'alertdialog'
  compact?: boolean
  busy?: boolean
  wide?: boolean
  fullscreen?: boolean
  footer?: ReactNode
  onClose: () => void
  children: ReactNode
}

/**
 * HeroUI-styled native `<dialog>` wrapper. Centered in the viewport with backdrop blur,
 * Escape/close-button support, scrollable body, optional sticky footer, and full Playwright
 * `getByRole('dialog', { name })` compatibility.
 */
export function BiDialog({
  title,
  subtitle,
  ariaLabel,
  role,
  compact = false,
  busy = false,
  wide = false,
  fullscreen = false,
  footer,
  onClose,
  children,
}: BiDialogProps) {
  const ref = useRef<HTMLDialogElement>(null)
  const bodyId = useId()

  useEffect(() => {
    const dialog = ref.current
    if (dialog && !dialog.open) dialog.showModal()
  }, [])

  return (
    <dialog
      ref={ref}
      role={role}
      className={`bi-dialog publish-dialog ${fullscreen ? 'bi-fullscreen' : ''} ${wide ? 'bi-dialog-wide wide' : ''} ${compact ? 'w-[26rem]' : ''}`.trim()}
      aria-label={ariaLabel ?? title}
      aria-describedby={compact ? bodyId : undefined}
      onCancel={(event) => {
        if (busy) event.preventDefault()
      }}
      onClose={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
    >
      <div
        className={`flex min-h-0 flex-1 flex-col ${fullscreen ? 'h-dvh' : 'max-h-[min(86vh,calc(100vh-3rem))]'}`}
      >
        <div
          className={`flex shrink-0 items-start justify-between gap-3 px-6 ${compact ? 'pt-5' : 'border-b border-separator py-4'}`}
        >
          <div className="min-w-0">
            <h3 className="m-0 text-base font-semibold tracking-tight text-foreground">{title}</h3>
            {subtitle && <p className="mt-0.5 mb-0 text-xs text-muted">{subtitle}</p>}
          </div>
          <Button
            type="button"
            variant="ghost"
            size="sm"
            isIconOnly
            isDisabled={busy}
            aria-label="关闭弹窗"
            className="-mr-1.5 shrink-0 text-muted hover:text-foreground"
            onPress={() => ref.current?.close()}
          >
            <X className="h-4 w-4" aria-hidden="true" />
          </Button>
        </div>
        <div
          id={bodyId}
          className={`min-h-0 flex-1 overflow-y-auto px-6 ${compact ? 'pt-3 pb-5' : 'py-5'}`}
        >
          {children}
        </div>
        {footer && (
          <div
            className={`actions flex shrink-0 items-center justify-end gap-2 px-6 ${compact ? 'pb-5' : 'border-t border-separator bg-surface-secondary/40 py-3.5'}`}
          >
            {footer}
          </div>
        )}
      </div>
    </dialog>
  )
}
