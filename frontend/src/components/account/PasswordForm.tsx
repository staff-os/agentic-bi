import { Button } from '@heroui/react'
import { useState } from 'react'
import { checkPassword } from '../../lib/accounts'
import { api, type LoginResult } from '../../lib/api'
import { Field } from '../Field'
import { BiDialog } from '../ui'

/** Replaces the own password. Used both as a page (temporary password) and in a dialog. */
export function PasswordForm({
  id,
  username,
  onChanged,
  onBusy,
}: {
  id: string
  username: string
  onChanged: (session: LoginResult) => void
  onBusy: (busy: boolean) => void
}) {
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)

  const submit = (form: HTMLFormElement) => {
    const values = new FormData(form)
    const text = (name: string) => values.get(name) as string
    const problem = checkPassword(text('current'), text('next'), text('again'))
    setError(problem ?? '')
    if (problem || busy) return
    setBusy(true)
    onBusy(true)
    api.changePassword(text('current'), text('next')).then(onChanged, (e: Error) => {
      setError(e.message)
      setBusy(false)
      onBusy(false)
    })
  }

  return (
    <form
      id={id}
      aria-label="修改密码"
      noValidate
      onSubmit={(e) => {
        e.preventDefault()
        submit(e.currentTarget)
      }}
    >
      {/* Password managers need to know whose password this is. */}
      <input type="hidden" name="username" autoComplete="username" value={username} readOnly />
      <fieldset disabled={busy} className="m-0 flex min-w-0 flex-col gap-4 border-0 p-0">
        <Field label="当前密码">
          {(fieldId) => (
            <input id={fieldId} name="current" type="password" autoComplete="current-password" />
          )}
        </Field>
        <Field label="新密码" hint="至少 8 位">
          {(fieldId, describedBy) => (
            <input
              id={fieldId}
              name="next"
              type="password"
              autoComplete="new-password"
              aria-describedby={describedBy}
            />
          )}
        </Field>
        <Field label="确认新密码">
          {(fieldId) => (
            <input id={fieldId} name="again" type="password" autoComplete="new-password" />
          )}
        </Field>
      </fieldset>
      {error && (
        <p role="alert" className="mt-4 mb-0 text-xs text-danger">
          {error}
        </p>
      )}
    </form>
  )
}

export function PasswordDialog({
  username,
  onClose,
  onChanged,
}: {
  username: string
  onClose: () => void
  onChanged: (session: LoginResult) => void
}) {
  const [busy, setBusy] = useState(false)
  return (
    <BiDialog
      title="修改密码"
      subtitle="修改后，此账号在其他设备上的登录会失效。"
      onClose={onClose}
      footer={
        <>
          <Button size="sm" variant="ghost" isDisabled={busy} onPress={onClose}>
            取消
          </Button>
          <Button size="sm" type="submit" form="bi-own-password" isDisabled={busy}>
            保存新密码
          </Button>
        </>
      }
    >
      <PasswordForm
        id="bi-own-password"
        username={username}
        onBusy={setBusy}
        onChanged={onChanged}
      />
    </BiDialog>
  )
}
