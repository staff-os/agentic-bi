import { CheckCircle2, Code2, Play, Plus, Trash2 } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  CARDINALITY_LABEL,
  JOIN_TYPE_LABEL,
  addJoin,
  isSqlBase,
  issuesFor,
  matchRateText,
  removeJoin,
  replaceJoin,
  withOperator,
  type JoinCheck,
  type JoinSpec,
  type JoinSuggestion,
  type JoinType,
  type KeyPair,
  type SqlCheckResult,
} from '../../lib/dataset'
import type { Column, TableSummary } from '../../lib/datasource'
import { BiDialog, BiSelect } from '../ui'
import { ModelingAdvice } from './ModelingAdvice'
import type { EditorContext } from './DatasetEditor'
import { SegmentsPanel } from './SegmentsPanel'
import { CompactTableTreePicker } from './TableTreePicker'

/** Star layout: the fact table (or custom SQL) on the left, lookups stacked on the right. */
function StarDiagram({ ctx }: { ctx: EditorContext }) {
  const { draft } = ctx
  const baseLabel = isSqlBase(draft.base) ? '自定义 SQL' : draft.base.table
  const rowH = 56
  const height = Math.max(1, draft.joins.length) * rowH + 16
  const mid = height / 2
  return (
    <svg
      className="star"
      viewBox={`0 0 640 ${height}`}
      role="img"
      aria-label={`主表 ${baseLabel} 关联 ${draft.joins.length} 张维表`}
    >
      <rect x="8" y={mid - 22} width="190" height="44" rx="6" className="node base" />
      <text x="20" y={mid - 3} className="node-title">
        {baseLabel}
      </text>
      <text x="20" y={mid + 14} className="node-sub">
        主表 {draft.base.alias}
        {draft.segments?.length ? ` · 按日期切换 ${draft.segments.length} 段` : ''}
      </text>
      {draft.joins.map((j, i) => {
        const y = 8 + i * rowH + rowH / 2 - 4
        return (
          <g key={j.alias}>
            <path d={`M198 ${mid} C 300 ${mid}, 330 ${y}, 430 ${y}`} className="edge" />
            <text x="300" y={(mid + y) / 2 - 6} className="edge-label" textAnchor="middle">
              {CARDINALITY_LABEL[j.cardinality]} · {JOIN_TYPE_LABEL[j.type]}
            </text>
            <rect x="430" y={y - 20} width="200" height="40" rx="6" className="node" />
            <text x="442" y={y - 3} className="node-title">
              {j.table}
            </text>
            <text x="442" y={y + 13} className="node-sub">
              {j.alias} · {j.keys.map((k) => k.lookupColumn).join(', ')}
            </text>
          </g>
        )
      })}
    </svg>
  )
}

function SqlBasePanel({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly } = ctx
  const [sqlText, setSqlText] = useState(draft.base.sql ?? '')
  const [checking, setChecking] = useState(false)
  const [checked, setChecked] = useState<SqlCheckResult | null>(null)
  const [error, setError] = useState<string | null>(null)

  const dirty = sqlText.trim() !== (draft.base.sql ?? '').trim()

  const runCheck = async () => {
    const trimmed = sqlText.trim()
    if (!trimmed) {
      setError('请填写 SELECT SQL 查询')
      return
    }
    setChecking(true)
    setError(null)
    try {
      const res = await api.datasets.checkSql(draft.dataSource, trimmed)
      setChecked(res)
    } catch (e) {
      setChecked(null)
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setChecking(false)
    }
  }

  const missingCols = checked
    ? draft.fields
        .filter(
          (f) =>
            !f.calc &&
            f.alias === draft.base.alias &&
            !checked.columns.some((c) => c.name.toLowerCase() === f.column.toLowerCase()),
        )
        .map((f) => `${f.name}（${f.column}）`)
    : []

  const applySql = () => {
    const trimmed = sqlText.trim()
    if (!trimmed || missingCols.length > 0) return
    setDraft({
      ...draft,
      base: { ...draft.base, sql: trimmed },
    })
  }

  return (
    <section className="bi-sql-model-card" aria-label="自定义 SQL 主表">
      <div className="bi-sql-model-head">
        <Code2 size={15} aria-hidden="true" />
        <h3>自定义 SQL 主表</h3>
        <span className="muted">别名 {draft.base.alias}</span>
      </div>
      {readOnly ? (
        <pre className="bi-sql-readonly mono">{draft.base.sql}</pre>
      ) : (
        <>
          <textarea
            aria-label="自定义 SQL 主表"
            className="mono bi-sql-textarea"
            rows={5}
            value={sqlText}
            onChange={(e) => {
              setSqlText(e.target.value)
              setChecked(null)
              setError(null)
            }}
          />
          <div className="bi-sql-actions">
            <button
              type="button"
              disabled={checking || !sqlText.trim()}
              onClick={() => void runCheck()}
            >
              <Play size={13} aria-hidden="true" />
              {checking ? '检查中…' : '检查 SQL'}
            </button>
            <button
              type="button"
              className="primary"
              disabled={!dirty || !checked || missingCols.length > 0}
              onClick={applySql}
            >
              应用 SQL 到草稿
            </button>
            {checked && missingCols.length === 0 && (
              <span className="bi-sql-ok" role="status">
                <CheckCircle2 size={14} aria-hidden="true" />
                <span>
                  检查通过 · 共 <strong className="bi-num">{checked.columns.length}</strong> 列 ·
                  示例 <strong className="bi-num">{checked.rows.length}</strong> 行
                </span>
              </span>
            )}
          </div>
          {error && (
            <p role="alert" className="error">
              {error}
            </p>
          )}
          {missingCols.length > 0 && (
            <p role="alert" className="error">
              新 SQL 缺少现有字段使用的列，无法应用：{missingCols.join('、')}
            </p>
          )}
        </>
      )}
    </section>
  )
}

