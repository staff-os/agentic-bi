import { useState } from 'react'
import { ImpactPanel } from '../ImpactPanel'
import { BiDialog } from '../ui'
import { api } from '../../lib/api'
import {
  ROLE_LABEL,
  ROLE_ORDER,
  SENSITIVITY_LABEL,
  bindDimension,
  groupFields,
  issuesFor,
  parseList,
  setRole,
  updateDimension,
  updateField,
  type FieldSpec,
  type Role,
} from '../../lib/dataset'
import { MAX_CALC_FIELDS, calcSummary, isCalc, removeCalcField, usersOf } from '../../lib/calc'
import { CalcFieldDialog } from './CalcFieldDialog'
import type { EditorContext } from './DatasetEditor'
import { GroupFieldDialog } from './GroupFieldDialog'

type CalcDialog = { kind: 'expression' | 'group'; field: FieldSpec | null }

export function FieldsTab({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly } = ctx
  const [open, setOpen] = useState<string | null>(null)
  const [dialog, setDialog] = useState<CalcDialog | null>(null)
  const [impact, setImpact] = useState<string | null>(null)
  const [blocked, setBlocked] = useState<string | null>(null)
  const calcCount = draft.fields.filter(isCalc).length
  const existing = ctx.options.dimensions.map((d) => d.key)
  const field = draft.fields.find((f) => f.key === open) ?? null
  const datasetIssues = issuesFor(ctx.issues, 'dataset')
  return (
    <div className="fields-tab">
      <p className="muted">
        字段角色决定它在问数中的用法：维度用来分组和筛选，度量用来计算指标，时间用于时间范围和趋势，标识（ID、编码、手机号等）不直接参与分析。
      </p>
      {!readOnly && (
        <div className="row calc-actions">
          <button
            type="button"
            disabled={calcCount >= MAX_CALC_FIELDS}
            onClick={() => setDialog({ kind: 'expression', field: null })}
          >
            + 计算字段
          </button>
          <button
            type="button"
            disabled={calcCount >= MAX_CALC_FIELDS}
            onClick={() => setDialog({ kind: 'group', field: null })}
          >
            + 分组字段
          </button>
          <span className="muted">
            用表达式或分组生成数仓里没有的字段，最多 {MAX_CALC_FIELDS} 个（已有 {calcCount} 个）。
          </span>
        </div>
      )}
      {blocked && (
        <p role="alert" className="error">
          {blocked}
        </p>
      )}
      {datasetIssues.map((i, n) => (
        <p key={n} className={i.level === 'error' ? 'error' : 'warn'}>
          {i.message}
        </p>
      ))}
      <div className={field ? 'fields-layout with-panel' : 'fields-layout'}>
        <div>
          {groupFields(draft.fields).map(([role, list]) => (
            <section key={role} className="field-group" aria-label={ROLE_LABEL[role]}>
              <h3>
                {ROLE_LABEL[role]} <span className="muted">{list.length}</span>
              </h3>
              <table className="grid fields" aria-label={`${ROLE_LABEL[role]}字段`}>
                <thead>
                  <tr>
                    <th scope="col">字段</th>
                    <th scope="col">显示名</th>
                    <th scope="col">角色</th>
                    <th scope="col">敏感级别</th>
                    <th scope="col">隐藏</th>
                    <th scope="col">说明</th>
                  </tr>
                </thead>
                <tbody>
                  {list.map((f) => (
                    <FieldRow
                      key={f.key}
                      ctx={ctx}
                      field={f}
                      active={open === f.key}
                      onImpact={
                        ctx.view.readOnly || ctx.view.publishedVersion > 0
                          ? () => setImpact(f.key)
                          : undefined
                      }
                      onOpen={() => setOpen(open === f.key ? null : f.key)}
                      onChange={(patch) => setDraft(updateField(draft, f.key, patch))}
                      onRole={(r) => setDraft(setRole(draft, f.key, r, existing))}
                      onTime={() => setDraft({ ...draft, timeField: f.key })}
                      onEdit={() =>
                        setDialog({
                          kind: f.calc?.kind === 'group' ? 'group' : 'expression',
                          field: f,
                        })
                      }
                      onRemove={() => {
                        const users = usersOf(draft, f.key)
                        if (users.length > 0) {
                          setBlocked(`「${f.name}」被${users.join('、')}使用，不能删除`)
                          return
                        }
                        setBlocked(null)
                        if (open === f.key) setOpen(null)
                        setDraft(removeCalcField(draft, f.key))
                      }}
                      disabled={readOnly}
                    />
                  ))}
                </tbody>
              </table>
            </section>
          ))}
        </div>
        {field && field.dimension && (
          <DimensionPanel ctx={ctx} field={field} onClose={() => setOpen(null)} />
        )}
      </div>
      {impact && (
        <BiDialog
          wide
          title={'字段影响分析 · ' + impact}
          subtitle="仅检查当前已发布字段的引用，草稿中新增的字段请在发布前检查中查看。"
          onClose={() => setImpact(null)}
        >
          <ImpactPanel
            target={{ type: 'field', key: ctx.datasetKey + '.' + impact, version: 0 }}
            overview
          />
        </BiDialog>
      )}
      {dialog?.kind === 'expression' && (
        <CalcFieldDialog ctx={ctx} field={dialog.field} onClose={() => setDialog(null)} />
      )}
      {dialog?.kind === 'group' && (
        <GroupFieldDialog ctx={ctx} field={dialog.field} onClose={() => setDialog(null)} />
      )}
    </div>
  )
}

