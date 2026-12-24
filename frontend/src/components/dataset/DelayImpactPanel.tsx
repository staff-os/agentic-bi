import { ImpactGraph } from '../ImpactGraph'
import { useState } from 'react'
import { api } from '../../lib/api'
import { dashboardLink } from '../../lib/dashboardView'
import { formatTime } from '../../lib/datasource'
import { type DelayImpact, whenLateText } from '../../lib/freshness'
import { impactNames } from '../../lib/impact'
import '../../styles/impact.css'

/** What a delay of this dataset affects, read when the steward asks for it. */
export function DelayImpactPanel({ datasetKey }: { datasetKey: string }) {
  const [impact, setImpact] = useState<DelayImpact | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const load = async () => {
    setBusy(true)
    setError(null)
    try {
      setImpact(await api.freshness.impact(datasetKey))
    } catch (e) {
      setImpact(null)
      setError(e instanceof Error ? e.message : '无法读取受影响的内容，请重试')
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="bi-impact" aria-label="延迟影响" aria-busy={busy}>
      <div className="bi-impact-head">
        <strong>延迟时受影响的内容</strong>
        <button type="button" disabled={busy} onClick={() => void load()}>
          {busy ? '读取中…' : impact ? '刷新' : '查看受影响的内容'}
        </button>
      </div>
      {error && <p role="alert">{error}</p>}
      {impact && (
        <>
          <p className="muted">
            只列出你有权查看的内容。其他人的告警、订阅和经营报告需由管理员查看。
            {!impact.complete && '部分引用无法确认，结果可能不完整。'}
          </p>
          {impact.pendingGraph && impact.pendingGraph.nodes.length > 0 && (
            <>
              <p>下图仅展示已启用的待发任务与这份数据的关系。</p>
              <ImpactGraph current={impact.pendingGraph} />
            </>
          )}
          <h4>待发送（{impact.runs.length}）</h4>
          {impact.runs.length === 0 ? (
            <p>没有使用这份数据的待发内容。</p>
          ) : (
            <table aria-label="待发送的内容">
              <thead>
                <tr>
                  <th scope="col">名称</th>
                  <th scope="col">类型</th>
                  <th scope="col">创建人</th>
                  <th scope="col">计划时间</th>
                  <th scope="col">届时仍延迟</th>
                </tr>
              </thead>
              <tbody>
                {impact.runs.map((r) => (
                  <tr key={r.id}>
                    <td>{r.name}</td>
                    <td>{impactNames[r.kind] ?? r.kind}</td>
                    <td>{r.owner}</td>
                    <td>{formatTime(r.next)}</td>
                    <td>{whenLateText(r)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
          <h4>已发布看板（{impact.dashboards.length}）</h4>
          {impact.dashboards.length === 0 ? (
            <p>没有使用这份数据的已发布看板。</p>
          ) : (
            <ul>
              {impact.dashboards.map((d) => (
                <li key={d.key}>
                  <a
                    href={dashboardLink(window.location.pathname, d.key, '')}
                    target="_blank"
                    rel="noreferrer"
                  >
                    {d.name}
                  </a>
                </li>
              ))}
            </ul>
          )}
          <h4>指标（{impact.metrics.length}）</h4>
          <p>{impact.metrics.map((m) => m.name).join('、') || '没有使用这份数据的指标。'}</p>
        </>
      )}
    </section>
  )
}
