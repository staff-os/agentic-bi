import { Button } from '@heroui/react'
import { useState } from 'react'
import { api } from '../../lib/api'
import { RelationResults } from './RelationAuditPanel'
import { BiDialog } from '../ui'
import { ImpactPanel } from '../ImpactPanel'
import { matchRateText, type Issue, type Validation } from '../../lib/dataset'

/** Pre-publish checks, the change list and, once published, questions to try. */
export function PublishDialog({
  datasetKey,
  version,
  validation: initial,
  canAudit,
  published,
  busy: publishing,
  onPublish,
  onClose,
  onGoto,
  onAsk,
}: {
  datasetKey: string
  version: number
  validation: Validation
  published: boolean
  busy: boolean
  canAudit: boolean
  onPublish: (full: boolean) => void
  onClose: () => void
  onGoto: (issue: Issue) => void
  onAsk: (question: string) => void
}) {
  const [full, setFull] = useState<Validation>()
  const [checking, setChecking] = useState(false)
  const [error, setError] = useState('')
  const validation = published ? initial : (full ?? initial)
  const busy = publishing || checking
  async function audit() {
    setChecking(true)
    setFull(undefined)
    setError('')
    try {
      const result = await api.datasets.validateFull(datasetKey, version)
      if (!result.relationAudits?.length) throw new Error('未取得自动关联核验结果，请重新检查。')
      setFull(result)
    } catch (e) {
      setError(e instanceof Error ? e.message : '核验未完成，请重新检查。')
    } finally {
      setChecking(false)
    }
  }
  const errors = validation.issues.filter((i) => i.level === 'error')
  const warnings = validation.issues.filter((i) => i.level === 'warning')
  const checks = Object.entries(validation.joinChecks).filter(
    ([alias]) => !validation.relationAudits?.some((audit) => audit.alias === alias),
  )
  return (
    <BiDialog
      title={published ? '发布成功' : '发布前检查'}
      ariaLabel="发布数据集"
      className="bi-dialog-form"
      busy={busy}
      wide
      onClose={onClose}
      footer={
        <>
          {!published && (
            <Button type="button" size="sm" variant="secondary" isDisabled={busy} onPress={onClose}>
              取消
            </Button>
          )}
          <Button
            type="button"
            size="sm"
            className="primary"
            isDisabled={busy || (!published && (!validation.publishable || !!error))}
            onPress={published ? onClose : () => onPublish(!!full)}
          >
            {published ? '完成' : publishing ? '发布中…' : '确认发布'}
          </Button>
        </>
      }
    >
      {published ? (
        <p className="notice ok" role="status">
          新版本已生效，问数、指标目录和语义查询现在都能使用这些指标与维度。
        </p>
      ) : checking ? (
        <p role="status">正在全量核对自动关联…</p>
      ) : error ? (
        <p role="alert" className="error">
          {error}
        </p>
      ) : errors.length > 0 ? (
        <p className="notice bad" role="alert">
          有 {errors.length} 个问题需要先解决才能发布。
        </p>
      ) : (
        <p className="notice ok" role="status">
          检查通过{warnings.length > 0 ? `，有 ${warnings.length} 条提醒请确认` : ''}。
        </p>
      )}
      {!published && !checking && !error && validation.issues.length > 0 && (
        <ul className="issues" aria-label="检查结果">
          {[...errors, ...warnings].map((i, n) => (
            <li key={n} className={i.level}>
              <span className="badge">{i.level === 'error' ? '错误' : '提醒'}</span> {i.message}
              {i.target !== 'dataset' && (
                <button type="button" className="link" onClick={() => onGoto(i)}>
                  去修改
                </button>
              )}
            </li>
          ))}
        </ul>
      )}
      {!published && canAudit && (
        <>
          <h4>自动关联全量核验</h4>
          <p className="muted">
            将扫描已保存草稿的关联表，核对匹配情况和适用指标合计。选择全量核验后，确认发布时将再次核验。
          </p>
          <button type="button" disabled={busy} onClick={() => void audit()}>
            全量核验自动关联
          </button>
        </>
      )}
      {!!validation.relationAudits?.length && (
        <RelationResults results={validation.relationAudits} />
      )}
      {!published && !checking && !error && checks.length > 0 && (
        <>
          <h4>关联检查</h4>
          <ul className="plain">
            {checks.map(([alias, c]) => (
              <li key={alias}>
                <span className="mono">{alias}</span>：{matchRateText(c)}
              </li>
            ))}
          </ul>
        </>
      )}
      {validation.changes.length > 0 && (
        <>
          <h4>{published ? '本次发布的变更' : '将发布的变更'}</h4>
          <ul className="plain changes">
            {validation.changes.map((c, n) => (
              <li key={n}>{c}</li>
            ))}
          </ul>
        </>
      )}
      {!published && (
        <ImpactPanel key={version} target={{ type: 'dataset', key: datasetKey, version }} />
      )}
      {!published && validation.questions.length > 0 && (
        <p className="muted">
          发布后可以这样问：{validation.questions.map((q) => `“${q}”`).join('  ')}
        </p>
      )}
      {published && validation.questions.length > 0 && (
        <>
          <h4>试着问一问</h4>
          <div className="suggestions">
            {validation.questions.map((q) => (
              <button type="button" key={q} onClick={() => onAsk(q)}>
                {q}
              </button>
            ))}
          </div>
        </>
      )}
    </BiDialog>
  )
}
