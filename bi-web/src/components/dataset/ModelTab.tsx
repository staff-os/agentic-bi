import { CheckCircle2, Code2, Play } from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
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
  type JoinCheck,
  type JoinSpec,
  type JoinSuggestion,
  type JoinType,
  type KeyPair,
  type SqlCheckResult,
} from '../../lib/dataset'
import type { JoinOption } from '../../lib/datasetAssist'
import type { Column, TableSummary } from '../../lib/datasource'
import { BiSelect } from '../ui'
import type { EditorContext } from './DatasetEditor'
import { JoinRecommendations } from './JoinRecommendations'
import { SimilarTablesHint } from './SimilarTablesHint'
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

export function ModelTab({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly, datasetKey } = ctx
  const [checks, setChecks] = useState<Record<string, JoinCheck | 'running'>>({})
  const [dialog, setDialog] = useState<{
    editing: JoinSpec | null
    option?: JoinOption
  } | null>(null)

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
      <StarDiagram ctx={ctx} />
      {isSqlBase(draft.base) && <SqlBasePanel ctx={ctx} />}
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
                  </td>
                  <td>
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
                    <td className="row-actions">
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
      {!readOnly && (
        <JoinRecommendations
          datasetKey={datasetKey}
          draft={draft}
          onUse={(option) => setDialog({ editing: null, option })}
        />
      )}
      {dialog && (
        <JoinDialog
          ctx={ctx}
          editing={dialog.editing}
          option={dialog.option}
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
  option,
  onClose,
  onDone,
}: {
  ctx: EditorContext
  editing: JoinSpec | null
  /** Starts from a recommended join. */
  option?: JoinOption
  onClose: () => void
  onDone: (next: ReturnType<typeof addJoin>, join: JoinSpec) => void
}) {
  const { draft, datasetKey } = ctx
  const ref = useRef<HTMLDialogElement>(null)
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
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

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

  const pick = (name: string, recommended?: KeyPair[]) => {
    setTable(name)
    setSuggestion(null)
    setError(null)
    if (!name) return
    api.datasets.suggestJoin(datasetKey, draft, name).then(
      (s) => {
        setSuggestion(s)
        setKeys(recommended ?? s.join.keys)
        setInclude(new Set(s.fields.filter((f) => !f.hidden).map((f) => f.key)))
      },
      (e: Error) => setError(e.message),
    )
  }

  const pairOf = (o: JoinOption): KeyPair[] => [
    { baseColumn: o.baseColumn, lookupColumn: o.lookupColumn },
  ]
  const started = useRef(false)
  useEffect(() => {
    if (!option || started.current) return
    started.current = true
    pick(option.table, pairOf(option))
  })
  const picked = tables.find((t) => t.name === table)

  const joined = new Set([draft.base.table, ...draft.joins.map((j) => j.table)])
  const choices = tables.filter((t) => !joined.has(t.name) || t.name === editing?.table)
  const valid = keys.length > 0 && keys.every((k) => k.baseColumn && k.lookupColumn)

  const confirm = () => {
    if (editing) {
      const join = { ...editing, keys, type }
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
    <dialog
      ref={ref}
      className="join-dialog"
      aria-label={editing ? '编辑关联' : '添加关联表'}
      onClose={onClose}
    >
      <h3>{editing ? `编辑关联 ${editing.table}` : '添加关联表'}</h3>
      <div className="bi-dialog-body">
        {!editing && (
          <div className="field">
            <span className="label">维表</span>
            <CompactTableTreePicker
              tables={choices}
              selectedTable={table}
              onSelect={(name) => pick(name)}
              ariaLabel="维表"
            />
          </div>
        )}
        {!editing && picked && (
          <SimilarTablesHint
            dataSource={draft.dataSource}
            schema={picked.schema}
            table={picked.name}
          />
        )}
        {(editing || suggestion) && (
          <>
            <fieldset>
              <legend>关联键</legend>
              {keys.length === 0 && (
                <>
                  <p className="warn">没有找到同名或主键列，可以按取值查找，或手动指定关联键。</p>
                  <JoinRecommendations
                    key={table}
                    datasetKey={datasetKey}
                    draft={draft}
                    table={table}
                    onUse={(o) => setKeys(pairOf(o))}
                  />
                </>
              )}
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
        <div className="actions">
          <button type="button" className="primary" disabled={!valid} onClick={confirm}>
            确定并检查
          </button>
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
        </div>
      </div>
    </dialog>
  )
}
