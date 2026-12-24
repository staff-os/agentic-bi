import { useState } from 'react'
import { api } from '../lib/api'
import { dashboardLink } from '../lib/dashboardView'
import { formatTime } from '../lib/datasource'
import {
  groupImpact,
  impactNames,
  type ImpactPreview,
  type ImpactResult,
  type ImpactTarget,
} from '../lib/impact'
import '../styles/impact.css'

/** 仅在评审人主动展开时读取已保存版本，不影响原有的发布检查。 */
export function ImpactPanel({ target }: { target: ImpactTarget }) {
  const [preview, setPreview] = useState<ImpactPreview>()
  const [results, setResults] = useState<Record<string, ImpactResult>>({})
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [page, setPage] = useState(0)
  const pageSize = 20
  const items = preview?.items.slice(page * pageSize, (page + 1) * pageSize) ?? []

  async function run(ids?: string[]) {
    setBusy(true)
    setError('')
    try {
      if (ids && preview) {
        const response = await api.impact.validate(target, preview.previewId, ids)
        setResults((prev) => ({ ...prev, ...Object.fromEntries(response.map((r) => [r.id, r])) }))
      } else {
        setResults({})
        setPreview(undefined)
        setPage(0)
        setPreview(await api.impact.preview(target))
      }
    } catch (e) {
      setPreview(undefined)
      setResults({})
      setError(e instanceof Error ? e.message : '无法核验影响范围，请重试')
    } finally {
      setBusy(false)
    }
  }

  return (
    <section className="bi-impact" aria-label="影响范围" aria-busy={busy}>
      <div className="bi-impact-head">
        <strong>影响范围</strong>
        <button type="button" disabled={busy} onClick={() => void run()}>
          {busy ? '核验中…' : preview ? '刷新影响范围' : '查看影响范围'}
        </button>
      </div>
      {error && <p role="alert">{error}</p>}
      {preview && (
        <>
          <p className="muted">
            语义版本 {preview.modelVersion} · {preview.engine === 'neo4j' ? 'Neo4j' : '本地'} ·{' '}
            {formatTime(new Date(preview.checkedAt).toISOString())}
          </p>
          {!preview.complete && (
            <p role="status">
              {preview.reason ? preview.reason + '，已转为本地检查。' : ''}
              仅展示已核验引用，结果可能不完整。
            </p>
          )}
          {preview.items.length === 0 ? (
            <p>当前可见范围内未找到已确认的引用。</p>
          ) : (
            <>
              <div className="bi-impact-head">
                <span>共 {preview.items.length} 项，按当前权限检查，不执行取数</span>
                <button
                  type="button"
                  disabled={busy}
                  onClick={() => void run(items.map((i) => i.id))}
                >
                  试编译本页
                </button>
              </div>
              {groupImpact(items).map(([kind, group]) => (
                <div key={kind}>
                  <h4>
                    {impactNames[kind] ?? kind}（{group.length}）
                  </h4>
                  {group.map((item) => (
                    <details key={item.id}>
                      <summary>
                        {item.name} · {item.paths.length} 条路径
                        {results[item.id] && (
                          <span data-result={results[item.id]?.state}>
                            {' '}
                            · {results[item.id]?.detail}
                          </span>
                        )}
                      </summary>
                      {item.paths.map((path) => (
                        <p key={path}>{path}</p>
                      ))}
                      <div className="bi-impact-head">
                        <button type="button" disabled={busy} onClick={() => void run([item.id])}>
                          单项试编译
                        </button>
                        {kind === 'dashboard' && (
                          <a
                            href={dashboardLink(window.location.pathname, item.key, '')}
                            target="_blank"
                            rel="noreferrer"
                          >
                            打开看板
                          </a>
                        )}
                      </div>
                    </details>
                  ))}
                </div>
              ))}
              {preview.items.length > pageSize && (
                <div className="bi-impact-head">
                  <button
                    type="button"
                    disabled={busy || page === 0}
                    onClick={() => setPage(page - 1)}
                  >
                    上一页
                  </button>
                  <span>第 {page + 1} 页</span>
                  <button
                    type="button"
                    disabled={busy || (page + 1) * pageSize >= preview.items.length}
                    onClick={() => setPage(page + 1)}
                  >
                    下一页
                  </button>
                </div>
              )}
              <span role="status" className="sr-only">
                已核验 {Object.keys(results).length} 项
              </span>
            </>
          )}
        </>
      )}
    </section>
  )
}
