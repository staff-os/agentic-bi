import { useEffect, useRef, useState } from 'react'
import { useAnswerReuse, type AnswerSource } from '../../lib/useAnswerReuse'
import { api } from '../../lib/api'
import {
  COMPARE_LABEL,
  GRAIN_LABEL,
  MAX_NAME,
  alertProblem,
  newAlert,
  alertQueryProblem,
  alertSpec,
  conditionState,
  setWhere,
  withGrain,
  type AlertForm,
  type Grain,
  type MonitorItemView,
  type Trial,
} from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { ChannelChoice, RecipientPicker } from './RecipientPicker'
import { ConditionFields } from './ConditionFields'
import { ReadinessFields } from './ReadinessFields'

/** Creates or changes an alert rule, with a trial run that sends nothing. */
export function AlertDialog({
  me,
  catalog,
  initial,
  source,
  editing,
  dropped = [],
  onSaved,
  onClose,
}: {
  me: string
  catalog: Catalog
  initial: AlertForm
  source?: AnswerSource
  editing?: MonitorItemView
  /** What the answer this alert starts from asked for and an alert cannot hold. */
  dropped?: string[]
  onSaved: (item: MonitorItemView) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [people, setPeople] = useState<import('../../lib/monitor').Recipient[]>([])
  const [form, setForm] = useState<AlertForm>(initial)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [tried, setTried] = useState(false)
  const [trial, setTrial] = useState<
    { ok: true; trial: Trial } | { ok: false; text: string } | null
  >(null)
  const [adding, setAdding] = useState('')
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

  const change = (next: AlertForm) => {
    setForm(next)
    setTrial(null)
  }
  const set = (patch: Partial<AlertForm>) => change({ ...form, ...patch })
  const metric = catalog.metrics.find((m) => m.key === form.metric)
  const dims = catalog.dimensions
  const dimName = (k: string) => dims.find((d) => d.key === k)?.name ?? k
  const [independent, setIndependent] = useState(false)
  const preview = useAnswerReuse(independent ? undefined : source)
  const problem = alertProblem(form)
  // One threshold or change fits the plain columns; anything else lists its conditions.
  const only = form.conditions.length === 1 ? form.conditions[0] : undefined
  const byChange = only?.kind === 'change' ? only : null
  const simple = only !== undefined && only.kind !== 'anomaly'

  const runTrial = async () => {
    const p = alertQueryProblem(form)
    if (p) {
      setTrial({ ok: false, text: p })
      return
    }
    setBusy(true)
    try {
      const spec = alertSpec({ ...form, recipients: [me] })
      const t = await api.monitor.tryAlert(spec, await preview('CREATE_ALERT', spec))
      setTrial({ ok: true, trial: t })
    } catch (e) {
      setTrial({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  const submit = async () => {
    setTried(true)
    if (problem || (independent && !trial?.ok)) return
    setBusy(true)
    setError(null)
    try {
      const spec = alertSpec(form)
      const saved = editing
        ? await api.monitor.update(editing.id, editing.version, form.name.trim(), spec)
        : await api.monitor.create(form.name.trim(), spec, await preview('CREATE_ALERT', spec))
      onSaved(saved)
      ref.current?.close()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  const whereDims = Object.keys(form.where)
  const freeDims = dims.filter((d) => !form.where[d.key] && d.key !== form.splitBy)

  return (
    <dialog
      ref={ref}
      className="publish-dialog monitor-dialog"
      aria-label={editing ? '编辑告警' : '新建告警'}
      onClose={onClose}
    >
      <h3>{editing ? '编辑告警' : '新建告警'}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        {source && !independent && (
          <p className="small">
            试运行和保存时将核对原回答的口径。要使用不同条件，请
            <button
              type="button"
              disabled={busy}
              className="link"
              onClick={() => {
                setIndependent(true)
                change(newAlert('', me))
                setTried(false)
                setError(null)
              }}
            >
              清空并另建告警
            </button>
            。
          </p>
        )}
        {independent && (
          <p role="status" className="small">
            已清空原条件，请重新选择指标和收件人，再试运行并保存。
          </p>
        )}
        {!independent && dropped.length > 0 && (
          <div className="bi-callout-stripe mb-4 text-xs" role="note" aria-label="没有带入的条件">
            <p className="m-0 font-semibold text-foreground">
              这条回答里有 {dropped.length} 项告警无法表达，没有带入：
            </p>
            <ul className="mt-1.5 mb-0 list-disc pl-4 leading-relaxed text-muted">
              {dropped.map((d) => (
                <li key={d}>{d}</li>
              ))}
            </ul>
          </div>
        )}
        <div className="field">
          <label htmlFor="al-name">名称</label>
          <input
            id="al-name"
            maxLength={MAX_NAME}
            placeholder="例如：GMV 周环比下降"
            value={form.name}
            onChange={(e) => set({ name: e.target.value })}
          />
        </div>
        <div className="field">
          <label htmlFor="al-metric">指标</label>
          <select
            id="al-metric"
            value={form.metric}
            onChange={(e) => set({ metric: e.target.value })}
          >
            <option value="">请选择</option>
            {catalog.metrics.map((m) => (
              <option key={m.key} value={m.key}>
                {m.name}
              </option>
            ))}
          </select>
        </div>
        <fieldset>
          <legend>检查</legend>
          <div className="target-row">
            {(['week', 'day', 'month'] as Grain[]).map((g) => (
              <label className="bi-choice" key={g}>
                <input
                  type="radio"
                  name="grain"
                  checked={form.grain === g}
                  onChange={() => change(withGrain(form, g))}
                />
                {GRAIN_LABEL[g]}
              </label>
            ))}
            <label className="inline">
              时刻
              <input
                type="time"
                aria-label="检查时刻"
                value={form.time}
                onChange={(e) => set({ time: e.target.value })}
              />
            </label>
          </div>
        </fieldset>
        <ConditionFields form={form} metric={metric} onChange={change} />
        <fieldset>
          <legend>范围</legend>
          {whereDims.map((k) => (
            <div className="target-row" key={k}>
              <span>{dimName(k)} =</span>
              <select
                multiple
                aria-label={`${dimName(k)}的取值`}
                value={form.where[k]}
                onChange={(e) =>
                  set({
                    where: setWhere(
                      form.where,
                      k,
                      Array.from(e.target.selectedOptions).map((o) => o.value),
                    ),
                  })
                }
              >
                {[
                  // Values an answer or a saved rule uses may be missing from the catalog's list.
                  ...new Set([
                    ...(dims.find((d) => d.key === k)?.values ?? []),
                    ...(form.where[k] ?? []),
                  ]),
                ].map((v) => (
                  <option key={v} value={v}>
                    {v}
                  </option>
                ))}
              </select>
              <button
                type="button"
                className="link"
                aria-label={`移除${dimName(k)}条件`}
                onClick={() => set({ where: setWhere(form.where, k, []) })}
              >
                ✕
              </button>
            </div>
          ))}
          <div className="target-row">
            <select
              aria-label="添加条件"
              value={adding}
              disabled={whereDims.length >= 5 || freeDims.length === 0}
              onChange={(e) => {
                const k = e.target.value
                setAdding('')
                const first = dims.find((d) => d.key === k)?.values[0]
                if (k && first) set({ where: setWhere(form.where, k, [first]) })
              }}
            >
              <option value="">+ 添加条件</option>
              {freeDims
                .filter((d) => d.values.length > 0)
                .map((d) => (
                  <option key={d.key} value={d.key}>
                    {d.name}
                  </option>
                ))}
            </select>
            {whereDims.length === 0 && <span className="muted">不限（全部数据）</span>}
          </div>
        </fieldset>
        <fieldset>
          <legend>拆分</legend>
          <div className="target-row">
            <select
              aria-label="拆分维度"
              value={form.splitBy}
              onChange={(e) => set({ splitBy: e.target.value })}
            >
              <option value="">不拆分</option>
              {dims
                .filter((d) => !form.where[d.key])
                .map((d) => (
                  <option key={d.key} value={d.key}>
                    {d.name}
                  </option>
                ))}
            </select>
            <span className="muted small">每个取值分别判断，最多 20 个</span>
          </div>
        </fieldset>
        <fieldset>
          <legend>收件人</legend>
          <RecipientPicker
            onRoutes={setPeople}
            me={me}
            value={form.recipients}
            channels={form.channels}
            onChange={(recipients) => set({ recipients })}
          />
        </fieldset>
        <fieldset>
          <legend>渠道</legend>
          <div className="target-row">
            <ChannelChoice
              people={people}
              recipients={form.recipients}
              value={form.channels}
              onChange={(channels) => set({ channels })}
            />
          </div>
        </fieldset>
        <fieldset>
          <legend>自动分析</legend>
          <label className="check">
            <input
              type="checkbox"
              checked={form.analyze}
              onChange={(e) => set({ analyze: e.target.checked })}
            />
            触发后自动分析原因
          </label>
          <p className="muted small">
            按每位收件人的数据权限分析，结论通过审查后写入告警。每人每天次数有限，超出后只发原告警。
          </p>
        </fieldset>
        <ReadinessFields value={form.readiness} onChange={(readiness) => set({ readiness })} />
        <div className="trial">
          <button type="button" disabled={busy} onClick={() => void runTrial()}>
            试运行
          </button>
          <span className="muted small">按你的数据权限现在算一次，不发送消息。</span>
          {trial && !trial.ok && (
            <p className="error" role="alert">
              {trial.text}
            </p>
          )}
          {trial?.ok && (
            <div role="status">
              <p className="small">{trial.trial.period}</p>
              {trial.trial.qualityNote && <p role="note">{trial.trial.qualityNote}</p>}
              {trial.trial.checks.length === 0 ? (
                <p className="muted">所选范围内没有数据。</p>
              ) : (
                <table className="grid trial-table" aria-label="试运行结果">
                  <thead>
                    <tr>
                      {form.splitBy && <th scope="col">{dimName(form.splitBy)}</th>}
                      <th scope="col">数值</th>
                      {byChange && <th scope="col">对比值</th>}
                      {byChange && <th scope="col">{COMPARE_LABEL[byChange.compare]}</th>}
                      {!simple && <th scope="col">条件</th>}
                      <th scope="col">结果</th>
                    </tr>
                  </thead>
                  <tbody>
                    {trial.trial.checks.map((c, i) => (
                      <tr key={c.member ?? i} className={c.fired ? 'fired' : undefined}>
                        {form.splitBy && <td>{c.member ?? '—'}</td>}
                        <td>{c.value}</td>
                        {byChange && <td>{c.base ?? '—'}</td>}
                        {byChange && <td>{c.rate ?? '—'}</td>}
                        {!simple && (
                          <td className="conditions">
                            <ul className="plain m-0 list-none p-0">
                              {c.conditions.map((x, j) => (
                                <li key={j}>
                                  {conditionState(x)} · {x.label}
                                  {x.detail ? `：${x.detail}` : ''}
                                </li>
                              ))}
                            </ul>
                          </td>
                        )}
                        <td>{c.fired ? '会触发' : '不触发'}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              )}
            </div>
          )}
        </div>
        <p className="muted">每位收件人按自己的数据权限分别判断，只收到自己能看到的取值。</p>
        {tried && problem && (
          <p className="error" role="alert">
            {problem}
          </p>
        )}
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy || (independent && !trial?.ok)}>
            保存
          </button>
        </div>
      </form>
    </dialog>
  )
}
