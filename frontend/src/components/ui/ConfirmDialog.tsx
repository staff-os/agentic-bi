import { Button } from '@heroui/react'
import type { ReactNode } from 'react'
import { BiDialog } from './BiDialog'

type Props = {
  title: string
  name: string
  description: ReactNode
  children?: ReactNode
  alertLabel?: string
  busy?: boolean
  busyLabel?: string
  disabled?: boolean
  danger?: boolean
  onClose: () => void
} & (
  | { action: string; onConfirm: () => void; form?: never; alternative?: never }
  | { action: string; form: string; onConfirm?: never; alternative?: never }
  | { alternative: ReactNode; action?: never; onConfirm?: never; form?: never }
)

/** 业务页面负责提交和关闭时机，校验或请求失败时可以保留输入。 */
export function ConfirmDialog({
  title,
  name,
  description,
  children,
  alertLabel,
  action,
  onConfirm,
  form,
  alternative,
  busy = false,
  busyLabel = '处理中…',
  disabled = false,
  danger = false,
  onClose,
}: Props) {
  return (
    <BiDialog
      compact
      title={action ? title + '？' : '暂时无法' + title}
      role={alertLabel ? 'alertdialog' : undefined}
      ariaLabel={alertLabel ?? title}
      busy={busy}
      onClose={onClose}
      footer={
        <>
          <Button
            type="button"
            variant="secondary"
            size="sm"
            isDisabled={busy}
            onPress={(event) => event.target.closest('dialog')?.close()}
          >
            取消
          </Button>
          {action ? (
            <Button
              type={form ? 'submit' : 'button'}
              form={form}
              variant={danger ? 'danger' : 'primary'}
              size="sm"
              isDisabled={busy || disabled}
              onPress={onConfirm}
            >
              {busy ? busyLabel : action}
            </Button>
          ) : (
            alternative
          )}
        </>
      }
    >
      <p className="m-0 text-sm font-semibold wrap-anywhere whitespace-normal">{name}</p>
      <p className="mt-1.5 mb-0 text-sm leading-relaxed text-balance wrap-anywhere whitespace-normal text-muted">
        {description}
      </p>
      {children && <div className="mt-4 flex min-w-0 flex-col gap-3 text-sm">{children}</div>}
    </BiDialog>
  )
}