const BASE_FILTER_OPS: [string, string][] = [
  ['eq', '等于'],
  ['ne', '不等于'],
  ['in', '属于'],
  ['not_in', '不属于'],
  ['gt', '大于'],
  ['gte', '大于等于'],
  ['lt', '小于'],
  ['lte', '小于等于'],
  ['is_null', '为空'],
]

function FilterValuesInput({
  values,
  label,
  disabled,
  onChange,
}: {
  values: (string | number | boolean)[]
  label: string
  disabled?: boolean
  onChange: (vals: string[]) => void
}) {
  const [text, setText] = useState(() => values.join(', '))
  return (
    <input
      type="text"
      className="bi-input-sm flex-1"
      aria-label={label}
      disabled={disabled}
      placeholder="多个值用逗号分隔"
      value={text}
      onChange={(e) => {
        const next = e.target.value
        setText(next)
        onChange(
          next
            .split(/[,，、]/)
            .map((s) => s.trim())
            .filter(Boolean),
        )
      }}
      onBlur={() => setText(values.join(', '))}
    />
  )
}

function BaseFiltersPanel({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly } = ctx
  const baseFields = draft.fields.filter((f) => !f.calc && f.alias === draft.base.alias)
  const filters = draft.baseFilters ?? []

  const update = (next: typeof filters) => setDraft({ ...draft, baseFilters: next })

  return (
    <details
      className="my-3 rounded-xl border border-border bg-surface p-3.5"
      open={filters.length > 0}
    >
      <summary className="cursor-pointer text-sm font-medium text-foreground">
        主表默认数据过滤（全局继承）
        {filters.length > 0 && (
          <span className="ml-2 text-xs text-[var(--bi-teal)]">已配置 {filters.length} 条</span>
        )}
      </summary>
      <p className="mt-1.5 text-xs text-muted">
        编译期自动下推至 JOIN 之前的单表子查询 WHERE
        中，用于排除逻辑删除或无效记录，本数据集下的所有指标和预览自动继承。
      </p>
      <div className="mt-2.5 flex flex-col gap-2">
        {filters.map((flt, idx) => (
          <div key={idx} className="bi-inline-row">
            <BiSelect
              size="sm"
              aria-label={`默认过滤字段 ${idx + 1}`}
              value={flt.field}
              disabled={readOnly}
              onChange={(e) =>
                update(filters.map((x, i) => (i === idx ? { ...x, field: e.target.value } : x)))
              }
            >
              <option value="">选择主表字段</option>
              {baseFields.map((f) => (
                <option key={f.key} value={f.key}>
                  {f.name}（{f.column}）
                </option>
              ))}
            </BiSelect>
            <BiSelect
              size="sm"
              aria-label={`默认过滤运算符 ${idx + 1}`}
              value={flt.op}
              disabled={readOnly}
              onChange={(e) =>
                update(filters.map((x, i) => (i === idx ? withOperator(x, e.target.value) : x)))
              }
            >
              {BASE_FILTER_OPS.map(([op, label]) => (
                <option key={op} value={op}>
                  {label}
                </option>
              ))}
            </BiSelect>
            {flt.op !== 'is_null' && (
              <FilterValuesInput
                key={`${idx}-${flt.field}-${flt.op}`}
                values={flt.values}
                label={`默认过滤取值 ${idx + 1}`}
                disabled={readOnly}
                onChange={(vals) =>
                  update(filters.map((x, i) => (i === idx ? { ...x, values: vals } : x)))
                }
              />
            )}
            {!readOnly && (
              <button
                type="button"
                className="danger"
                aria-label={`删除默认过滤 ${idx + 1}`}
                onClick={() => update(filters.filter((_, i) => i !== idx))}
              >
                <Trash2 size={13} aria-hidden="true" />
              </button>
            )}
          </div>
        ))}
        {!readOnly && (
          <div>
            <button
              type="button"
              onClick={() =>
                update([...filters, { field: baseFields[0]?.key ?? '', op: 'ne', values: [] }])
              }
            >
              <Plus size={13} aria-hidden="true" />
              添加主表默认过滤
            </button>
          </div>
        )}
      </div>
    </details>
  )
}

