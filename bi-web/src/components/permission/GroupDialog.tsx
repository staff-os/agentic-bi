import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  MAX_NAME,
  groupForm,
  groupInput,
  groupProblem,
  newGroup,
  type GroupForm,
  type PermissionUser,
  type UserGroup,
} from '../../lib/permissions'
import { AttrRowsEditor, ClearanceSelect } from './AttrRowsEditor'
import { TargetPicker } from './TargetPicker'

/** Creates or edits a user group: members, granted attributes and clearance. */
export function GroupDialog({
  editing,
  users,
  attributes,
  onSaved,
  onClose,
}: {
  editing: UserGroup | null
  users: PermissionUser[]
  attributes: string[]
  onSaved: (g: UserGroup) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [form, setForm] = useState<GroupForm>(() => (editing ? groupForm(editing) : newGroup()))
  const [tried, setTried] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])
  const set = (patch: Partial<GroupForm>) => setForm((f) => ({ ...f, ...patch }))
  const problem = groupProblem(form)

  const submit = async () => {
    setTried(true)
    if (problem) return
    setBusy(true)
    setError(null)
    try {
      const input = groupInput(form)
      const saved = editing
        ? await api.permissions.updateGroup(editing.id, editing.version, input)
        : await api.permissions.createGroup(input)
      onSaved(saved)
      ref.current?.close()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <dialog
      ref={ref}
      className="publish-dialog monitor-dialog permission-dialog"
      aria-label={editing ? '编辑用户组' : '新建用户组'}
      onClose={onClose}
    >
      <h3>{editing ? `编辑用户组「${editing.name}」` : '新建用户组'}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <div className="field">
          <label htmlFor="group-name">名称</label>
          <input
            id="group-name"
            maxLength={MAX_NAME}
            value={form.name}
            onChange={(e) => set({ name: e.target.value })}
          />
        </div>
        <div className="field">
          <label htmlFor="group-description">说明</label>
          <input
            id="group-description"
            maxLength={200}
            value={form.description}
            onChange={(e) => set({ description: e.target.value })}
          />
        </div>
        <fieldset>
          <legend>成员</legend>
          <TargetPicker
            label="成员"
            users={form.members}
            groups={null}
            allUsers={users}
            allGroups={[]}
            onChange={(u) => set({ members: u })}
          />
        </fieldset>
        <fieldset>
          <legend>授予的属性</legend>
          <AttrRowsEditor
            id="group"
            rows={form.attrs}
            attributes={attributes}
            onChange={(rows) => set({ attrs: rows })}
          />
          <p className="muted small">成员的属性是身份源、所在用户组和个人授权的并集。</p>
        </fieldset>
        <div className="field">
          <label htmlFor="group-clearance">授予的密级</label>
          <ClearanceSelect
            id="group-clearance"
            value={form.clearance}
            onChange={(v) => set({ clearance: v })}
          />
        </div>
        {((tried && problem) || error) && (
          <p className="error" role="alert">
            {(tried && problem) || error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy}>
            {busy ? '保存中…' : '保存'}
          </button>
        </div>
      </form>
    </dialog>
  )
}
