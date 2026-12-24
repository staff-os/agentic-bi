import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { TablePreview } from '../../lib/datasource'
import {
  ACCESS_LABEL,
  attrsLabel,
  clearanceLabel,
  type DatasetPermissionSummary,
  type DatasetPermissions,
  type PermissionExplanation,
  type PermissionUser,
} from '../../lib/permissions'
import type { QueryResult } from '../../lib/types'
import { ResultTable } from '../ResultTable'

/** What one user sees in one dataset: the rules that apply, columns, and sample data as them. */
export function PreviewTab({
  users,
  datasets,
  user,
  dataset,
  onPick,
}: {
  users: PermissionUser[]
  datasets: DatasetPermissionSummary[]
  user: string
  dataset: string
  onPick: (user: string, dataset: string) => void
}) {
  const [explained, setExplained] = useState<PermissionExplanation | null>(null)
  const [settings, setSettings] = useState<DatasetPermissions | null>(null)
  const [metric, setMetric] = useState('')
  const [dimension, setDimension] = useState('')
  const [result, setResult] = useState<QueryResult | null>(null)
  const [rows, setRows] = useState<TablePreview | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  useEffect(() => {
    if (!user || !dataset) return
    let live = true
    Promise.all([api.permissions.explain(user, dataset), api.permissions.dataset(dataset)]).then(
      ([e, d]) => {
        if (!live) return
        setExplained(e)
        setSettings(d)
        setMetric(d.metrics[0]?.key ?? '')
        setDimension(d.fields.find((f) => f.filterable)?.key ?? '')
        setResult(null)
        setRows(null)
        setError(null)
      },
      (e: Error) => live && setError(e.message),
    )
    return () => {
      live = false
    }
  }, [user, dataset])

  const run = async (what: 'query' | 'rows') => {
    setBusy(true)
    setError(null)
    try {
      if (what === 'query') {
        setResult(await api.permissions.previewQuery({ user, dataset, metric, dimension }))
      } else {
        setRows(await api.permissions.previewRows({ user, dataset }))
      }
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  const shown = explained && explained.user.userId === user && explained.dataset === dataset
  return (
    <div className="preview-tab">
      <div className="target-row">
        <label>
          用户{' '}
          <select value={user} onChange={(e) => onPick(e.target.value, dataset)}>
            <option value="">请选择</option>
            {users.map((u) => (
              <option key={u.userId} value={u.userId}>
                {u.name}（{u.userId}）
              </option>
            ))}
          </select>
        </label>
        <label>
          数据集{' '}
          <select value={dataset} onChange={(e) => onPick(user, e.target.value)}>
            <option value="">请选择</option>
            {datasets.map((d) => (
              <option key={d.key} value={d.key}>
                {d.name}
              </option>
            ))}
          </select>
        </label>
      </div>
      {(!user || !dataset) && (
        <p className="empty">选择一个用户和一个数据集，查看他在该数据集里能看到什么。</p>
      )}
      {error && <p role="alert">{error}</p>}
      {user && dataset && !shown && !error && <p role="status">加载中…</p>}
      {shown && settings && (
        <>
          <section className="perm-block" aria-labelledby="pv-who">
            <h3 id="pv-who">
              {explained.user.name}（{explained.user.userId}）
            </h3>
            <p>
              属性：{attrsLabel(explained.user.attrs)} · 密级{' '}
              {clearanceLabel(explained.user.clearance)}
            </p>
          </section>
          <section className="perm-block" aria-labelledby="pv-rows">
            <h3 id="pv-rows">行权限</h3>
            <ul className="plain explain-list" aria-label="行权限说明">
              {explained.rows.map((r, i) => (
                <li key={i} className={r.restricts ? 'restricts' : undefined}>
                  {r.text}
                </li>
              ))}
            </ul>
          </section>
          <section className="perm-block" aria-labelledby="pv-cols">
            <h3 id="pv-cols">列权限</h3>
            <table className="grid" aria-label="字段可见性">
              <thead>
                <tr>
                  <th scope="col">字段</th>
                  <th scope="col">敏感级别</th>
                  <th scope="col">可见性</th>
                </tr>
              </thead>
              <tbody>
                {explained.columns.map((c) => (
                  <tr key={c.field}>
                    <td>{c.label}</td>
                    <td>{c.sensitivity}</td>
                    <td>
                      <span className={`badge access-${c.access}`}>{ACCESS_LABEL[c.access]}</span>
                      {c.mask && <span className="muted small"> {c.mask}</span>}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </section>
          <section className="perm-block" aria-labelledby="pv-export">
            <h3 id="pv-export">导出</h3>
            <p>{explained.export}</p>
          </section>
          <section className="perm-block" aria-labelledby="pv-data">
            <h3 id="pv-data">以该用户身份查看数据</h3>
            <div className="target-row">
              <label>
                指标{' '}
                <select value={metric} onChange={(e) => setMetric(e.target.value)}>
                  {settings.metrics.map((m) => (
                    <option key={m.key} value={m.key}>
                      {m.name}
                    </option>
                  ))}
                </select>
              </label>
              <label>
                按{' '}
                <select value={dimension} onChange={(e) => setDimension(e.target.value)}>
                  <option value="">不分组</option>
                  {settings.fields
                    .filter((f) => f.filterable)
                    .map((f) => (
                      <option key={f.key} value={f.key}>
                        {f.label}
                      </option>
                    ))}
                </select>
              </label>
              <button
                type="button"
                className="primary"
                disabled={busy || !metric}
                onClick={() => void run('query')}
              >
                查询近 30 天
              </button>
              <button type="button" disabled={busy} onClick={() => void run('rows')}>
                预览明细
              </button>
            </div>
            <p className="muted small">预览不使用缓存，并记录在审计日志中。</p>
            {result && <ResultTable result={result} />}
            {rows && (
              <div className="preview">
                <p className="muted">前 {rows.rows.length} 行</p>
                {rows.masked.length > 0 && <p className="note">已脱敏：{rows.masked.join('、')}</p>}
                <div className="preview-rows">
                  <table aria-label="明细预览" className="grid">
                    <thead>
                      <tr>
                        {rows.columns.map((c) => (
                          <th scope="col" key={c}>
                            {c}
                          </th>
                        ))}
                      </tr>
                    </thead>
                    <tbody>
                      {rows.rows.map((row, i) => (
                        <tr key={i}>
                          {row.map((v, j) => (
                            <td key={j}>
                              {v === null ? <span className="muted">NULL</span> : String(v)}
                            </td>
                          ))}
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              </div>
            )}
          </section>
        </>
      )}
    </div>
  )
}
