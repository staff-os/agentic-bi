import { useEffect, useRef, useState } from 'react'
import {
  MAX_CONDITIONS,
  MAX_NAME,
  newCondition,
  ruleFromForm,
  ruleProblem,
  type ConditionForm,
  type PermissionField,
  type PermissionUser,
  type RowRule,
  type RuleForm,
  type UserGroup,
} from '../../lib/permissions'
import { TargetPicker } from './TargetPicker'

/** Creates or edits one row rule of a dataset; the dataset is saved separately. */
export function RuleDialog({
  initial,
  editing,
  fields,
  attributes,
  users,
  groups,
  onDone,
  onClose,
}: {
  initial: RuleForm
  editing: boolean
  fields: PermissionField[]
  attributes: string[]
  users: PermissionUser[]
  groups: UserGroup[]
  onDone: (rule: RowRule) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [form, setForm] = useState<RuleForm>(initial)
  const [tried, setTried] = useState(false)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])
  const set = (patch: Partial<RuleForm>) => setForm((f) => ({ ...f, ...patch }))
  const setCondition = (i: number, patch: Partial<ConditionForm>) =>
    set({ conditions: form.conditions.map((c, j) => (j === i ? { ...c, ...patch } : c)) })
  const filterable = fields.filter((f) => f.filterable)
  const problem = ruleProblem(form, fields)

  return (
    <dialog
      ref={ref}
      className="publish-dialog monitor-dialog permission-dialog"
      aria-label={editing ? '编辑规则' : '新建规则'}
      onClose={onClose}
    >
      <h3>{editing ? '编辑规则' : '新建规则'}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          setTried(true)
          if (problem) return
          onDone(ruleFromForm(form))
          ref.current?.close()
        }}
      >
        <div className="field">
          <label htmlFor="rule-name">规则名称</label>
          <input
            id="rule-name"
            maxLength={MAX_NAME}
            value={form.name}
            onChange={(e) => set({ name: e.target.value })}
          />
        </div>
        <fieldset>
          <legend>适用对象</legend>
          <label className="check">
            <input
              type="checkbox"
              checked={form.everyone}
              onChange={(e) => set({ everyone: e.target.checked })}
            />
            全员
          </label>
          {!form.everyone && (
            <TargetPicker
              label="适用对象"
              users={form.users}
              groups={form.groups}
              allUsers={users}
              allGroups={groups}
              onChange={(u, g) => set({ users: u, groups: g })}
            />
          )}
        </fieldset>
        <fieldset>
          <legend>规则类型</legend>
          <label className="check">
            <input
              type="radio"
              name="rule-mode"
              checked={form.mode === 'GRANT'}
              onChange={() => set({ mode: 'GRANT' })}
            />
            放行：可以看到符合条件的行，命中多条时取并集
          </label>
          <label className="check">
            <input
              type="radio"
              name="rule-mode"
              checked={form.mode === 'RESTRICT'}
              onChange={() => set({ mode: 'RESTRICT' })}
            />
            限制：在能看到的范围内只保留符合条件的行，命中的每一条都要满足
          </label>
        </fieldset>
        <fieldset>
          <legend>条件（同时满足）</legend>
          {form.conditions.map((c, i) => {
            const field = fields.find((f) => f.key === c.field)
            const listId = `rule-values-${i}`
            return (
              <div className="condition-row" key={i}>
                <select
                  aria-label={`条件 ${i + 1} 字段`}
                  value={c.field}
                  onChange={(e) => setCondition(i, { field: e.target.value })}
                >
                  {filterable.map((f) => (
                    <option key={f.key} value={f.key}>
                      {f.label}
                    </option>
                  ))}
                </select>
                <select
                  aria-label={`条件 ${i + 1} 方式`}
                  value={`${c.mode}${c.excluded ? ':not' : ''}`}
                  onChange={(e) => {
                    const [mode, not] = e.target.value.split(':')
                    setCondition(i, {
                      mode: mode as ConditionForm['mode'],
                      excluded: not !== undefined,
                    })
                  }}
                >
                  <option value="values">属于</option>
                  <option value="values:not">不属于</option>
                  <option value="attribute">等于用户属性</option>
                  <option value="attribute:not">不等于用户属性</option>
                </select>
                {c.mode === 'values' ? (
                  <>
                    <input
                      aria-label={`条件 ${i + 1} 取值`}
                      placeholder="多个取值用顿号或逗号分隔"
                      list={field && field.values.length > 0 ? listId : undefined}
                      value={c.values}
                      onChange={(e) => setCondition(i, { values: e.target.value })}
                    />
                    {field && field.values.length > 0 && (
                      <datalist id={listId}>
                        {field.values.map((v) => (
                          <option key={v} value={v} />
                        ))}
                      </datalist>
                    )}
                  </>
                ) : (
                  <>
                    <input
                      aria-label={`条件 ${i + 1} 属性名`}
                      placeholder="如 area"
                      list="rule-attributes"
                      value={c.attribute}
                      onChange={(e) => setCondition(i, { attribute: e.target.value })}
                    />
                    <datalist id="rule-attributes">
                      {attributes.map((a) => (
                        <option key={a} value={a} />
                      ))}
                    </datalist>
                  </>
                )}
                <button
                  type="button"
                  className="link"
                  aria-label={`删除条件 ${i + 1}`}
                  disabled={form.conditions.length === 1}
                  onClick={() => set({ conditions: form.conditions.filter((_, j) => j !== i) })}
                >
                  删除
                </button>
              </div>
            )
          })}
          <button
            type="button"
            disabled={form.conditions.length >= MAX_CONDITIONS || filterable.length === 0}
            onClick={() =>
              set({ conditions: [...form.conditions, newCondition(filterable[0]?.key ?? '')] })
            }
          >
            添加条件
          </button>
          <p className="muted small">
            「等于用户属性」按每个人自己的属性取值过滤，例如条件「大区 等于用户属性
            area」让每个人只看到自己所属大区。没有该属性的人，放行规则不生效，限制规则则看不到数据。字段为空的行不满足任何条件，包括「不属于」。
          </p>
        </fieldset>
        {tried && problem && (
          <p className="error" role="alert">
            {problem}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary">
            确定
          </button>
        </div>
      </form>
    </dialog>
  )
}
