import { useState } from 'react'
import { api } from '../../lib/api'
import type { DatasetSpec } from '../../lib/dataset'
import { joinMatchText, type JoinOption, type JoinOptions } from '../../lib/datasetAssist'

/** Lookup joins found by comparing values. Nothing joins the draft until the steward adds it. */
export function JoinRecommendations({
  datasetKey,
  draft,
  table,
  onUse,
}: {
  datasetKey: string
  draft: DatasetSpec
  /** Look at this lookup table only. */
  table?: string
  onUse: (option: JoinOption) => void
}) {
  const [found, setFound] = useState<JoinOptions | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)

  const search = () => {
    setBusy(true)
    setError(null)
    api.datasets
      .recommendJoins(datasetKey, draft, table)
      .then(setFound, (e: Error) => {
        setFound(null)
        setError(e.message)
      })
      .finally(() => setBusy(false))
  }

  // 已加入草稿的表不再推荐。
  const joined = new Set(draft.joins.map((j) => j.table))
  const options = (found?.options ?? []).filter((o) => !joined.has(o.table))
  return (
    <section className="bi-join-hints" aria-label="按取值推荐关联">
      <div className="bi-inline-row">
        <button type="button" disabled={busy} onClick={search}>
          {busy ? '比对取值中…' : '按取值查找关联'}
        </button>
        <span className="muted">列名不同也能找到：抽样比对两边的取值，敏感字段不参与。</span>
      </div>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {found && options.length === 0 && (
        <p role="status" className="muted">
          没有找到取值能对上的关联，请手动指定关联键。
        </p>
      )}
      {options.length > 0 && (
        <div className="bi-table-wrap">
          <table aria-label="推荐关联" className="grid">
            <thead>
              <tr>
                <th scope="col">维表</th>
                <th scope="col">关联条件</th>
                <th scope="col">匹配</th>
                <th scope="col">示例</th>
                <th scope="col">操作</th>
              </tr>
            </thead>
            <tbody>
              {options.map((o) => (
                <tr key={`${o.table}.${o.lookupColumn}.${o.baseColumn}`}>
                  <td>
                    <span className="mono">{o.table}</span>
                    {o.remarks && <div className="muted">{o.remarks}</div>}
                  </td>
                  <td className="mono">
                    {o.baseColumn} = {o.lookupColumn}
                  </td>
                  <td className="bi-num">{joinMatchText(o)}</td>
                  <td>{o.examples.join('、') || <span className="muted">无权查看</span>}</td>
                  <td>
                    <button
                      type="button"
                      aria-label={`使用关联 ${o.baseColumn} = ${o.table}.${o.lookupColumn}`}
                      onClick={() => onUse(o)}
                    >
                      使用
                    </button>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {found && found.unchecked > 0 && (
        <p className="muted">
          还有 {found.unchecked} 组列因耗时较长没有比对，可在「添加关联表」中选定维表后单独查找。
        </p>
      )}
    </section>
  )
}
