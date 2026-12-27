import { Button } from '@heroui/react'
import { BiDialog } from '../ui'
import { ImpactPanel } from '../ImpactPanel'
import { matchRateText, type Issue, type Validation } from '../../lib/dataset'

/** Pre-publish checks, the change list and, once published, questions to try. */
export function PublishDialog({
  datasetKey,
  version,
  validation,
  published,
  busy,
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
  onPublish: () => void
  onClose: () => void
  onGoto: (issue: Issue) => void
  onAsk: (question: string) => void
}) {
  const errors = validation.issues.filter((i) => i.level === 'error')
  const warnings = validation.issues.filter((i) => i.level === 'warning')
  const checks = Object.entries(validation.joinChecks)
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
            isDisabled={busy || (!published && !validation.publishable)}
            onPress={published ? onClose : onPublish}
          >
            {published ? '完成' : busy ? '发布中…' : '确认发布'}
          </Button>
        </>
      }
    >
      {published ? (
        <p className="notice ok" role="status">
          新版本已生效，问数、指标目录和语义查询现在都能使用这些指标与维度。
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
      {!published && validation.issues.length > 0 && (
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
      {!published && checks.length > 0 && (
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
