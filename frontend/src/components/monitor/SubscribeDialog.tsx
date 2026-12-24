import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import { rangeLabel, type FilterState, type Widget } from '../../lib/dashboard'
import {
  MAX_NAME,
  WEEKDAYS,
  cadenceLabel,
  subscriptionProblem,
  subscriptionSpec,
  toggleDay,
  type Every,
  type MonitorItemView,
  type SubscriptionForm,
} from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { ChannelChoice, RecipientPicker } from './RecipientPicker'
import { ReadinessFields } from './ReadinessFields'

/**
 * Creates or changes a subscription of a dashboard. A new one takes the dashboard's current
 * filters; editing keeps the ones it was saved with.
 */
export function SubscribeDialog({
  me,
  dashboard,
  title,
  widgets,
  filters,
  catalog,
  initial,
  editing,
  onSaved,
  onClose,
}: {
  me: string
  dashboard: string
  title: string
  widgets: Widget[]
  /** The dashboard's current filters for a new subscription; null when editing. */
  filters: FilterState | null
  catalog: Catalog | null
  initial: SubscriptionForm
  editing?: MonitorItemView
  onSaved: (item: MonitorItemView) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [people, setPeople] = useState<import('../../lib/monitor').Recipient[]>([])
  const [form, setForm] = useState<SubscriptionForm>(initial)
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const [tried, setTried] = useState(false)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])

  const set = (patch: Partial<SubscriptionForm>) => setForm((f) => ({ ...f, ...patch }))
  const problem = subscriptionProblem(form)
  const dimName = (k: string) => catalog?.dimensions.find((d) => d.key === k)?.name ?? k
  const shownFilters =
    editing && editing.spec.type === 'subscription' ? editing.spec.filters : filters
  const filterText = [
    `时间 ${rangeLabel(shownFilters?.time) === '—' ? '按组件' : rangeLabel(shownFilters?.time)}`,
    ...Object.entries(shownFilters?.dimensions ?? {})
      .filter(([, v]) => v.length > 0)
      .map(([k, v]) => `${dimName(k)} ${v.join('、')}`),
  ].join(' · ')
  const dataWidgets = widgets.filter((w) => w.kind !== 'text')

  const submit = async () => {
    setTried(true)
    if (problem) return
    setBusy(true)
    setError(null)
    try {
      let saved: MonitorItemView
      if (editing && editing.spec.type === 'subscription') {
        const spec = { ...subscriptionSpec(dashboard, form, null), filters: editing.spec.filters }
        saved = await api.monitor.update(editing.id, editing.version, form.name.trim(), spec)
      } else {
        const spec = subscriptionSpec(dashboard, form, filters)
        saved = await api.monitor.create(form.name.trim(), spec)
      }
      onSaved(saved)
      ref.current?.close()
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }

  return (
    <dialog
      ref={ref}
      className="publish-dialog monitor-dialog"
      aria-label={editing ? '编辑订阅' : '订阅看板'}
      onClose={onClose}
    >
      <h3>{editing ? '编辑订阅' : `订阅「${title}」`}</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          void submit()
        }}
      >
        <div className="field">
          <label htmlFor="sub-name">名称</label>
          <input
            id="sub-name"
            maxLength={MAX_NAME}
            value={form.name}
            onChange={(e) => set({ name: e.target.value })}
          />
        </div>
        <fieldset>
          <legend>周期</legend>
          <div className="target-row">
            {(
              [
                ['week', '每周'],
                ['day', '每天'],
                ['month', '每月'],
              ] as [Every, string][]
            ).map(([k, label]) => (
              <label className="bi-choice" key={k}>
                <input
                  type="radio"
                  name="every"
                  checked={form.cadence.every === k}
                  onChange={() =>
                    set({
                      cadence: {
                        ...form.cadence,
                        every: k,
                        days: form.cadence.days?.length ? form.cadence.days : ['mon'],
                        day: form.cadence.day ?? 1,
                      },
                    })
                  }
                />
                {label}
              </label>
            ))}
            <label className="inline">
              时刻
              <input
                type="time"
                aria-label="推送时刻"
                value={form.cadence.time}
                onChange={(e) => set({ cadence: { ...form.cadence, time: e.target.value } })}
              />
            </label>
          </div>
          {form.cadence.every === 'week' && (
            <div className="target-row" role="group" aria-label="星期">
              {WEEKDAYS.map(([k, label]) => (
                <label className="check" key={k}>
                  <input
                    type="checkbox"
                    checked={form.cadence.days?.includes(k) ?? false}
                    onChange={() =>
                      set({
                        cadence: { ...form.cadence, days: toggleDay(form.cadence.days ?? [], k) },
                      })
                    }
                  />
                  周{label}
                </label>
              ))}
            </div>
          )}
          {form.cadence.every === 'month' && (
            <label className="inline">
              每月第
              <input
                type="number"
                aria-label="每月日期"
                min={1}
                max={28}
                value={form.cadence.day ?? 1}
                onChange={(e) => set({ cadence: { ...form.cadence, day: Number(e.target.value) } })}
              />
              日
            </label>
          )}
          <p className="muted small">{cadenceLabel(form.cadence)}（北京时间）</p>
        </fieldset>
        <fieldset>
          <legend>内容</legend>
          <div className="target-row">
            <label className="bi-choice">
              <input
                type="radio"
                name="content"
                checked={form.allWidgets}
                onChange={() => set({ allWidgets: true })}
              />
              全部组件
            </label>
            <label className="bi-choice">
              <input
                type="radio"
                name="content"
                checked={!form.allWidgets}
                onChange={() => set({ allWidgets: false })}
              />
              所选组件
            </label>
          </div>
          {!form.allWidgets && (
            <div className="target-row" role="group" aria-label="所选组件">
              {dataWidgets.map((w) => (
                <label className="check" key={w.id}>
                  <input
                    type="checkbox"
                    checked={form.widgets.includes(w.id)}
                    onChange={() =>
                      set({
                        widgets: form.widgets.includes(w.id)
                          ? form.widgets.filter((x) => x !== w.id)
                          : [...form.widgets, w.id],
                      })
                    }
                  />
                  {w.title || '未命名组件'}
                </label>
              ))}
            </div>
          )}
        </fieldset>
        <p className="muted">
          筛选：{filterText}
          {editing ? '（保存时的筛选）' : '（看板当前筛选）'}
        </p>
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
          <label className="check">
            <input
              type="checkbox"
              checked={form.skipEmpty}
              onChange={(e) => set({ skipEmpty: e.target.checked })}
            />
            所有组件都没有数据时不发送
          </label>
        </fieldset>
        <ReadinessFields value={form.readiness} onChange={(readiness) => set({ readiness })} />
        <p className="muted">每位收件人收到的是按自己数据权限计算的数字。</p>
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
            保存订阅
          </button>
        </div>
      </form>
    </dialog>
  )
}
