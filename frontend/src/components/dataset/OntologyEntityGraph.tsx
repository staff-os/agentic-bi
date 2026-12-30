import { useState } from 'react'
import { CARDINALITIES, TIME_MODES, referenced, type Asset, type Catalog } from '../../lib/ontology'

type AttrTab = 'base' | 'extended' | 'graph'

interface RelatedEdge {
  relation: Asset
  direction: 'out' | 'in'
  peer: Asset
}

/** 业务实体「基础属性 / 扩展属性 / 关系图谱」三视图，严格限定在当前租户可见的已发布本体目录内。 */
export function OntologyEntityGraph({ asset, catalog }: { asset: Asset; catalog: Catalog }) {
  const [tab, setTab] = useState<AttrTab>('base')

  const edges: RelatedEdge[] = []
  for (const candidate of catalog.assets) {
    if (candidate.kind !== 'RELATION' || !candidate.relation) continue
    const src = referenced(catalog.assets, candidate.relation.source)
    const dst = referenced(catalog.assets, candidate.relation.target)
    if (src?.id === asset.id && dst) {
      edges.push({ relation: candidate, direction: 'out', peer: dst })
    } else if (dst?.id === asset.id && src) {
      edges.push({ relation: candidate, direction: 'in', peer: src })
    }
  }

  const extendedRows = edges.flatMap((edge) =>
    (edge.peer.properties ?? []).map((prop) => ({
      edge,
      prop,
    })),
  )

  return (
    <section
      aria-label="实体属性与关系图谱"
      className="mt-5 flex flex-col gap-3 border-t border-separator pt-4"
    >
      <div className="flex flex-wrap items-center gap-1.5" role="tablist" aria-label="实体属性视图">
        {(
          [
            ['base', `基础属性 (${asset.properties?.length ?? 0})`],
            ['extended', `扩展属性 (${extendedRows.length})`],
            ['graph', `关系图谱 (${edges.length})`],
          ] as [AttrTab, string][]
        ).map(([k, label]) => (
          <button
            key={k}
            type="button"
            role="tab"
            aria-selected={tab === k}
            className={
              tab === k
                ? 'rounded-md border border-foreground bg-foreground px-2.5 py-1 text-xs font-medium text-background'
                : 'rounded-md border border-border bg-surface px-2.5 py-1 text-xs text-foreground hover:bg-surface-secondary'
            }
            onClick={() => setTab(k)}
          >
            {label}
          </button>
        ))}
      </div>

      {tab === 'base' && (
        <div className="bi-table-wrap">
          {!asset.properties?.length ? (
            <p className="m-0 text-xs text-muted">该实体尚未绑定基础属性。</p>
          ) : (
            <table className="bi-table w-full text-xs" aria-label="基础属性">
              <thead>
                <tr>
                  <th scope="col">字段标识</th>
                  <th scope="col">语义类型</th>
                  <th scope="col">业务角色</th>
                  <th scope="col">单位</th>
                </tr>
              </thead>
              <tbody>
                {asset.properties.map((p) => (
                  <tr key={p.id || p.field}>
                    <td className="mono">{p.field}</td>
                    <td>{p.semanticType}</td>
                    <td>{p.role || '—'}</td>
                    <td>{p.unit || '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      )}

      {tab === 'extended' && (
        <div className="bi-table-wrap">
          {extendedRows.length === 0 ? (
            <p className="m-0 text-xs text-muted">
              暂无经已发布本体关系可导航的扩展属性。请先发布关联关系及目标对象属性。
            </p>
          ) : (
            <table className="bi-table w-full text-xs" aria-label="扩展属性">
              <thead>
                <tr>
                  <th scope="col">目标实体</th>
                  <th scope="col">扩展字段</th>
                  <th scope="col">语义类型</th>
                  <th scope="col">关联路径与时间归属</th>
                </tr>
              </thead>
              <tbody>
                {extendedRows.map(({ edge, prop }, idx) => {
                  const rel = edge.relation.relation
                  const mode = rel?.timeBinding?.mode
                  return (
                    <tr key={`${edge.relation.id}-${prop.field}-${idx}`}>
                      <td>
                        <div className="font-medium text-foreground">{edge.peer.label}</div>
                        <div className="mono text-muted">{edge.peer.key}</div>
                      </td>
                      <td className="mono">{prop.field}</td>
                      <td>{prop.semanticType}</td>
                      <td>
                        <span className="mono">{edge.relation.key}</span>
                        {rel && (
                          <span className="ml-1.5 text-muted">
                            ({CARDINALITIES[rel.cardinality]}
                            {mode ? ` · ${TIME_MODES[mode]}` : ''})
                          </span>
                        )}
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          )}
        </div>
      )}

      {tab === 'graph' && (
        <div className="flex flex-col gap-3">
          {edges.length === 0 ? (
            <p className="m-0 text-xs text-muted">当前实体暂无已发布的关联关系。</p>
          ) : (
            <>
              <svg
                className="w-full rounded-lg border border-border bg-surface-secondary/25"
                viewBox={`0 0 600 ${Math.max(110, edges.length * 64 + 24)}`}
                role="img"
                aria-label={`${asset.label} 与 ${edges.length} 个关联实体的关系图谱`}
              >
                {(() => {
                  const h = Math.max(110, edges.length * 64 + 24)
                  const midY = h / 2
                  return (
                    <>
                      <rect
                        x="16"
                        y={midY - 22}
                        width="170"
                        height="44"
                        rx="8"
                        className="fill-surface stroke-foreground"
                        strokeWidth="1.5"
                      />
                      <text x="28" y={midY - 2} className="fill-foreground text-xs font-semibold">
                        {asset.label}
                      </text>
                      <text x="28" y={midY + 14} className="fill-muted text-[10px]">
                        {asset.key}
                      </text>
                      {edges.map((e, i) => {
                        const y = 32 + i * 64
                        const mode = e.relation.relation?.timeBinding?.mode
                        return (
                          <g key={e.relation.id}>
                            <path
                              d={`M 186 ${midY} C 260 ${midY}, 310 ${y}, 390 ${y}`}
                              fill="none"
                              className="stroke-border"
                              strokeWidth="1.5"
                            />
                            <text
                              x="288"
                              y={(midY + y) / 2 - 5}
                              textAnchor="middle"
                              className="fill-muted text-[10px]"
                            >
                              {e.direction === 'out' ? '→ ' : '← '}
                              {e.relation.key}
                              {mode ? ` (${mode})` : ''}
                            </text>
                            <rect
                              x="390"
                              y={y - 20}
                              width="190"
                              height="40"
                              rx="8"
                              className="fill-surface stroke-border"
                            />
                            <text x="402" y={y - 2} className="fill-foreground text-xs font-medium">
                              {e.peer.label}
                            </text>
                            <text x="402" y={y + 12} className="fill-muted text-[10px]">
                              {e.peer.key} · {e.peer.properties?.length ?? 0} 属性
                            </text>
                          </g>
                        )
                      })}
                    </>
                  )
                })()}
              </svg>
              <ul className="m-0 flex list-none flex-col gap-1 p-0 text-xs text-muted">
                {edges.map((e) => (
                  <li key={e.relation.id}>
                    <span className="font-medium text-foreground">{asset.label}</span>{' '}
                    {e.direction === 'out' ? '→' : '←'}{' '}
                    <span className="font-medium text-foreground">{e.peer.label}</span>（关系{' '}
                    <span className="mono">{e.relation.key}</span>
                    {e.relation.relation?.timeBinding?.mode
                      ? ` · ${TIME_MODES[e.relation.relation.timeBinding.mode]}`
                      : ''}
                    ）
                  </li>
                ))}
              </ul>
            </>
          )}
        </div>
      )}
    </section>
  )
}