function FieldRow({
  ctx,
  field: f,
  active,
  onImpact,
  onOpen,
  onChange,
  onRole,
  onTime,
  onEdit,
  onRemove,
  disabled,
}: {
  ctx: EditorContext
  field: FieldSpec
  active: boolean
  onImpact: (() => void) | undefined
  onOpen: () => void
  onChange: (patch: Partial<FieldSpec>) => void
  onRole: (r: Role) => void
  onTime: () => void
  onEdit: () => void
  onRemove: () => void
  disabled: boolean
}) {
  const calc = f.calc
  const label = calc ? f.key : f.column
  const roles: Role[] = calc
    ? calc.kind === 'group'
      ? ['DIMENSION']
      : ['DIMENSION', 'MEASURE']
    : ROLE_ORDER
  const { draft } = ctx
  const dim = f.dimension
    ? (draft.dimensions.find((d) => d.key === f.dimension) ??
      ctx.options.dimensions.find((d) => d.key === f.dimension))
    : null
  const shared = f.dimension !== null && !draft.dimensions.some((d) => d.key === f.dimension)
  const policy = f.dimension ? ctx.view.rowPolicies[f.dimension] : undefined
  const problems = issuesFor(ctx.issues, `field:${f.key}`)
  const isJoinKey =
    !calc &&
    draft.joins.some((j) =>
      j.keys.some(
        (k) => (f.alias === draft.base.alias ? k.baseColumn : k.lookupColumn) === f.column,
      ),
    )
  return (
    <tr className={active ? 'active' : undefined}>
      <td>
        {calc && <span className="tag">{calc.kind === 'group' ? '分组' : '计算'}</span>}
        <span className="mono">{label}</span>
        {!calc && f.alias !== draft.base.alias && <span className="muted"> ({f.alias})</span>}
        {!calc && <div className="muted mono">{f.dataType}</div>}
        {onImpact && (
          <button
            type="button"
            className="bi-link-btn"
            aria-label={'查看字段影响 ' + f.key}
            onClick={onImpact}
          >
            查看影响
          </button>
        )}
      </td>
      <td>
        <input
          aria-label={`${label} 显示名`}
          value={f.name}
          disabled={disabled}
          onChange={(e) => onChange({ name: e.target.value })}
        />
      </td>
      <td>
        <select
          aria-label={`${label} 角色`}
          value={f.role}
          disabled={disabled}
          onChange={(e) => onRole(e.target.value as Role)}
        >
          {roles.map((r) => (
            <option key={r} value={r}>
              {ROLE_LABEL[r]}
            </option>
          ))}
        </select>
        {f.role === 'TIME' && (
          <label className="bi-choice">
            <input
              type="radio"
              name="time-field"
              checked={draft.timeField === f.key}
              disabled={disabled}
              onChange={onTime}
            />
            主时间
          </label>
        )}
      </td>
      <td>
        <select
          aria-label={`${label} 敏感级别`}
          value={f.sensitivity}
          disabled={disabled}
          onChange={(e) => onChange({ sensitivity: Number(e.target.value) })}
        >
          {SENSITIVITY_LABEL.map((l, i) => (
            <option key={l} value={i}>
              {l}
            </option>
          ))}
        </select>
      </td>
      <td>
        <input
          type="checkbox"
          aria-label={`隐藏 ${label}`}
          checked={f.hidden}
          disabled={disabled}
          onChange={(e) => onChange({ hidden: e.target.checked })}
        />
      </td>
      <td>
        {calc && (
          <div className="calc-summary">
            <span className="mono">{calcSummary(f, draft.fields)}</span>
            {!disabled && (
              <>
                {' '}
                <button type="button" className="link" onClick={onEdit}>
                  编辑
                </button>{' '}
                <button
                  type="button"
                  className="link"
                  aria-label={`删除字段「${f.name}」`}
                  onClick={onRemove}
                >
                  删除
                </button>
              </>
            )}
          </div>
        )}
        {f.role === 'DIMENSION' && dim && (
          <button type="button" className="link" onClick={onOpen} aria-expanded={active}>
            维度：{dim.name}
            {shared ? '（复用）' : ''}
          </button>
        )}
        {policy && <div className="muted">行级权限：按用户的 {policy} 属性过滤</div>}
        {f.suspectedSensitive && <div className="warn">疑似个人信息，请确认敏感级别</div>}
        {isJoinKey && <div className="muted">关联键</div>}
        {problems.map((p, n) => (
          <div key={n} className={p.level === 'error' ? 'error' : 'warn'}>
            {p.message}
          </div>
        ))}
      </td>
    </tr>
  )
}