export function ModelTab({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly, datasetKey } = ctx
  const [checks, setChecks] = useState<Record<string, JoinCheck | 'running'>>({})
  const [dialog, setDialog] = useState<{ editing: JoinSpec | null } | null>(null)

  const check = (join: JoinSpec, d = draft) => {
    setChecks((c) => ({ ...c, [join.alias]: 'running' }))
    api.datasets.checkJoin(datasetKey, d, join).then(
      (r) => setChecks((c) => ({ ...c, [join.alias]: r })),
      (e: Error) =>
        setChecks((c) => ({
          ...c,
          [join.alias]: {
            completed: false,
            lookupUnique: true,
            duplicates: [],
            sampledRows: 0,
            matchedRows: 0,
            matchRate: 0,
            error: e.message,
          },
        })),
    )
  }

  return (
    <div className="model-tab">
      {!readOnly && !isSqlBase(draft.base) && (
        <ModelingAdvice ctx={ctx} clearChecks={() => setChecks({})} />
      )}
      <StarDiagram ctx={ctx} />
      {isSqlBase(draft.base) ? <SqlBasePanel ctx={ctx} /> : <SegmentsPanel ctx={ctx} />}
      <BaseFiltersPanel ctx={ctx} />
      <h3>关联表</h3>
      <p className="muted">
        维表以多对一方式关联到主表，用来补充维度（如省份 →
        大区）。维表的关联键必须唯一，否则主表的行会被重复、金额被放大。
      </p>
      {draft.joins.length === 0 && (
        <p className="empty">还没有关联表。主表自己的字段已经可以建模。</p>
      )}
      {draft.joins.length > 0 && (
        <table aria-label="关联表" className="grid">
          <thead>
            <tr>
              <th scope="col">维表</th>
              <th scope="col">关联条件</th>
              <th scope="col">方式</th>
              <th scope="col">检查</th>
              {!readOnly && <th scope="col">操作</th>}
            </tr>
          </thead>
          <tbody>
            {draft.joins.map((j) => {
              const c = checks[j.alias]
              const problems = issuesFor(ctx.issues, `join:${j.alias}`)
              return (
                <tr key={j.alias}>
                  <td>
                    <span className="mono">{j.table}</span>{' '}
                    <span className="muted">({j.alias})</span>
                  </td>
                  <td className="mono">
                    {j.keys
                      .map(
                        (k) => `${draft.base.alias}.${k.baseColumn} = ${j.alias}.${k.lookupColumn}`,
                      )
                      .join(' 且 ')}
                  </td>
                  <td>
                    {CARDINALITY_LABEL[j.cardinality]} · {JOIN_TYPE_LABEL[j.type]}
                    {j.filters && j.filters.length > 0 && (
                      <div className="text-xs text-[var(--bi-teal)]">
                        已设 {j.filters.length} 条维表默认过滤
                      </div>
                    )}
                  </td>
                  <td>
                    {!c && j.evidence && (
                      <span className="text-xs text-muted">自动建议 · 发布前复核</span>
                    )}
                    {c === 'running' && <span role="status">检查中…</span>}
                    {c && c !== 'running' && (
                      <span
                        className={
                          !c.completed || c.matchRate < 0.95
                            ? 'warn'
                            : c.lookupUnique
                              ? 'ok'
                              : 'error'
                        }
                      >
                        {matchRateText(c)}
                      </span>
                    )}
                    {problems.map((p, n) => (
                      <div key={n} className={p.level === 'error' ? 'error' : 'warn'}>
                        {p.message}
                      </div>
                    ))}
                  </td>
                  {!readOnly && (
                    <td>
                      <div className="row-actions">
                        <button type="button" onClick={() => check(j)}>
                          检查
                        </button>
                        <button type="button" onClick={() => setDialog({ editing: j })}>
                          编辑
                        </button>
                        <button
                          type="button"
                          className="danger"
                          aria-label={`移除关联 ${j.table}`}
                          onClick={() => setDraft(removeJoin(draft, j.alias))}
                        >
                          移除
                        </button>
                      </div>
                    </td>
                  )}
                </tr>
              )
            })}
          </tbody>
        </table>
      )}
      {!readOnly && (
        <button type="button" onClick={() => setDialog({ editing: null })}>
          添加关联表
        </button>
      )}
      {dialog && (
        <JoinDialog
          ctx={ctx}
          editing={dialog.editing}
          onClose={() => setDialog(null)}
          onDone={(next, join) => {
            setDraft(next)
            setDialog(null)
            check(join, next)
          }}
        />
      )}
    </div>
  )
}

