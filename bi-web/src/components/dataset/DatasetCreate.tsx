import { useEffect, useState } from 'react'
import { ApiError, api } from '../../lib/api'
import { uniqueKey, type CreateRequest, type Options } from '../../lib/dataset'
import type { TableSummary } from '../../lib/datasource'
import { Field } from '../Field'

type Errors = Partial<Record<keyof CreateRequest, string>>

const KEY = /^[a-z][a-z0-9_]{1,39}$/

/** A dataset key suggested from the table name, without the warehouse layer prefix. */
const keyFor = (table: string) => uniqueKey(table.replace(/^(fct|fact|dwd|dws|ads)_/, ''), [])

/** One-step create: pick a source and its fact table; fields, dimensions and joins come next. */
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
    ...(preset ? { key: keyFor(preset.table) } : {}),
  })
  const [keyTouched, setKeyTouched] = useState(false)
  const [tables, setTables] = useState<TableSummary[] | null>(null)
  const [q, setQ] = useState('')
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

  const pickTable = (name: string) => {
    setForm((f) => ({
      ...f,
      table: name,
      key: keyTouched ? f.key : keyFor(name),
    }))
  }

  const create = async () => {
    const e: Errors = {}
    if (!form.name.trim()) e.name = '请填写数据集名称'
    if (!KEY.test(form.key)) e.key = '标识为 2–40 位小写字母、数字或下划线，以字母开头'
    if (!form.domain) e.domain = '请选择业务域'
    if (!form.dataSource) e.dataSource = '请选择数据源'
    if (!form.table) e.table = '请选择主表'
    setErrors(e)
    if (Object.keys(e).length) return
    setBusy(true)
    setFailure(null)
    try {
      await api.datasets.create({ ...form, name: form.name.trim() })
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

  const needle = q.trim().toLowerCase()
  const shown = (tables ?? []).filter(
    (t) => !needle || t.name.toLowerCase().includes(needle) || (t.remarks ?? '').includes(q.trim()),
  )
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
            <div className="row">
              <Field label="数据源" error={errors.dataSource}>
                {(id, d) => (
                  <select
                    id={id}
                    aria-describedby={d}
                    value={form.dataSource}
                    onChange={(e) => {
                      setTables(null)
                      setForm((f) => ({ ...f, dataSource: e.target.value, table: '' }))
                    }}
                  >
                    {options.dataSources.map((s) => (
                      <option key={s.key} value={s.key}>
                        {s.name}（{s.type}）
                      </option>
                    ))}
                  </select>
                )}
              </Field>
              <Field label="搜索表">
                {(id) => (
                  <input
                    id={id}
                    type="search"
                    placeholder="表名或注释"
                    value={q}
                    onChange={(e) => setQ(e.target.value)}
                  />
                )}
              </Field>
            </div>
            {tables === null && <p role="status">加载表…</p>}
            {tables?.length === 0 && (
              <p className="empty">这个数据源还没有同步到表，请先在数据源详情中同步元数据。</p>
            )}
            {shown.length > 0 && (
              <div className="table-picker" role="radiogroup" aria-label="主表">
                {shown.map((t) => (
                  <label
                    key={`${t.schema}.${t.name}`}
                    className={form.table === t.name ? 'picked' : ''}
                  >
                    <input
                      type="radio"
                      name="table"
                      value={t.name}
                      checked={form.table === t.name}
                      onChange={() => pickTable(t.name)}
                    />
                    <span className="mono">{t.name}</span>
                    <span className="muted">
                      {t.remarks || '无注释'} · {t.columnCount} 列
                    </span>
                  </label>
                ))}
              </div>
            )}
            {errors.table && <p className="error">{errors.table}</p>}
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
                  <select
                    id={id}
                    aria-describedby={d}
                    value={form.domain}
                    onChange={(e) => set('domain', e.target.value)}
                  >
                    {options.domains.map((x) => (
                      <option key={x.key} value={x.key}>
                        {x.name}
                      </option>
                    ))}
                  </select>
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
