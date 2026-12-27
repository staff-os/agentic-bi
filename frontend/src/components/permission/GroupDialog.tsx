import { useId, useState } from 'react'
import { api } from '../../lib/api'
import {
  MAX_NAME,
  departmentTree,
  addMembers,
  groupForm,
  groupInput,
  groupProblem,
  newGroup,
  type GroupForm,
  type PermissionUser,
  type UserGroup,
} from '../../lib/permissions'
import { AttrRowsEditor, ClearanceSelect } from './AttrRowsEditor'
import { BiDialog, BiSelect } from '../ui'
import { TargetPicker } from './TargetPicker'

/** Creates or edits a user group: members, granted attributes and clearance. */
export function GroupDialog({
  groups,
  editing,
  users,
  attributes,
  onSaved,
  onClose,
}: {
  groups: UserGroup[]
  editing: UserGroup | null
  users: PermissionUser[]
  attributes: string[]
  onSaved: (g: UserGroup) => void
  onClose: () => void
}) {
  const formId = useId()
  const [form, setForm] = useState<GroupForm>(() => (editing ? groupForm(editing) : newGroup()))
  const [tried, setTried] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const set = (patch: Partial<GroupForm>) => setForm((f) => ({ ...f, ...patch }))
  const [batch, setBatch] = useState('')
  const problem = groupProblem(form) ?? (batch.trim() ? '请先添加批量成员或清空输入' : '')
  const tree = departmentTree(groups)
  const current = tree.find((v) => v.group.id === editing?.id)?.path
  const candidates = tree.filter(
    (v) => !current || (current !== v.path && !v.path.startsWith(current + ' / ')),
  )
  const [template, setTemplate] = useState('')
  const add = () => {
    try {
      set({
        members: addMembers(
          form.members,
          batch,
          users.map((u) => u.userId),
        ),
      })
      setBatch('')
      setError(null)
    } catch (e) {
      setError((e as Error).message)
    }
  }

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
      onClose()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <BiDialog
      title={editing ? '编辑用户组' : '新建用户组'}
      subtitle={editing?.name}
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
        <div className="field">
          <label htmlFor="group-parent">上级部门</label>
          <BiSelect
            id="group-parent"
            value={form.parentId ?? ''}
            onChange={(e) => set({ parentId: e.target.value || null })}
          >
            <option value="">无上级</option>
            {candidates.map((v) => (
              <option value={v.group.id} key={v.group.id}>
                {v.path}
              </option>
            ))}
          </BiSelect>
          <p className="muted small">成员同时继承所有上级的属性、密级和规则适用范围。</p>
        </div>
        <fieldset>
          <legend>成员</legend>
          <div className="bi-field-action-row">
            <div className="field">
              <label htmlFor="group-batch">批量添加用户</label>
              <input
                id="group-batch"
                value={batch}
                placeholder="输入用户标识，用空格或逗号分隔"
                onChange={(e) => setBatch(e.target.value)}
              />
            </div>
            <button type="button" disabled={!batch.trim()} onClick={add}>
              批量添加
            </button>
          </div>
          <TargetPicker
            label="成员"
            users={form.members}
            groups={null}
            allUsers={users}
            allGroups={[]}
            onChange={(u) => set({ members: u })}
          />
        </fieldset>
        <div className="field">
          <label htmlFor="group-external">对应的企业用户组</label>
          <textarea
            id="group-external"
            rows={2}
            value={form.external}
            placeholder="每行一个，与身份系统中的名称完全一致"
            onChange={(e) => set({ external: e.target.value })}
          />
          <p className="muted small">
            通过企业账号登录的人，在其中任一组时自动成为成员，离开后从下次登录起失效。需要先在部署配置中启用用户组同步。
          </p>
        </div>
        <fieldset>
          <legend>授予的属性</legend>
          {groups.length > 0 && (
            <div className="bi-field-action-row">
              <div className="field">
                <label htmlFor="group-template">复用部门授权</label>
                <BiSelect
                  id="group-template"
                  value={template}
                  onChange={(e) => setTemplate(e.target.value)}
                >
                  <option value="">选择已有部门</option>
                  {tree.map((v) => (
                    <option key={v.group.id} value={v.group.id}>
                      {v.path}
                    </option>
                  ))}
                </BiSelect>
              </div>
              <button
                type="button"
                disabled={!template}
                onClick={() => {
                  const src = groups.find((g) => g.id === template)
                  if (src) set({ attrs: groupForm(src).attrs, clearance: src.clearance })
                }}
              >
                复制属性和密级
              </button>
            </div>
          )}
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
      </form>
    </BiDialog>
  )
}
