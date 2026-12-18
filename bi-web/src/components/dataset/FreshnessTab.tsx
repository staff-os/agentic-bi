import { useCallback, useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  describeRule,
  notifyCommand,
  parseRule,
  ruleOf,
  shortDay,
  statusTone,
  type DatasetFreshness,
} from '../../lib/freshness'
import type { EditorContext } from './DatasetEditor'

const LAGS = [0, 1, 2, 3, 4, 5, 6, 7]

/** The dataset's declared update time, how current it is now, and how pipelines report loads. */
export function FreshnessTab({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly, view, issues, datasetKey } = ctx
  const rule = parseRule(draft.freshnessSla)
  const declared = draft.freshnessSla.trim() !== ''
  const problem = issues.find((i) => i.target === 'freshness')
  const published = view.status === 'CODE' || view.publishedVersion > 0
  const [state, setState] = useState<DatasetFreshness | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [notice, setNotice] = useState<string | null>(null)

  const load = useCallback(() => {
    if (!published) return
    api.freshness.get(datasetKey).then(setState, (e: Error) => setError(e.message))
  }, [datasetKey, published])
  useEffect(load, [load])

  const act = async (work: () => Promise<DatasetFreshness>, done: string) => {
    setBusy(true)
    setError(null)
    setNotice(null)
    try {
      setState(await work())
      setNotice(done)
    } catch (e) {
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(false)
    }
  }

  const set = (lag: number, time: string) => setDraft({ ...draft, freshnessSla: ruleOf(lag, time) })

  return (
    <div className="freshness-tab">
      <h3>更新时效</h3>
      <p className="muted small">
        声明数据每天什么时候应该更新到哪一天。平台按此检查数据是否延迟，在问数结果和看板上提示，并让订阅与告警等数据就绪后再发送。
      </p>
      <label className="check">
        <input
          type="checkbox"
          checked={declared}
          disabled={readOnly}
          onChange={(e) =>
            setDraft({ ...draft, freshnessSla: e.target.checked ? 'T+1 06:00' : '' })
          }
        />
        声明更新时效
      </label>
      {declared && (
        <div className="rule-row">
          <label>
            应包含
            <select
              aria-label="数据日期"
              value={rule?.lag ?? 1}
              disabled={readOnly}
              onChange={(e) => set(Number(e.target.value), rule?.time ?? '06:00')}
            >
              {LAGS.map((n) => (
                <option key={n} value={n}>
                  {n === 0 ? '当天（T+0）' : n === 1 ? '前一天（T+1）' : `${n} 天前（T+${n}）`}
                </option>
              ))}
            </select>
          </label>
          <label>
            的数据，每天最晚
            <input
              type="time"
              aria-label="就绪时间"
              value={rule?.time ?? '06:00'}
              disabled={readOnly}
              onChange={(e) => e.target.value && set(rule?.lag ?? 1, e.target.value)}
            />
            就绪
          </label>
        </div>
      )}
      {declared && rule && <p className="muted small">{describeRule(rule.lag, rule.time)}</p>}
      {problem && (
        <p role="alert" className="error">
          {problem.message}
        </p>
      )}
      {!readOnly && <p className="muted small">修改后需要保存并重新发布才生效。</p>}

      <h3>当前状态</h3>
      {!published && <p className="muted small">发布后开始检查数据更新。</p>}
      {published && !state && !error && <p role="status">加载中…</p>}
      {state && (
        <>
          <dl className="props">
            <div>
              <dt>状态</dt>
              <dd>
                <span className={`badge status-${statusTone(state.status)}`}>
                  {state.statusLabel}
                </span>
              </dd>
            </div>
            <div>
              <dt>数据截至</dt>
              <dd>{state.latest ?? '—'}</dd>
            </div>
            {state.expected && (
              <div>
                <dt>应更新至</dt>
                <dd>{state.expected}</dd>
              </div>
            )}
            <div>
              <dt>最近检查</dt>
              <dd>{state.checkedAt ? formatTime(state.checkedAt) : '—'}</dd>
            </div>
            <div>
              <dt>最近更新</dt>
              <dd>{state.changedAt ? formatTime(state.changedAt) : '—'}</dd>
            </div>
          </dl>
          {state.note && (
            <p role="note" className="warning">
              {state.note}
            </p>
          )}
          {!state.probeable && (
            <p className="muted small">主时间字段不在主表上，无法检查数据日期。</p>
          )}
          <div className="actions">
            <button
              type="button"
              disabled={busy}
              onClick={() => act(() => api.freshness.check(datasetKey), '已检查。')}
            >
              立即检查
            </button>
            <button
              type="button"
              disabled={busy}
              onClick={() =>
                act(
                  () => api.freshness.updated(datasetKey),
                  `已标记为更新：缓存的结果已失效，最新数据截至 ${shortDay(state.latest)}。`,
                )
              }
            >
              标记为已更新
            </button>
          </div>
        </>
      )}
      {notice && <p role="status">{notice}</p>}
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}

      <h3>数据更新通知</h3>
      <p className="muted small">
        数据加工任务写完数据后调用下面的接口：平台立即重新检查、让缓存的结果失效，等待中的订阅与告警随即发送。没有接入时，平台每
        10 分钟检查一次。
      </p>
      <pre aria-label="通知接口">{notifyCommand(window.location.origin, datasetKey)}</pre>
    </div>
  )
}
