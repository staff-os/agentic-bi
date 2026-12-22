import { CheckCircle2, Code2, Play, Table2 } from 'lucide-react'
import { useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import { uniqueKey, type CreateRequest, type Options, type SqlCheckResult } from '../../lib/dataset'
import type { TableSummary } from '../../lib/datasource'
import { Field } from '../Field'
import { BiSelect } from '../ui'
import { SimilarTablesHint } from './SimilarTablesHint'
import { TableTreePicker } from './TableTreePicker'

type Errors = Partial<Record<keyof CreateRequest, string>>
type BaseMode = 'table' | 'sql'

const KEY = /^[a-z][a-z0-9_]{1,39}$/

const ROLE_TEXT: Record<string, string> = {
  TIME: '时间',
  DIMENSION: '维度',
  MEASURE: '度量',
  IDENTIFIER: '标识',
}

/** A dataset key suggested from the table name, without the warehouse layer prefix. */
const keyFor = (table: string) => uniqueKey(table.replace(/^(fct|fact|dwd|dws|ads)_/, ''), [])

/** One-step create: pick a source and either a fact table or a custom read-only SELECT SQL. */
export function DatasetCreate({
  options,
  preset,
  onCancel,
  onCreated,
}: {
  options: Options
  preset: { dataSource: string; table: string } | null
  onCancel: () => void
  onCreated: (key: string) => void
}) {
  const [mode, setMode] = useState<BaseMode>('table')
  const [form, setForm] = useState<CreateRequest>({
    key: '',
    name: '',
    description: '',
    domain: options.domains[0]?.key ?? '',
    dataSource:
      preset && options.dataSources.some((s) => s.key === preset.dataSource)
        ? preset.dataSource
        : (options.dataSources[0]?.key ?? ''),
    table: preset?.table ?? '',
    sql: '',
    ...(preset ? { key: keyFor(preset.table) } : {}),
  })
  const [keyTouched, setKeyTouched] = useState(false)
  const [selectedSchema, setSelectedSchema] = useState<string | null>(null)
  const [tables, setTables] = useState<TableSummary[] | null>(null)
  const [q, setQ] = useState('')
  const [sqlCheck, setSqlCheck] = useState<SqlCheckResult | null>(null)
  const [sqlChecking, setSqlChecking] = useState(false)
  const [sqlError, setSqlError] = useState<string | null>(null)
  const [errors, setErrors] = useState<Errors>({})
  const [failure, setFailure] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    if (!form.dataSource) return
    let live = true
    api.dataSources.tables(form.dataSource).then(
      (t) => live && setTables(t),
      (e: Error) => live && setFailure(e.message),
    )
    return () => {
      live = false
    }
  }, [form.dataSource])

  const set = <K extends keyof CreateRequest>(k: K, v: CreateRequest[K]) =>
    setForm((f) => ({ ...f, [k]: v }))

  const picked = tables?.find(
    (t) => t.name === form.table && (selectedSchema === null || t.schema === selectedSchema),
  )

  const pickTable = (table: TableSummary) => {
    setSelectedSchema(table.schema)
    setErrors((prev) => (prev.table ? { ...prev, table: undefined } : prev))
    setForm((f) => ({
      ...f,
      table: table.name,
      key: keyTouched ? f.key : keyFor(table.name),
    }))
  }

  const runSqlCheck = async () => {
    const sqlText = (form.sql ?? '').trim()
    if (!form.dataSource) {
      setErrors((prev) => ({ ...prev, dataSource: '请选择数据源' }))
      return
    }
    if (!sqlText) {
      setErrors((prev) => ({ ...prev, sql: '请填写 SELECT SQL 查询' }))
      return
    }
    setSqlChecking(true)
    setSqlError(null)
    setErrors((prev) => ({ ...prev, sql: undefined }))
    try {
      const res = await api.datasets.checkSql(form.dataSource, sqlText)
      setSqlCheck(res)
    } catch (err) {
      setSqlCheck(null)
      setSqlError(err instanceof Error ? err.message : String(err))
    } finally {
      setSqlChecking(false)
    }
  }

  const create = async () => {
    const e: Errors = {}
    if (!form.name.trim()) e.name = '请填写数据集名称'
    if (!KEY.test(form.key)) e.key = '标识为 2–40 位小写字母、数字或下划线，以字母开头'
    if (!form.domain) e.domain = '请选择业务域'
    if (!form.dataSource) e.dataSource = '请选择数据源'
    if (mode === 'table') {
      if (!form.table) e.table = '请选择主表'
    } else if (!(form.sql ?? '').trim()) {
      e.sql = '请填写自定义 SELECT SQL'
    }
    setErrors(e)
    if (Object.keys(e).length) return
    setBusy(true)
    setFailure(null)
    try {
      const payload: CreateRequest =
        mode === 'sql'
          ? {
              ...form,
              name: form.name.trim(),
              table: '',
              sql: (form.sql ?? '').trim(),
            }
          : {
              ...form,
              name: form.name.trim(),
              sql: null,
            }
      await api.datasets.create(payload)
      onCreated(form.key)
    } catch (err) {
      if (err instanceof ApiError && typeof err.details.field === 'string') {
        setErrors({ [err.details.field]: err.message })
      } else {
        setFailure(err instanceof Error ? err.message : String(err))
      }
    } finally {
      setBusy(false)
    }
  }

  return (
    <>
      <button type="button" className="link back" onClick={onCancel}>
        ← 数据集
      </button>
      <h2>新建数据集</h2>
      {options.dataSources.length === 0 ? (
        <p className="empty">没有可用的数据源。请先在「数据源」中接入数据库并通过连接测试。</p>
      ) : (
        <form
          aria-label="新建数据集"
          className="create-dataset"
          onSubmit={(ev) => {
            ev.preventDefault()
            void create()
          }}
        >
          <fieldset>
            <legend>选择主表</legend>
            <p className="muted">
              主表是数据集的事实表，每行是一条业务记录（如一笔订单、一天的流量），度量字段来自主表。
            </p>
            <div className="bi-source-mode-row">
              <span className="bi-source-mode-label">主表来源</span>
              <div className="bi-choice-group" role="radiogroup" aria-label="主表来源">
                <label className="bi-choice">
                  <input
                    type="radio"
                    name="base-mode"
                    value="table"
                    checked={mode === 'table'}
                    onChange={() => {
                      setMode('table')
                      setErrors((prev) => ({ ...prev, sql: undefined }))
                    }}
                  />
                  <Table2 size={14} aria-hidden="true" />
                  <span>选择表</span>
                </label>
                <label className="bi-choice">
                  <input
                    type="radio"
                    name="base-mode"
                    value="sql"
                    checked={mode === 'sql'}
                    onChange={() => {
                      setMode('sql')
                      setErrors((prev) => ({ ...prev, table: undefined }))
                    }}
                  />
                  <Code2 size={14} aria-hidden="true" />
                  <span>写 SQL</span>
                </label>
              </div>
            </div>

            <div className="row">
              <Field label="数据源" error={errors.dataSource}>
                {(id, d) => (
                  <BiSelect
                    id={id}
                    aria-describedby={d}
                    wrapperClassName="w-full"
                    value={form.dataSource}
                    onChange={(e) => {
                      setTables(null)
                      setSelectedSchema(null)
                      setQ('')
                      setSqlCheck(null)
                      setSqlError(null)
                      setErrors((prev) => ({ ...prev, table: undefined, sql: undefined }))
                      setForm((f) => ({ ...f, dataSource: e.target.value, table: '' }))
                    }}
                  >
                    {options.dataSources.map((s) => (
                      <option key={s.key} value={s.key}>
                        {s.name}（{s.type}）
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              {mode === 'table' && (
                <Field label="搜索表">
                  {(id) => (
                    <input
                      id={id}
                      type="search"
                      placeholder="表名、Schema 或注释"
                      value={q}
                      onChange={(e) => setQ(e.target.value)}
                    />
                  )}
                </Field>
              )}
            </div>

            {mode === 'table' && (
              <>
                {tables === null && <p role="status">加载表…</p>}
                {tables?.length === 0 && (
                  <p className="empty">这个数据源还没有同步到表，请先在数据源详情中同步元数据。</p>
                )}
                {tables && tables.length > 0 && (
                  <TableTreePicker
                    key={form.dataSource}
                    dataSourceKey={form.dataSource}
                    tables={tables}
                    query={q}
                    onClearQuery={() => setQ('')}
                    selectedTable={form.table}
                    selectedSchema={selectedSchema}
                    onSelect={pickTable}
                  />
                )}
                {picked && (
                  <SimilarTablesHint
                    dataSource={form.dataSource}
                    schema={picked.schema}
                    table={picked.name}
                  />
                )}
                {errors.table && <p className="error">{errors.table}</p>}
              </>
            )}

            {mode === 'sql' && (
              <div className="bi-sql-base-box">
                <Field
                  label="主表 SQL"
                  error={errors.sql}
                  hint="仅支持一条只读 SELECT 语句（可使用 WITH / UNION），且只能引用当前数据源已同步的表；表达式列请用 AS 指定英文别名。"
                >
                  {(id, d) => (
                    <textarea
                      id={id}
                      aria-describedby={d}
                      className="mono bi-sql-textarea"
                      rows={6}
                      placeholder={
                        'SELECT dt, region_code, channel, SUM(page_view) AS pv_sum\nFROM fct_traffic_di\nGROUP BY dt, region_code, channel'
                      }
                      value={form.sql ?? ''}
                      onChange={(e) => {
                        set('sql', e.target.value)
                        setSqlCheck(null)
                        setSqlError(null)
                        setErrors((prev) => (prev.sql ? { ...prev, sql: undefined } : prev))
                      }}
                    />
                  )}
                </Field>
                <div className="bi-sql-actions">
                  <button
                    type="button"
                    disabled={sqlChecking || !(form.sql ?? '').trim()}
                    onClick={() => void runSqlCheck()}
                  >
                    <Play size={13} aria-hidden="true" />
                    {sqlChecking ? '检查中…' : '检查 SQL'}
                  </button>
                  {sqlCheck && (
                    <span className="bi-sql-ok" role="status">
                      <CheckCircle2 size={14} aria-hidden="true" />
                      <span>
                        检查通过 · 共 <strong className="bi-num">{sqlCheck.columns.length}</strong>{' '}
                        列 · 示例 <strong className="bi-num">{sqlCheck.rows.length}</strong> 行
                      </span>
                    </span>
                  )}
                </div>
                {sqlError && (
                  <p role="alert" className="error">
                    {sqlError}
                  </p>
                )}
                {sqlCheck && (
                  <div className="bi-sql-result">
                    <div className="bi-sql-cols">
                      {sqlCheck.columns.map((c) => (
                        <span key={c.name} className="bi-sql-col-chip">
                          <span className="mono">{c.name}</span>
                          <span className="muted">
                            {ROLE_TEXT[c.role] ?? c.role} · {c.dataType}
                          </span>
                        </span>
                      ))}
                    </div>
                    {sqlCheck.rows.length > 0 && (
                      <div className="bi-sql-preview-scroll">
                        <table className="bi-preview-table" aria-label="SQL 示例数据">
                          <thead>
                            <tr>
                              {sqlCheck.columns.map((c) => (
                                <th scope="col" key={c.name} className="mono">
                                  {c.name}
                                </th>
                              ))}
                            </tr>
                          </thead>
                          <tbody>
                            {sqlCheck.rows.map((row, idx) => (
                              <tr key={idx}>
                                {row.map((cell, ci) => (
                                  <td key={ci} className="bi-num">
                                    {cell === null || cell === undefined ? (
                                      <span className="muted">NULL</span>
                                    ) : (
                                      String(cell)
                                    )}
                                  </td>
                                ))}
                              </tr>
                            ))}
                          </tbody>
                        </table>
                      </div>
                    )}
                  </div>
                )}
              </div>
            )}
          </fieldset>
          <fieldset>
            <legend>基本信息</legend>
            <div className="row">
              <Field label="名称" error={errors.name}>
                {(id, d) => (
                  <input
                    id={id}
                    aria-describedby={d}
                    placeholder="例如：流量明细"
                    value={form.name}
                    onChange={(e) => set('name', e.target.value)}
                  />
                )}
              </Field>
              <Field
                label="标识"
                error={errors.key}
                hint="创建后不可修改，指标口径通过它引用数据集"
              >
                {(id, d) => (
                  <input
                    id={id}
                    aria-describedby={d}
                    className="mono"
                    value={form.key}
                    onChange={(e) => {
                      setKeyTouched(true)
                      set('key', e.target.value)
                    }}
                  />
                )}
              </Field>
            </div>
            <div className="row">
              <Field label="业务域" error={errors.domain}>
                {(id, d) => (
                  <BiSelect
                    id={id}
                    aria-describedby={d}
                    wrapperClassName="w-full"
                    value={form.domain}
                    onChange={(e) => set('domain', e.target.value)}
                  >
                    {options.domains.map((x) => (
                      <option key={x.key} value={x.key}>
                        {x.name}
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
              <Field label="描述">
                {(id) => (
                  <input
                    id={id}
                    placeholder="数据内容、口径来源等，可选"
                    value={form.description}
                    onChange={(e) => set('description', e.target.value)}
                  />
                )}
              </Field>
            </div>
          </fieldset>
          {failure && (
            <p role="alert" className="error">
              {failure}
            </p>
          )}
          <div className="actions">
            <button type="submit" className="primary" disabled={busy}>
              {busy ? '创建中…' : '创建并开始建模'}
            </button>
            <button type="button" onClick={onCancel}>
              取消
            </button>
          </div>
          <p className="muted">
            创建后平台会根据字段类型和注释识别时间、维度、度量和标识字段，你可以在编辑器中调整。
          </p>
        </form>
      )}
    </>
  )
}
