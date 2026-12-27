import { Button } from '@heroui/react'
import { X } from 'lucide-react'
import { useEffect, useId, useRef, type ReactNode } from 'react'

type DialogAction = {
  label: string
  disabled?: boolean
  error?: string | null
} & ({ form: string; onPress?: never } | { onPress: () => void; form?: never })

export interface BiDialogProps {
  title: string
  subtitle?: string
  ariaLabel?: string
  role?: 'alertdialog'
  compact?: boolean
  busy?: boolean
  wide?: boolean
  fullscreen?: boolean
  className?: string
  action?: DialogAction
  footer?: ReactNode
  onClose: () => void
  children: ReactNode
}

/** 标题和操作栏常驻，只有正文滚动。通过 form 关联正文表单，保留回车提交和原生校验。 */
export function BiDialog({
  title,
  subtitle,
  ariaLabel,
  role,
  compact = false,
  busy = false,
  wide = false,
  fullscreen = false,
  className = '',
  action,
  footer,
  onClose,
  children,
}: BiDialogProps) {
  const ref = useRef<HTMLDialogElement>(null)
  const bodyId = useId()
  const subtitleId = useId()
  const close = () => ref.current?.close()

  useEffect(() => {
    const dialog = ref.current
    if (dialog && !dialog.open) dialog.showModal()
  }, [])

  return (
    <dialog
      ref={ref}
      role={role}
      className={`bi-dialog publish-dialog ${fullscreen ? 'bi-fullscreen' : ''} ${wide ? 'bi-dialog-wide wide' : ''} ${compact ? 'bi-dialog-compact' : ''} ${className}`.trim()}
      aria-label={ariaLabel ?? title}
      aria-describedby={compact ? bodyId : subtitle ? subtitleId : undefined}
      onCancel={(event) => {
        if (busy) event.preventDefault()
      }}
      onClose={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
    >
      <div className="bi-dialog-head">
        <div className="min-w-0 wrap-anywhere whitespace-normal">
          <h3 className="m-0 text-base font-semibold tracking-tight text-foreground">{title}</h3>
          {subtitle && (
            <p id={subtitleId} className="mt-1 mb-0 text-[13px] leading-relaxed text-muted">
              {subtitle}
            </p>
          )}
        </div>
        <Button
          type="button"
          variant="ghost"
          size="sm"
          isIconOnly
          isDisabled={busy}
          aria-label="关闭弹窗"
          className="-mr-1.5 shrink-0 text-muted hover:text-foreground"
          onPress={close}
        >
          <X className="h-4 w-4" aria-hidden="true" />
        </Button>
      </div>
      <div id={bodyId} className="bi-dialog-body">
        {children}
      </div>
      {(action || footer) && (
        <div className="actions bi-dialog-footer">
          {action ? (
            <>
              {action.error && (
                <p role="alert" className="bi-dialog-error">
                  {action.error}
                </p>
              )}
              <Button type="button" variant="secondary" size="sm" isDisabled={busy} onPress={close}>
                取消
              </Button>
              <Button
                type={action.form ? 'submit' : 'button'}
                form={action.form}
                variant="primary"
                size="sm"
                className="primary"
                isDisabled={busy || action.disabled}
                onPress={action.onPress}
              >
                {action.label}
              </Button>
            </>
          ) : (
            footer
          )}
        </div>
      )}
    </dialog>
  )
}
