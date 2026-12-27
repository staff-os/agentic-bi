import { Alert, Button, Spinner } from '@heroui/react'
import { Plus } from 'lucide-react'
import { useEffect, useState } from 'react'
import {
  accountState,
  roleLabel,
  type AccountDraft,
  type AccountState,
  type AccountView,
  type IssuedPassword,
} from '../../lib/accounts'
import { api } from '../../lib/api'
import { shortTime } from '../../lib/conversation'
import { clearanceLabel } from '../../lib/permissions'
import { ConfirmDialog, PageHeader, PageShell, StatusChip } from '../ui'
import { AccountForm, IssuedPasswordDialog } from './AccountDialogs'

const STATE: Record<AccountState, [string, 'default' | 'warning' | 'danger']> = {
  active: ['正常', 'default'],
  temporary: ['待修改临时密码', 'warning'],
  locked: ['已锁定', 'danger'],
  disabled: ['已停用', 'default'],
}

type Dialog =
  | { kind: 'form'; account: AccountView | null }
  | { kind: 'disable' | 'reset'; account: AccountView }
  | { kind: 'issued'; issued: IssuedPassword }

/** Built-in accounts: create, change roles, disable, reset passwords and lift locks. */
export function AccountsView({ roles }: { roles: string[] }) {
  const [accounts, setAccounts] = useState<AccountView[] | null>(null)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const [busy, setBusy] = useState(false)
  const [dialog, setDialog] = useState<Dialog | null>(null)

  const load = () => api.accounts.list().then(setAccounts, (e: Error) => setError(e.message))

  useEffect(() => {
    void load()
  }, [])

  const run = async (work: () => Promise<unknown>, message: string) => {
    setBusy(true)
    setError('')
    setNotice('')
    try {
      await work()
      await load()
      setNotice(message)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const issue = (work: Promise<IssuedPassword>) =>
    work.then((issued) => setDialog({ kind: 'issued', issued }))

  const save = async (username: string, draft: AccountDraft, editing: boolean) => {
    setError('')
    setNotice('')
    if (editing) {
      await api.accounts.update(username, draft)
      setDialog(null)
      setNotice(`已保存「${draft.displayName.trim()}」`)
    } else {
      await issue(api.accounts.create(username, draft))
    }
    await load()
  }

  return (
    <PageShell ariaLabel="账号管理" className="text-sm">
      <PageHeader
        title="账号管理"
        subtitle="管理用账号和密码登录本平台的内置账号。单点登录用户由企业身份系统管理，不在此列出。"
        actions={
          <Button
            size="sm"
            isDisabled={!accounts || busy}
            onPress={() => setDialog({ kind: 'form', account: null })}
          >
            <Plus size={15} aria-hidden="true" />
            新增账号
          </Button>
        }
      />
      {error && (
        <Alert status="danger" className="mb-4" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {notice && (
        <p role="status" className="mt-0 mb-3 text-foreground">
          {notice}
        </p>
      )}
      {!accounts && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {accounts && (
        <div className="bi-table-wrap">
          <table className="grid" aria-label="内置账号">
            <thead>
              <tr>
                <th scope="col">账号</th>
                <th scope="col">角色</th>
                <th scope="col">密级</th>
                <th scope="col">状态</th>
                <th scope="col">最近登录</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {accounts.map((a) => {
                const state = accountState(a)
                const act = (label: string, onClick: () => void) => (
                  <button
                    type="button"
                    className="link"
                    aria-label={`${label} ${a.username}`}
                    disabled={busy}
                    onClick={onClick}
                  >
                    {label}
                  </button>
                )
                return (
                  <tr key={a.username}>
                    <td>
                      {a.displayName}
                      {a.self && <span className="ml-1.5 text-xs text-muted">（我）</span>}
                      <div className="muted small">
                        {a.username}
                        {a.email && ` · ${a.email}`}
                      </div>
                    </td>
                    <td className="min-w-32">{a.roles.map(roleLabel).join('、')}</td>
                    <td className="whitespace-nowrap">{clearanceLabel(a.clearance)}</td>
                    <td className="whitespace-nowrap">
                      <StatusChip color={STATE[state][1]}>{STATE[state][0]}</StatusChip>
                    </td>
                    <td className="bi-num whitespace-nowrap">
                      {a.lastLoginAt ? shortTime(a.lastLoginAt) : '从未登录'}
                    </td>
                    <td className="whitespace-nowrap">
                      <span className="inline-flex gap-3">
                        {act('编辑', () => setDialog({ kind: 'form', account: a }))}
                        {state === 'locked' &&
                          act(
                            '解锁',
                            () =>
                              void run(
                                () => api.accounts.unlock(a.username),
                                `已解锁「${a.displayName}」`,
                              ),
                          )}
                        {!a.self && (
                          <>
                            {act('重置密码', () => setDialog({ kind: 'reset', account: a }))}
                            {a.enabled
                              ? act('停用', () => setDialog({ kind: 'disable', account: a }))
                              : act(
                                  '启用',
                                  () =>
                                    void run(
                                      () => api.accounts.enable(a.username, true),
                                      `已启用「${a.displayName}」`,
                                    ),
                                )}
                          </>
                        )}
                      </span>
                    </td>
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
      )}

      {dialog?.kind === 'form' && (
        <AccountForm
          key={dialog.account?.username ?? 'new'}
          initial={dialog.account}
          roles={roles}
          onClose={() => setDialog(null)}
          onSave={(username, draft) => save(username, draft, dialog.account !== null)}
        />
      )}
      {(dialog?.kind === 'disable' || dialog?.kind === 'reset') && (
        <ConfirmDialog
          title={dialog.kind === 'disable' ? '停用账号' : '重置密码'}
          name={`${dialog.account.displayName} · ${dialog.account.username}`}
          description={
            dialog.kind === 'disable'
              ? '该账号会立即退出登录，订阅、告警和定时报告将停止运行。账号内容会保留，之后可重新启用。'
              : '将生成新的临时密码，原密码和现有登录立即失效。'
          }
          action={dialog.kind === 'disable' ? '确认停用' : '确认重置'}
          danger
          busy={busy}
          onClose={() => setDialog(null)}
          onConfirm={() => {
            const { username, displayName } = dialog.account
            const disable = dialog.kind === 'disable'
            void run(
              () =>
                disable
                  ? api.accounts.enable(username, false)
                  : issue(api.accounts.resetPassword(username)),
              disable ? `已停用「${displayName}」` : `已重置「${displayName}」的密码`,
            ).then(() => setDialog((current) => (current === dialog ? null : current)))
          }}
        />
      )}
      {dialog?.kind === 'issued' && (
        <IssuedPasswordDialog issued={dialog.issued} onClose={() => setDialog(null)} />
      )}
    </PageShell>
  )
}
