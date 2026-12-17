import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { FieldPanel } from '../../lib/analysis'
import type { PinnedDataset } from '../../lib/workspace'

/** Metrics shown on a card before 等. */
const SHOWN = 6

/** The datasets I can ask about, each with its metrics and dimensions, and a way to ask. */
export function MyData({ onAsk }: { onAsk: (d: PinnedDataset) => void }) {
  const [panel, setPanel] = useState<FieldPanel | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    api.analysis.fields().then(setPanel, (e: Error) => setError(e.message))
  }, [])

  return (
    <main className="my-data">
      <h2>我的数据</h2>
      <p className="muted">这些是你有权限提问的数据。选一份去提问，问题只在这份数据里找指标。</p>
      {error && <p role="alert">{error}</p>}
      {panel && panel.datasets.length === 0 && <p>还没有可以提问的数据。</p>}
      <ul className="data-cards">
        {panel?.datasets.map((d) => {
          const metrics = panel.metrics.filter((m) => m.datasets.includes(d.key))
          const dims = panel.dimensions.filter((x) => x.datasets.includes(d.key))
          return (
            <li key={d.key}>
              <article className="data-card" aria-label={d.name}>
                <h3>{d.name}</h3>
                <p className="muted">
                  {metrics[0]?.domainName ?? d.domain} · {metrics.length} 个指标 · {dims.length}{' '}
                  个维度
                </p>
                <p>
                  <span className="muted">指标：</span>
                  {metrics.length === 0
                    ? '暂无'
                    : metrics
                        .slice(0, SHOWN)
                        .map((m) => m.name)
                        .join('、') + (metrics.length > SHOWN ? ' 等' : '')}
                </p>
                <p>
                  <span className="muted">维度：</span>
                  {dims.map((x) => x.name).join('、') || '暂无'}
                </p>
                <button type="button" onClick={() => onAsk({ key: d.key, name: d.name })}>
                  去提问
                </button>
              </article>
            </li>
          )
        })}
      </ul>
    </main>
  )
}
