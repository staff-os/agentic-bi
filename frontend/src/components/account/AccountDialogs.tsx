import { Button } from '@heroui/react'
import { useState } from 'react'
import {
  checkAccount,
  roleChoices,
  roleHint,
  roleLabel,
  type AccountDraft,
  type AccountView,
  type DraftErrors,
  type IssuedPassword,
} from '../../lib/accounts'
import { clearanceLabel } from '../../lib/permissions'
import { Field } from '../Field'
import { BiDialog, BiSelect } from '../ui'

export function AccountForm({
  initial,
  roles,
  onClose,
  onSave,
}: {
  initial: AccountView | null
  /** Roles the server lets administrators give. */
  roles: string[]
  onClose: () => void
  onSave: (username: string, draft: AccountDraft) => Promise<void>
}) {
  const [username, setUsername] = useState(initial?.username ?? '')
  const [draft, setDraft] = useState<AccountDraft>({
    displayName: initial?.displayName ?? '',
    email: initial?.email ?? '',
    roles: initial?.roles ?? ['viewer'],
    clearance: initial?.clearance ?? 0,
  })
  const [errors, setErrors] = useState<DraftErrors>({})
  const [failure, setFailure] = useState('')
  const [busy, setBusy] = useState(false)
  const title = initial ? '编辑账号' : '新增账号'

  const save = async () => {
    const found = checkAccount(draft, initial ? undefined : username)
    setErrors(found)
    setFailure('')
    if (Object.keys(found).length || busy) return
    setBusy(true)
    try {
      await onSave(username.trim().toLowerCase(), draft)
    } catch (e) {
      setFailure((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <BiDialog
      wide
      title={title}
      subtitle={
        initial
          ? '角色和密级保存后立即生效，不需要重新登录。'
          : '系统会生成临时密码，首次登录时须修改。'
      }
      onClose={onClose}
      footer={
        <div className="flex w-full flex-wrap items-center justify-end gap-2">
          {failure && (
            <p role="alert" className="m-0 mr-auto text-xs text-danger">
              {failure}
            </p>
          )}
          <Button size="sm" variant="ghost" isDisabled={busy} onPress={onClose}>
            取消
          </Button>
          <Button size="sm" type="submit" form="bi-account-editor" isDisabled={busy}>
            {initial ? '保存' : '创建账号'}
          </Button>
        </div>
      }
    >
      <form
        id="bi-account-editor"
        aria-label={title}
        noValidate
        className="flex min-w-0 flex-col gap-5 text-sm"
        onSubmit={(e) => {
          e.preventDefault()
          void save()
        }}
      >
        <div className="bi-form-grid-2">
          <Field label="登录账号" error={errors.username} hint={initial ? '创建后不能修改' : ''}>
            {(id, describedBy) => (
              <input
                id={id}
                aria-describedby={describedBy}
                aria-invalid={Boolean(errors.username)}
                value={username}
                disabled={Boolean(initial)}
                autoComplete="off"
                autoCapitalize="none"
                spellCheck={false}
                maxLength={64}
                onChange={(e) => setUsername(e.target.value)}
              />
            )}
          </Field>
          <Field label="姓名" error={errors.displayName}>
            {(id, describedBy) => (
              <input
                id={id}
                aria-describedby={describedBy}
                aria-invalid={Boolean(errors.displayName)}
                value={draft.displayName}
                autoComplete="off"
                maxLength={64}
                onChange={(e) => setDraft({ ...draft, displayName: e.target.value })}
              />
            )}
          </Field>
          <Field label="邮箱（可选）" error={errors.email} hint="用于接收订阅和告警邮件">
            {(id, describedBy) => (
              <input
                id={id}
                type="email"
                aria-describedby={describedBy}
                aria-invalid={Boolean(errors.email)}
                value={draft.email}
                autoComplete="off"
                maxLength={128}
                onChange={(e) => setDraft({ ...draft, email: e.target.value })}
              />
            )}
          </Field>
          <Field label="密级" hint="可查看不高于此密级的字段">
            {(id, describedBy) => (
              <BiSelect
                id={id}
                aria-describedby={describedBy}
                value={String(draft.clearance)}
                onChange={(e) => setDraft({ ...draft, clearance: Number(e.target.value) })}
              >
                {[0, 1, 2, 3].map((level) => (
                  <option key={level} value={level}>
                    {clearanceLabel(level)}
                  </option>
                ))}
              </BiSelect>
            )}
          </Field>
        </div>
        <fieldset
          className="m-0 min-w-0 border-0 p-0"
          aria-describedby={errors.roles ? 'bi-account-roles-error' : undefined}
        >
          <legend className="mb-2.5 p-0 text-xs font-medium">角色</legend>
          <div className="bi-form-grid-2">
            {roleChoices(roles, initial?.roles ?? []).map((role) => (
              <label key={role} className="bi-choice">
                <input
                  type="checkbox"
                  aria-label={roleLabel(role)}
                  checked={draft.roles.includes(role)}
                  onChange={(e) =>
                    setDraft({
                      ...draft,
                      roles: e.target.checked
                        ? [...draft.roles, role]
                        : draft.roles.filter((r) => r !== role),
                    })
                  }
                />
                <span className="min-w-0 whitespace-normal">
                  {roleLabel(role)}
                  <span className="ml-1.5 text-xs text-muted">{roleHint(role)}</span>
                </span>
              </label>
            ))}
          </div>
          {errors.roles && (
            <p id="bi-account-roles-error" className="mt-2 mb-0 text-xs text-danger">
              {errors.roles}
            </p>
          )}
        </fieldset>
        {!initial && (
          <p className="m-0 text-xs text-muted">
            可查看的数据行在「数据权限 → 用户与用户组」中授权，新账号默认没有行权限属性。
          </p>
        )}
      </form>
    </BiDialog>
  )
}

/** Shows a temporary password once. */
export function IssuedPasswordDialog({
  issued,
  onClose,
}: {
  issued: IssuedPassword
  onClose: () => void
}) {
  const [notice, setNotice] = useState('')
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(issued.password)
      setNotice('已复制')
    } catch {
      // Browsers only allow this on https and localhost.
      setNotice('无法自动复制，请手动选择密码')
    }
  }
  return (
    <BiDialog
      title="临时密码"
      subtitle={`${issued.account.displayName}（${issued.account.username}）`}
      onClose={onClose}
      footer={
        <Button size="sm" onPress={onClose}>
          我已保存
        </Button>
      }
    >
      <p className="mt-0 mb-3 text-sm">
        密码只显示这一次，请通过可靠的方式交给本人。首次登录时须修改。
      </p>
      <div className="flex flex-wrap items-center gap-3 rounded-lg bg-surface-secondary px-4 py-3">
        <code aria-label="临时密码" className="mono text-base break-all select-all">
          {issued.password}
        </code>
        <Button size="sm" variant="secondary" className="ml-auto" onPress={() => void copy()}>
          复制
        </Button>
      </div>
      <p role="status" className="mt-2 mb-0 min-h-4 text-xs text-muted">
        {notice}
      </p>
    </BiDialog>
  )
}

/** Asks before something that ends the user's sessions. */
export function ConfirmDialog({
  title,
  text,
  action,
  onClose,
  onConfirm,
}: {
  title: string
  text: string
  action: string
  onClose: () => void
  onConfirm: () => void
}) {
  return (
    <BiDialog
      title={title}
      onClose={onClose}
      footer={
        <>
          <Button size="sm" variant="secondary" onPress={onClose}>
            取消
          </Button>
          <Button size="sm" onPress={onConfirm}>
            {action}
          </Button>
        </>
      }
    >
      <p className="m-0 text-sm">{text}</p>
    </BiDialog>
  )
}
