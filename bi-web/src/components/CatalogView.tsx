import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import type { Catalog } from '../lib/types'

/** Metrics and dimensions the user may see, with their default calibers. */
export function CatalogView() {
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.catalog().then(setCatalog, (e: Error) => setError(e.message))
  }, [])
  if (error) return <p role="alert">{error}</p>
  if (!catalog) return <p role="status">加载中…</p>
  return (
    <main className="catalog">
      <h2>指标目录</h2>
      <table aria-label="指标">
        <thead>
          <tr>
            <th scope="col">指标</th>
            <th scope="col">说明</th>
            <th scope="col">同义词</th>
            <th scope="col">默认口径</th>
          </tr>
        </thead>
        <tbody>
          {catalog.metrics.map((m) => (
            <tr key={m.key}>
              <td>
                {m.name} <code>{m.key}</code>
              </td>
              <td>{m.description}</td>
              <td>{m.synonyms.join('、')}</td>
              <td>
                <code>{m.defaultCaliber}</code>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
      <h2>维度</h2>
      <ul>
        {catalog.dimensions.map((d) => (
          <li key={d.key}>
            {d.name}：{d.values.slice(0, 12).join('、')}
          </li>
        ))}
      </ul>
    </main>
  )
}
