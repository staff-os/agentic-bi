import { useCallback, useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  DAILY,
  describeRule,
  notifyCommand,
  parseRule,
  ruleOf,
  statusTone,
  throughText,
  type DatasetFreshness,
  type FreshnessRule,
} from '../../lib/freshness'
import type { EditorContext } from './DatasetEditor'
import { DelayImpactPanel } from './DelayImpactPanel'
import { QualityPanel } from './QualityPanel'

const LAGS = [0, 1, 2, 3, 4, 5, 6, 7]
const HOURS = Array.from({ length: 24 }, (_, i) => i + 1)

/** {@code 2026-12-14}, with the hour when it is known. */
const longText = (day: string, at?: string | null) => (at ? `${day} ${at.slice(11, 16)}` : day)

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

  const current = rule ?? DAILY
  const set = (change: Partial<FreshnessRule>) =>
    setDraft({ ...draft, freshnessSla: ruleOf({ ...current, ...change }) })
  // Partition columns come from the base table; one that has no field can only stay as it is.
  const columns = [
    ...new Set(
      draft.fields
        .filter((f) => f.alias === draft.base.alias && /^[A-Za-z_]\w{0,63}$/.test(f.column))
        .map((f) => f.column)
        .concat(current.column || []),
    ),
  ]

  return (
    <div className="freshness-tab">
      <h3>更新时效</h3>
      <p className="muted small">
        声明数据应该在什么时候更新到哪一天或哪个小时。平台按此检查数据是否延迟，在问数结果和看板上提示，并让订阅与告警等数据就绪后再发送。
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
            更新频率
            <select
              aria-label="更新频率"
              value={current.unit}
              disabled={readOnly}
              onChange={(e) => set({ unit: e.target.value as FreshnessRule['unit'], lag: 1 })}
            >
              <option value="DAY">按天</option>
              <option value="HOUR">按小时</option>
            </select>
          </label>
          {current.unit === 'DAY' ? (
            <>
              <label>
                应包含
                <select
                  aria-label="数据日期"
                  value={current.lag}
                  disabled={readOnly}
                  onChange={(e) => set({ lag: Number(e.target.value) })}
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
                  value={current.time}
                  disabled={readOnly}
                  onChange={(e) => e.target.value && set({ time: e.target.value })}
                />
                就绪
              </label>
            </>
          ) : (
            <>
              <label>
                最多延迟
                <select
                  aria-label="延迟小时"
                  value={current.lag}
                  disabled={readOnly}
                  onChange={(e) => set({ lag: Number(e.target.value) })}
                >
                  {HOURS.map((n) => (
                    <option key={n} value={n}>
                      {n} 小时
                    </option>
                  ))}
                </select>
              </label>
              <label>
                每天从
                <input
                  type="time"
                  aria-label="开始产生数据"
                  value={current.from}
                  disabled={readOnly}
                  onChange={(e) => e.target.value && set({ from: e.target.value })}
                />
              </label>
              <label>
                到
                <input
                  type="time"
                  aria-label="停止产生数据"
                  value={current.to}
                  disabled={readOnly}
                  onChange={(e) => e.target.value && set({ to: e.target.value })}
                />
                产生数据
              </label>
            </>
          )}
          <label>
            检查
            <select
              aria-label="检查的列"
              value={current.column}
              disabled={readOnly}
              onChange={(e) => set({ column: e.target.value })}
            >
              <option value="">主时间字段</option>
              {columns.map((c) => (
                <option key={c} value={c}>
                  分区列 {c}
                </option>
              ))}
            </select>
          </label>
        </div>
      )}
      {declared && rule && <p className="muted small">{describeRule(rule)}</p>}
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
              <dd>{state.latest ? longText(state.latest, state.latestAt) : '—'}</dd>
            </div>
            {state.expected && (
              <div>
                <dt>应更新至</dt>
                <dd>{longText(state.expected, state.expectedAt)}</dd>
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
            <p className="muted small">
              主时间字段不在主表上，无法检查数据日期。可以改为检查分区列。
            </p>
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
                  `已标记为更新：缓存的结果已失效，最新数据截至 ${throughText(state)}。`,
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

      {state && <DelayImpactPanel key={datasetKey} datasetKey={datasetKey} />}

      {state && (
        <>
          <h3>数据质量</h3>
          <QualityPanel key={datasetKey} datasetKey={datasetKey} />
        </>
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
