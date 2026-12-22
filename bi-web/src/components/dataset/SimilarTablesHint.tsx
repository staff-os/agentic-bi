import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { columnsText, sizeText, type SimilarTables } from '../../lib/datasetAssist'

/** Warns that other tables look like the chosen one. Silent when there are none. */
export function SimilarTablesHint({
  dataSource,
  schema,
  table,
}: {
  dataSource: string
  schema: string
  table: string
}) {
  const id = `${dataSource}/${schema}/${table}`
  const [loaded, setLoaded] = useState<{ id: string; found: SimilarTables } | null>(null)
  useEffect(() => {
    let live = true
    api.datasets.similarTables(dataSource, schema, table).then(
      (found) => live && setLoaded({ id, found }),
      // 只是提示，读取失败不影响选表。
      () => undefined,
    )
    return () => {
      live = false
    }
  }, [id, dataSource, schema, table])

  const found = loaded?.id === id ? loaded.found : null
  if (!found || found.tables.length === 0) return null
  return (
    <section className="bi-similar" aria-label="相似的表">
      <p className={found.copy ? 'warn' : 'note'} role="status">
        {found.copy
          ? `${table} 看起来是备份、历史或某一天的表，请确认是否应该选原表。`
          : `有 ${found.total} 张表和 ${table} 相似，请确认选的是正在使用的那张。`}
      </p>
      <div className="bi-table-wrap">
        <table aria-label="相似表对比" className="grid compact">
          <thead>
            <tr>
              <th scope="col">表</th>
              <th scope="col">规模</th>
              <th scope="col">多出的列</th>
              <th scope="col">缺少的列</th>
            </tr>
          </thead>
          <tbody>
            <tr>
              <td>
                <span className="mono">{table}</span> <span className="muted">（当前）</span>
              </td>
              <td className="bi-num">{sizeText(found)}</td>
              <td>—</td>
              <td>—</td>
            </tr>
            {found.tables.map((t) => (
              <tr key={`${t.schema}.${t.name}`}>
                <td>
                  <span className="mono">{t.name}</span>
                  {t.remarks && <div className="muted">{t.remarks}</div>}
                </td>
                <td className="bi-num">{sizeText(t)}</td>
                <td className="mono">{columnsText(t.extra)}</td>
                <td className="mono">{columnsText(t.missing)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}
