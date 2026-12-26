import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { QUALITY_MODES, type DatasetQuality, type QualityPolicy } from '../../lib/quality'
import { BiSelect } from '../ui'
import { Field } from '../Field'

export function QualityPolicyEditor({
  view,
  disabled,
}: {
  view: DatasetQuality
  disabled: boolean
}) {
  const [policy, setPolicy] = useState<QualityPolicy>()
  const [admin, setAdmin] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [message, setMessage] = useState('')
  const [confirmed, setConfirmed] = useState(false)
  const [original, setOriginal] = useState<QualityPolicy>()
  const [refresh, setRefresh] = useState(0)
  useEffect(() => {
    let active = true
    Promise.all([api.quality.policy(view.dataset), api.me()]).then(
      ([p, user]) => {
        if (!active) return
        setPolicy(p)
        setOriginal(p)
        setAdmin(user.roles.includes('admin'))
        setError('')
        setConfirmed(false)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [view.dataset, refresh])
  const protectedMode = !!original && (original.mode !== 'NOTICE' || policy?.mode !== 'NOTICE')
  function change(next: QualityPolicy) {
    setPolicy(next)
    setConfirmed(false)
    setMessage('')
  }
  async function commit() {
    if (!policy || busy) return
    setBusy(true)
    setError('')
    try {
      const saved = await api.quality.savePolicy(view.dataset, policy)
      setPolicy(saved)
      setOriginal(saved)
      setMessage('策略已保存，下一次取数生效。')
      setConfirmed(false)
    } catch (e) {
      setError(e instanceof Error ? e.message : '保存失败')
    } finally {
      setBusy(false)
    }
  }
  function name(key: string) {
    if (key === 'keys') return '主键不重复'
    if (key === 'rows') return '行数突变'
    return (view.fields.find((f) => 'null:' + f.key === key)?.name ?? '字段') + '空值率'
  }
  return (
    <details className="mt-4 border-t border-separator pt-3">
      <summary className="cursor-pointer font-medium">
        自动结论策略{original ? ' · ' + QUALITY_MODES[original.mode] : ''}
      </summary>
      {policy && (
        <fieldset className="mt-3 flex min-w-0 flex-col gap-3" disabled={disabled || busy}>
          <legend className="mb-2 text-xs text-muted">
            暂停时保留授权数值与提醒，不判断异常恢复。人工查询不受影响。
          </legend>
          <Field
            label="质量处理方式"
            hint={admin ? '选择严格策略后需确认。' : '严格策略仅限租户管理员设置。'}
          >
            {(id, hint) => (
              <BiSelect
                id={id}
                aria-describedby={hint}
                value={policy.mode}
                disabled={!admin}
                onChange={(e) =>
                  change({ ...policy, mode: e.target.value as QualityPolicy['mode'] })
                }
              >
                {Object.entries(QUALITY_MODES).map(([k, v]) => (
                  <option key={k} value={k}>
                    {v}
                  </option>
                ))}
              </BiSelect>
            )}
          </Field>
          <div className="bi-choice-group">
            {Object.entries(policy.severityByRule).map(([k, v]) => (
              <label className="bi-choice" key={k}>
                <input
                  type="checkbox"
                  disabled={!admin && protectedMode}
                  checked={v === 'CRITICAL'}
                  onChange={(e) =>
                    change({
                      ...policy,
                      severityByRule: {
                        ...policy.severityByRule,
                        [k]: e.target.checked ? 'CRITICAL' : 'WARNING',
                      },
                    })
                  }
                />
                {name(k)}异常为严重问题
              </label>
            ))}
          </div>
          {protectedMode && admin && (
            <label className="bi-choice">
              <input
                type="checkbox"
                checked={confirmed}
                onChange={(e) => setConfirmed(e.target.checked)}
              />
              已确认对告警和报告的影响
            </label>
          )}
          <button
            type="button"
            disabled={
              JSON.stringify(policy) === JSON.stringify(original) || (protectedMode && !confirmed)
            }
            onClick={() => void commit()}
          >
            保存质量策略
          </button>
          {message && <p aria-live="polite">{message}</p>}
        </fieldset>
      )}
      {error && (
        <p role="alert">
          {error}{' '}
          <button type="button" onClick={() => setRefresh((n) => n + 1)}>
            重新读取策略
          </button>
        </p>
      )}
    </details>
  )
}
