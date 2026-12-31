import { useState } from 'react'
import { api } from '../../lib/api'
import type { RelationAudit } from '../../lib/dataset'

/** 未完成检查时不展示占位的零值。金额由服务端以十进制文本传递。 */
export function RelationResults({ results }: { results: RelationAudit[] }) {
  return (
    <ul className="plain" aria-label="全量关联核验结果" aria-live="polite">
      {results.map((item) => (
        <li key={item.alias}>
          关联 <strong className="mono">{item.alias}</strong>
          {' · '}
          {item.status === 'PASSED' ? '通过' : item.status === 'FAILED' ? '未通过' : '尚未核实'}
          {item.status !== 'PASSED' && item.reason && <span> · {item.reason}</span>}
          {item.status !== 'UNKNOWN' && (
            <>
              <p>
                关联前后行数 {item.beforeRows} → {item.afterRows}
                {item.beforeIdentities == null || item.afterIdentities == null
                  ? ' · 无可用主键，未核实身份数'
                  : ` · 身份数 ${item.beforeIdentities} → ${item.afterIdentities}`}
              </p>
              <p>
                未匹配 {item.unmatchedRows} 行（含空键 {item.nullRows} 行）
              </p>
              <p>
                多次匹配 {item.multipleRows} 行 · 重复目标键 {item.duplicateGroups} 组
              </p>
              {item.totals.length === 0 && <p className="muted">无适用的直接求和指标。</p>}
              {item.totals.map((t) => (
                <p key={t.metric}>
                  <span className="break-all">{t.metric}</span> 合计{' '}
                  <span className="break-all">
                    {t.before ?? '无值'} → {t.after ?? '无值'}
                  </span>
                </p>
              ))}
            </>
          )}
        </li>
      ))}
    </ul>
  )
}

export function PublishedAudit({
  datasetKey,
  version,
  revision,
}: {
  datasetKey: string
  version: number
  revision: number
}) {
  const [results, setResults] = useState<RelationAudit[]>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  async function run() {
    setBusy(true)
    setResults(undefined)
    setError('')
    try {
      setResults(await api.datasets.auditPublished(datasetKey, version))
    } catch (e) {
      setError(e instanceof Error ? e.message : '无法复验，请刷新后重试。')
    } finally {
      setBusy(false)
    }
  }
  return (
    <details>
      <summary>复验已发布关联</summary>
      <p className="muted">
        仅核对第 {revision}{' '}
        版的自动关联。将扫描关联表，不包含未发布的修改。结果仅代表本次检查，数据变化后请重新核验。
      </p>
      <button type="button" disabled={busy} onClick={() => void run()}>
        {busy ? '核验中…' : '全量复验已发布关联'}
      </button>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      {results &&
        (results.length > 0 ? (
          <RelationResults results={results} />
        ) : (
          <p role="status">该版本没有自动关联。</p>
        ))}
    </details>
  )
}