function DimensionPanel({
  ctx,
  field,
  onClose,
}: {
  ctx: EditorContext
  field: FieldSpec
  onClose: () => void
}) {
  const { draft, setDraft, readOnly } = ctx
  const existing = ctx.options.dimensions
  const own = draft.dimensions.find((d) => d.key === field.dimension) ?? null
  const sharedDim = own ? null : existing.find((d) => d.key === field.dimension)
  const [collecting, setCollecting] = useState(false)
  const [note, setNote] = useState<string | null>(null)

  const collect = () => {
    if (!own) return
    setCollecting(true)
    setNote(null)
    api.datasets
      .collectValues(ctx.datasetKey, draft, field.key)
      .then(
        (r) => {
          const known = new Map(own.values.map((v) => [v.value, v]))
          setDraft(
            updateDimension(draft, own.key, {
              // 采集只更新取值，已有的别名和编码含义保持不变。
              values: r.values.map((v) => known.get(v.value) ?? { value: v.value, aliases: [] }),
            }),
          )
          setNote(
            `采集到 ${r.values.length} 个取值${r.truncated ? '（取值很多，只保留了出现最多的 200 个）' : ''}。`,
          )
        },
        (e: Error) => setNote(e.message),
      )
      .finally(() => setCollecting(false))
  }

  const candidates = existing.filter(
    (d) =>
      d.name === field.name ||
      d.synonyms.includes(field.name) ||
      d.key === field.column ||
      d.key === field.dimension,
  )
  return (
    <aside className="dim-panel" aria-label="语义维度">
      <div className="page-head">
        <h3>语义维度 · {field.name}</h3>
        <button type="button" className="link" onClick={onClose}>
          关闭
        </button>
      </div>
      <div className="field">
        <label htmlFor="dim-bind">维度</label>
        <select
          id="dim-bind"
          disabled={readOnly}
          value={own ? '' : (field.dimension ?? '')}
          onChange={(e) =>
            setDraft(
              bindDimension(
                draft,
                field.key,
                e.target.value || null,
                existing.map((d) => d.key),
              ),
            )
          }
        >
          <option value="">新建维度（仅本数据集）</option>
          {existing.map((d) => (
            <option key={d.key} value={d.key}>
              复用：{d.name}（{d.key}）
            </option>
          ))}
        </select>
        <span className="muted">
          {candidates[0] && own
            ? `已有同名维度「${candidates[0].name}」，复用后不同数据集可以按它合并分析。`
            : '复用已有维度时，取值和别名沿用该维度的定义。'}
        </span>
      </div>
      {sharedDim && (
        <dl className="props">
          <div>
            <dt>标识</dt>
            <dd className="mono">{sharedDim.key}</dd>
          </div>
          <div>
            <dt>同义词</dt>
            <dd>{sharedDim.synonyms.join('、') || '—'}</dd>
          </div>
          {sharedDim.rowPolicyAttribute && (
            <div>
              <dt>行级权限</dt>
              <dd>按用户的 {sharedDim.rowPolicyAttribute} 属性过滤</dd>
            </div>
          )}
        </dl>
      )}
      {own && (
        <>
          <div className="field">
            <label htmlFor="dim-key">标识</label>
            <input
              id="dim-key"
              className="mono"
              disabled={readOnly}
              value={own.key}
              onChange={(e) => {
                const key = e.target.value
                const next = updateDimension(draft, own.key, { key })
                setDraft(updateField(next, field.key, { dimension: key }))
              }}
            />
          </div>
          <div className="field">
            <label htmlFor="dim-name">名称</label>
            <input
              id="dim-name"
              disabled={readOnly}
              value={own.name}
              onChange={(e) => setDraft(updateDimension(draft, own.key, { name: e.target.value }))}
            />
          </div>
          <div className="field">
            <label htmlFor="dim-syn">同义词</label>
            <input
              id="dim-syn"
              disabled={readOnly}
              placeholder="用逗号分隔，如：来源，流量来源"
              defaultValue={own.synonyms.join('，')}
              onBlur={(e) =>
                setDraft(updateDimension(draft, own.key, { synonyms: parseList(e.target.value) }))
              }
            />
          </div>
          <h4>取值</h4>
          <p className="muted">问数靠这些取值识别“华东的 GMV”这类提问；别名可以补充口语说法。</p>
          {!readOnly && (
            <button type="button" disabled={collecting} onClick={collect}>
              {collecting ? '采集中…' : own.values.length ? '重新采集取值' : '采集取值'}
            </button>
          )}
          {note && <p role="status">{note}</p>}
          {own.values.length > 0 && (
            <table className="grid values" aria-label="维度取值">
              <thead>
                <tr>
                  <th scope="col">取值</th>
                  <th scope="col">别名</th>
                </tr>
              </thead>
              <tbody>
                {own.values.map((v) => (
                  <tr key={v.value}>
                    <td>{v.label ? `${v.value}（${v.label}）` : v.value}</td>
                    <td>
                      <input
                        aria-label={`${v.value} 的别名`}
                        disabled={readOnly}
                        defaultValue={v.aliases.join('，')}
                        onBlur={(e) =>
                          setDraft(
                            updateDimension(draft, own.key, {
                              values: own.values.map((x) =>
                                x.value === v.value
                                  ? { ...x, aliases: parseList(e.target.value) }
                                  : x,
                              ),
                            }),
                          )
                        }
                      />
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </>
      )}
    </aside>
  )
}