function JoinDialog({
  ctx,
  editing,
  onClose,
  onDone,
}: {
  ctx: EditorContext
  editing: JoinSpec | null
  onClose: () => void
  onDone: (next: ReturnType<typeof addJoin>, join: JoinSpec) => void
}) {
  const { draft, datasetKey } = ctx
  const [tables, setTables] = useState<TableSummary[]>([])
  const [baseColumns, setBaseColumns] = useState<Column[]>([])
  const [lookupColumns, setLookupColumns] = useState<Column[]>([])
  const [table, setTable] = useState(editing?.table ?? '')
  const [suggestion, setSuggestion] = useState<JoinSuggestion | null>(null)
  const [keys, setKeys] = useState<KeyPair[]>(editing?.keys ?? [])
  const [type, setType] = useState<JoinType>(editing?.type ?? 'LEFT')
  const [include, setInclude] = useState<Set<string>>(new Set())
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api.dataSources.tables(draft.dataSource).then(
      (all) => {
        setTables(all)
        if (isSqlBase(draft.base)) {
          setBaseColumns(
            draft.fields
              .filter((f) => !f.calc && f.alias === draft.base.alias)
              .map((f) => ({
                name: f.column,
                dataType: f.dataType,
                nullable: true,
                primaryKey: false,
                remarks: f.name,
              })),
          )
          return
        }
        const base = all.find((t) => t.name === draft.base.table)
        if (base)
          api.dataSources.table(draft.dataSource, base.schema, base.name).then(
            (m) => setBaseColumns(m.columns),
            (e: Error) => setError(e.message),
          )
      },
      (e: Error) => setError(e.message),
    )
  }, [draft.dataSource, draft.base, draft.fields])

  useEffect(() => {
    const t = tables.find((x) => x.name === table)
    if (!t) return
    api.dataSources.table(draft.dataSource, t.schema, t.name).then(
      (m) => setLookupColumns(m.columns),
      (e: Error) => setError(e.message),
    )
  }, [tables, table, draft.dataSource])

  const pick = (name: string) => {
    setTable(name)
    setSuggestion(null)
    setError(null)
    if (!name) return
    api.datasets.suggestJoin(datasetKey, draft, name).then(
      (s) => {
        setSuggestion(s)
        setKeys(s.join.keys)
        setInclude(new Set(s.fields.filter((f) => !f.hidden).map((f) => f.key)))
      },
      (e: Error) => setError(e.message),
    )
  }

  const joined = new Set([draft.base.table, ...draft.joins.map((j) => j.table)])
  const choices = tables.filter((t) => !joined.has(t.name) || t.name === editing?.table)
  const valid = keys.length > 0 && keys.every((k) => k.baseColumn && k.lookupColumn)

  const confirm = () => {
    if (editing) {
      const changed = type !== editing.type || JSON.stringify(keys) !== JSON.stringify(editing.keys)
      const join = { ...editing, keys, type, evidence: changed ? null : editing.evidence }
      onDone(replaceJoin(draft, join), join)
      return
    }
    if (!suggestion) return
    const join = { ...suggestion.join, keys, type }
    const fields = suggestion.fields.filter((f) => include.has(f.key))
    const used = new Set(fields.map((f) => f.dimension))
    const s = {
      ...suggestion,
      fields,
      dimensions: suggestion.dimensions.filter((d) => used.has(d.key)),
    }
    onDone(addJoin(draft, s, join), join)
  }

  const setKey = (i: number, patch: Partial<KeyPair>) =>
    setKeys((ks) => ks.map((k, n) => (n === i ? { ...k, ...patch } : k)))
  return (
    <BiDialog
      title={editing ? '编辑关联' : '添加关联表'}
      subtitle={editing?.table}
      className="bi-dialog-form join-dialog"
      onClose={onClose}
      action={{ label: '确定并检查', onPress: confirm, disabled: !valid }}
    >
      {!editing && (
        <div className="field">
          <span className="label">维表</span>
          <CompactTableTreePicker
            tables={choices}
            selectedTable={table}
            onSelect={pick}
            ariaLabel="维表"
          />
        </div>
      )}
      {editing?.evidence && (
        <p className="text-xs text-muted">修改键或关联方式后将按手工关联检查。</p>
      )}
      {(editing || suggestion) && (
        <>
          <fieldset>
            <legend>关联键</legend>
            {keys.length === 0 && <p className="warn">没有找到同名或主键列，请手动指定关联键。</p>}
            {keys.map((k, i) => (
              <div className="row key-row" key={i}>
                <BiSelect
                  aria-label={`主表列 ${i + 1}`}
                  wrapperClassName="flex-1 min-w-0"
                  value={k.baseColumn}
                  onChange={(e) => setKey(i, { baseColumn: e.target.value })}
                >
                  <option value="">主表列</option>
                  {baseColumns.map((c) => (
                    <option key={c.name} value={c.name}>
                      {c.name}
                    </option>
                  ))}
                </BiSelect>
                <span>=</span>
                <BiSelect
                  aria-label={`维表列 ${i + 1}`}
                  wrapperClassName="flex-1 min-w-0"
                  value={k.lookupColumn}
                  onChange={(e) => setKey(i, { lookupColumn: e.target.value })}
                >
                  <option value="">维表列</option>
                  {lookupColumns.map((c) => (
                    <option key={c.name} value={c.name}>
                      {c.name}
                      {c.primaryKey ? '（主键）' : ''}
                    </option>
                  ))}
                </BiSelect>
                <button
                  type="button"
                  className="link"
                  aria-label={`删除关联键 ${i + 1}`}
                  onClick={() => setKeys((ks) => ks.filter((_, n) => n !== i))}
                >
                  删除
                </button>
              </div>
            ))}
            <button
              type="button"
              className="link"
              onClick={() => setKeys((ks) => [...ks, { baseColumn: '', lookupColumn: '' }])}
            >
              添加关联键
            </button>
          </fieldset>
          <fieldset>
            <legend>关联方式</legend>
            <label className="bi-choice">
              <input
                type="radio"
                name="join-type"
                checked={type === 'LEFT'}
                onChange={() => setType('LEFT')}
              />
              左关联（推荐）：保留主表全部行，维表没有匹配时维度为空
            </label>
            <label className="bi-choice">
              <input
                type="radio"
                name="join-type"
                checked={type === 'INNER'}
                onChange={() => setType('INNER')}
              />
              内关联：只保留维表能匹配上的主表行
            </label>
          </fieldset>
          {suggestion && suggestion.fields.length > 0 && (
            <fieldset>
              <legend>加入数据集的维表字段</legend>
              {suggestion.fields.map((f) => (
                <label className="bi-choice" key={f.key}>
                  <input
                    type="checkbox"
                    checked={include.has(f.key)}
                    onChange={(e) =>
                      setInclude((s) => {
                        const n = new Set(s)
                        if (e.target.checked) n.add(f.key)
                        else n.delete(f.key)
                        return n
                      })
                    }
                  />
                  <span className="mono">{f.column}</span> {f.name}
                </label>
              ))}
            </fieldset>
          )}
        </>
      )}
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
    </BiDialog>
  )
}
