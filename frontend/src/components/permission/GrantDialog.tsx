import { useId, useState } from 'react'
import { BiDialog } from '../ui'
import { api } from '../../lib/api'
import {
  attrRows,
  attrsFromRows,
  attrsLabel,
  attrsProblem,
  clearanceLabel,
  type AttrRow,
  type PermissionUser,
} from '../../lib/permissions'
import { AttrRowsEditor, ClearanceSelect } from './AttrRowsEditor'

/** A user's personal grant: attribute values and clearance on top of the identity source. */
export function GrantDialog({
  user,
  attributes,
  onSaved,
  onClose,
}: {
  user: PermissionUser
  attributes: string[]
  onSaved: (u: PermissionUser) => void
  onClose: () => void
}) {
  const formId = useId()
  const [rows, setRows] = useState<AttrRow[]>(() => {
    const r = attrRows(user.grantAttrs)
    return r.length ? r : [{ name: '', values: '' }]
  })
  const [clearance, setClearance] = useState<number | null>(user.grantClearance)
  const [tried, setTried] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const problem = attrsProblem(rows)

  const submit = async () => {
    setTried(true)
    if (problem) return
    setBusy(true)
    setError(null)
    try {
      onSaved(await api.permissions.saveGrant(user.userId, attrsFromRows(rows), clearance))
      onClose()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <BiDialog
      title="个人授权"
      subtitle={`${user.name}（${user.userId}）`}
      className="bi-dialog-form monitor-dialog permission-dialog"
      busy={busy}
      onClose={onClose}
      action={{
        error: (tried && problem) || error,
        label: busy ? '保存中…' : '保存',
        form: formId,
      }}
    >
      <form
        id={formId}
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <p className="muted small">
          身份源：{attrsLabel(user.identityAttrs)} · 密级 {clearanceLabel(user.identityClearance)}
        </p>
        <fieldset>
          <legend>额外授予的属性</legend>
          <AttrRowsEditor id="grant" rows={rows} attributes={attributes} onChange={setRows} />
        </fieldset>
        <div className="field">
          <label htmlFor="grant-clearance">额外授予的密级</label>
          <ClearanceSelect id="grant-clearance" value={clearance} onChange={setClearance} />
        </div>
        <p className="muted small">授权只能扩大可见范围；清空所有内容即撤销个人授权。</p>
      </form>
    </BiDialog>
  )
}
