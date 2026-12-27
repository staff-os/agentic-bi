import { Button } from '@heroui/react'
import { useState, type ReactNode } from 'react'
import { BiDialog } from './BiDialog'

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
    <BiDialog
      compact
      title={onConfirm ? title + '？' : '暂时无法' + title}
      role={alertLabel ? 'alertdialog' : undefined}
      ariaLabel={alertLabel ?? title}
      busy={busy}
      onClose={onClose}
      footer={
        <>
          <form method="dialog">
            <Button type="submit" variant="secondary" size="sm" isDisabled={busy}>
              取消
            </Button>
          </form>
          {onConfirm ? (
            <Button type="button" variant="danger" size="sm" isDisabled={busy} onPress={submit}>
              {busy ? action + '中…' : '确认' + action}
            </Button>
          ) : (
            alternative
          )}
        </>
      }
    >
      <p className="m-0 text-sm font-semibold wrap-anywhere whitespace-normal">{name}</p>
      <p className="mt-1.5 mb-0 text-sm leading-relaxed text-balance whitespace-normal text-muted">
        {children}
      </p>
      {error && (
        <p role="alert" className="mt-2 text-sm wrap-anywhere text-danger">
          {error}
        </p>
      )}
    </BiDialog>
  )
}
