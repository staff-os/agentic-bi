import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import {
  COMPARES,
  COMPARE_LABEL,
  DIRECTION_LABEL,
  GRAIN_LABEL,
  MAX_NAME,
  OP_LABEL,
  alertProblem,
  alertQueryProblem,
  alertSpec,
  conditionLabel,
  setWhere,
  withGrain,
  type AlertForm,
  type Compare,
  type Direction,
  type Grain,
  type MonitorItemView,
  type ThresholdOp,
  type Trial,
} from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { ChannelChoice, RecipientPicker } from './RecipientPicker'
import { ReadinessFields } from './ReadinessFields'

/** Creates or changes an alert rule, with a trial run that sends nothing. */
export function AlertDialog({
  me,
  catalog,
  initial,
  editing,
  onSaved,
  onClose,
}: {
  me: string
  catalog: Catalog
  initial: AlertForm
  editing?: MonitorItemView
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

  const set = (patch: Partial<AlertForm>) => {
    setForm((f) => ({ ...f, ...patch }))
    setTrial(null)
  }
  const metric = catalog.metrics.find((m) => m.key === form.metric)
  const dims = catalog.dimensions
  const dimName = (k: string) => dims.find((d) => d.key === k)?.name ?? k
  const problem = alertProblem(form)

  const runTrial = async () => {
    const p = alertQueryProblem(form)
    if (p) {
      setTrial({ ok: false, text: p })
      return
    }
    setBusy(true)
    try {
      const t = await api.monitor.tryAlert(alertSpec({ ...form, recipients: [me] }))
      setTrial({ ok: true, trial: t })
    } catch (e) {
      setTrial({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(false)
    }
  }

  const submit = async () => {
    setTried(true)
    if (problem) return
    setBusy(true)
    setError(null)
    try {
      const spec = alertSpec(form)
      const saved = editing
        ? await api.monitor.update(editing.id, editing.version, form.name.trim(), spec)
        : await api.monitor.create(form.name.trim(), spec)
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
                  onChange={() => {
                    setForm((f) => withGrain(f, g))
                    setTrial(null)
                  }}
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
        <fieldset>
          <legend>条件</legend>
          <div className="target-row">
            <label className="bi-choice">
              <input
                type="radio"
                name="cond"
                checked={form.kind === 'change'}
                onChange={() => set({ kind: 'change' })}
              />
              同环比
            </label>
            <select
              aria-label="对比"
              value={form.compare}
              disabled={form.kind !== 'change'}
              onChange={(e) => set({ compare: e.target.value as Compare })}
            >
              {COMPARES[form.grain].map((c) => (
                <option key={c} value={c}>
                  {COMPARE_LABEL[c]}
                </option>
              ))}
            </select>
            <select
              aria-label="方向"
              value={form.direction}
              disabled={form.kind !== 'change'}
              onChange={(e) => set({ direction: e.target.value as Direction })}
            >
              {(Object.keys(DIRECTION_LABEL) as Direction[]).map((d) => (
                <option key={d} value={d}>
                  {DIRECTION_LABEL[d]}
                </option>
              ))}
            </select>
            <label className="inline">
              超过
              <input
                aria-label="变化幅度"
                inputMode="decimal"
                className="short"
                value={form.percent}
                disabled={form.kind !== 'change'}
                onChange={(e) => set({ percent: e.target.value })}
              />
              %
            </label>
          </div>
          <div className="target-row">
            <label className="bi-choice">
              <input
                type="radio"
                name="cond"
                checked={form.kind === 'threshold'}
                onChange={() => set({ kind: 'threshold' })}
              />
              阈值
            </label>
            <select
              aria-label="比较"
              value={form.op}
              disabled={form.kind !== 'threshold'}
              onChange={(e) => set({ op: e.target.value as ThresholdOp })}
            >
              {(Object.keys(OP_LABEL) as ThresholdOp[]).map((o) => (
                <option key={o} value={o}>
                  {OP_LABEL[o]}
                </option>
              ))}
            </select>
            <input
              aria-label="阈值"
              inputMode="decimal"
              value={form.value}
              disabled={form.kind !== 'threshold'}
              onChange={(e) => set({ value: e.target.value })}
            />
            {metric?.unit && <span className="muted">{metric.unit}</span>}
          </div>
          <p className="muted small">条件：{conditionLabel(form, metric?.name ?? '指标')}</p>
        </fieldset>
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
                {(dims.find((d) => d.key === k)?.values ?? form.where[k] ?? []).map((v) => (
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
              {trial.trial.checks.length === 0 ? (
                <p className="muted">所选范围内没有数据。</p>
              ) : (
                <table className="grid" aria-label="试运行结果">
                  <thead>
                    <tr>
                      {form.splitBy && <th scope="col">{dimName(form.splitBy)}</th>}
                      <th scope="col">数值</th>
                      {form.kind === 'change' && <th scope="col">对比值</th>}
                      {form.kind === 'change' && <th scope="col">{COMPARE_LABEL[form.compare]}</th>}
                      <th scope="col">结果</th>
                    </tr>
                  </thead>
                  <tbody>
                    {trial.trial.checks.map((c, i) => (
                      <tr key={c.member ?? i} className={c.fired ? 'fired' : undefined}>
                        {form.splitBy && <td>{c.member ?? '—'}</td>}
                        <td>{c.value}</td>
                        {form.kind === 'change' && <td>{c.base ?? '—'}</td>}
                        {form.kind === 'change' && <td>{c.rate ?? '—'}</td>}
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
          <button type="submit" className="primary" disabled={busy}>
            保存
          </button>
        </div>
      </form>
    </dialog>
  )
}
