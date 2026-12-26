import { Field } from '../Field'
import { BiSelect } from '../ui'
import type { Asset, BusinessProfile } from '../../lib/ontology'

export function BusinessProfileFields({
  asset,
  set,
}: {
  asset: Asset
  set: (b: BusinessProfile | null) => void
}) {
  const p = asset.profile
  const empty = { allowedCodes: [], terminalCodes: [], transitions: [] }
  const props = asset.properties.filter((f) => f.semanticType === 'DIMENSION')
  const text = (value: string) =>
    value
      .split(/[,，、]/)
      .map((s) => s.trim())
      .filter(Boolean)
  return (
    <fieldset className="min-w-0">
      <legend className="mb-2 font-semibold">业务约定</legend>
      <label className="bi-choice">
        <input
          type="checkbox"
          checked={!!p}
          onChange={(e) =>
            set(
              e.target.checked
                ? {
                    ...empty,
                    namespace: '',
                    timeRole: '',
                    zone: 'Asia/Shanghai',
                    calendar: 'natural',
                  }
                : null,
            )
          }
        />
        声明身份编码、时间和状态规则
      </label>
      {p && (
        <div className="bi-form-grid-2 mt-3">
          <Field label="编码体系" hint="如 crm_customer。不同体系下同名的客户编号不能直接匹配。">
            {(id, h) => (
              <input
                required
                id={id}
                aria-describedby={h}
                pattern="[a-z][a-z0-9_]{0,62}"
                value={p.namespace}
                onChange={(e) => set({ ...p, namespace: e.target.value })}
              />
            )}
          </Field>
          <Field label="时间含义" hint="如支付发生日，区别于登记日。">
            {(id, h) => (
              <input
                required
                id={id}
                aria-describedby={h}
                value={p.timeRole}
                maxLength={48}
                onChange={(e) => set({ ...p, timeRole: e.target.value })}
              />
            )}
          </Field>
          <Field label="业务时区">
            {(id) => (
              <input
                required
                id={id}
                value={p.zone}
                onChange={(e) => set({ ...p, zone: e.target.value })}
              />
            )}
          </Field>
          <Field label="日历">
            {(id) => (
              <BiSelect
                id={id}
                value={p.calendar}
                onChange={(e) => set({ ...p, calendar: e.target.value })}
              >
                <option value="natural">自然日历</option>
                <option value="fiscal">财务日历</option>
              </BiSelect>
            )}
          </Field>
          <Field label="币种（选填）">
            {(id) => (
              <input
                id={id}
                placeholder="CNY"
                pattern="[A-Z]{3}"
                value={p.currency ?? ''}
                onChange={(e) => set({ ...p, currency: e.target.value.toUpperCase() || null })}
              />
            )}
          </Field>
          <Field label="状态属性" hint="从已绑定的维度属性中选择。">
            {(id, h) => (
              <BiSelect
                id={id}
                aria-describedby={h}
                value={p.stateProperty ?? ''}
                onChange={(e) => set({ ...p, ...empty, stateProperty: e.target.value || null })}
              >
                <option value="">不设置</option>
                {props.map((f) => (
                  <option key={f.id} value={f.id}>
                    {f.role}
                  </option>
                ))}
              </BiSelect>
            )}
          </Field>
          {p.stateProperty &&
            (['allowedCodes', 'terminalCodes', 'transitions'] as const).map((k) => (
              <Field
                key={k + p.stateProperty}
                label={
                  { allowedCodes: '允许的状态', terminalCodes: '终态', transitions: '允许的迁移' }[
                    k
                  ]
                }
                hint={
                  k === 'transitions'
                    ? '例如 待付>已付，已付>已完成。终态不能再迁移。'
                    : '用逗号分隔，禁止填写业务记录。'
                }
              >
                {(id, h) => (
                  <input
                    id={id}
                    aria-describedby={h}
                    required={k === 'allowedCodes'}
                    defaultValue={p[k].join('，')}
                    onChange={(e) => set({ ...p, [k]: text(e.target.value) })}
                  />
                )}
              </Field>
            ))}
        </div>
      )}
    </fieldset>
  )
}
