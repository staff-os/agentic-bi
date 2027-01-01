import { useState, type ReactNode } from 'react'
import { ConfirmDialog } from './ConfirmDialog'

type Props = {
  title: string
  name: string
  children: ReactNode
  onClose: () => void
  alertLabel?: string
} & (
  | { onConfirm: () => Promise<void>; action?: '删除' | '清除'; alternative?: never }
  | { alternative: ReactNode; onConfirm?: never; action?: never }
)

/** 已知无法删除时，只展示原因和可执行的替代操作。 */
export function DeleteDialog({
  title,
  name,
  children,
  onClose,
  alertLabel,
  onConfirm,
  action = '删除',
  alternative,
}: Props) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')

  async function submit() {
    if (busy || !onConfirm) return
    setBusy(true)
    setError('')
    try {
      await onConfirm()
      onClose()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <ConfirmDialog
      title={title}
      name={name}
      description={children}
      alertLabel={alertLabel}
      busy={busy}
      busyLabel={action + '中…'}
      danger
      onClose={onClose}
      {...(onConfirm
        ? { action: '确认' + action, onConfirm: () => void submit() }
        : { alternative })}
    >
      {error && (
        <p role="alert" className="m-0 text-sm wrap-anywhere text-danger">
          {error}
        </p>
      )}
    </ConfirmDialog>
  )
}
