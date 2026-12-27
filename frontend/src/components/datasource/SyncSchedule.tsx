import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  SYNC_HOURS,
  WEEKDAYS,
  timingText,
  type SyncFrequency,
  type SyncScheduleView,
  type SyncTiming,
} from '../../lib/freshness'
import { CalendarClock, ChevronRight } from 'lucide-react'
import { BiDialog, BiSelect } from '../ui'

function timingOf(v: SyncTiming): SyncTiming {
  const { enabled, time, frequency, everyHours, weekday } = v
  return { enabled, time, frequency, everyHours, weekday }
}

/**
 * Scheduled metadata sync of a data source: on or off, how often, and what the last run found.
 * Built-in sources are managed by the deployment and show nothing.
 */
export function SyncSchedule({
  sourceKey,
  revision,
  onSaved,
}: {
  sourceKey: string
  revision: number
  onSaved: () => void
}) {
  const [open, setOpen] = useState(false)
  const [view, setView] = useState<SyncScheduleView | null>(null)
  const [form, setForm] = useState<SyncTiming | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  useEffect(() => {
    let active = true
    api.dataSources.syncSchedule(sourceKey).then(
      (v) => {
        if (!active) return
        setView(v)
        // A reload after a sync keeps what is being edited.
        setForm((old) => old ?? timingOf(v))
      },
      () => {
        if (active) setView(null)
      },
    )
    return () => {
      active = false
    }
  }, [sourceKey, revision])

  if (!view?.available || !form) return null
  const change = (part: Partial<SyncTiming>) => setForm({ ...form, ...part })
  const dirty = JSON.stringify(form) !== JSON.stringify(timingOf(view))
  const save = async () => {
    setBusy(true)
    setMessage(null)
    try {
      const v = await api.dataSources.saveSyncSchedule(sourceKey, form)
      setView(v)
      setForm(timingOf(v))
      onSaved()
      setMessage({
        ok: true,
        text: v.enabled ? `已开启，${timingText(v)}同步。` : '已关闭定时同步。',
      })
    } catch (e) {
      setMessage({ ok: false, text: e instanceof Error ? e.message : String(e) })
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <button
        type="button"
        className="bi-ds-link"
        onClick={() => {
          setMessage(null)
          setForm(timingOf(view))
          setOpen(true)
        }}
      >
        <CalendarClock size={15} />
        定时同步 <span className="bi-num">{view.enabled ? timingText(view) : '未开启'}</span>
        <ChevronRight size={14} />
      </button>
      {open && (
        <BiDialog title="定时同步" onClose={() => setOpen(false)}>
          <fieldset className="sync-schedule" disabled={busy}>
            <legend className="visually-hidden">定时同步</legend>
            <div className="bi-choice-group">
              <label className="bi-choice">
                <input
                  type="checkbox"
                  checked={form.enabled}
                  onChange={(e) => change({ enabled: e.target.checked })}
                />
                自动同步元数据
              </label>
            </div>
            {form.enabled && (
              <div className="bi-form-grid-2">
                <label htmlFor="bi-ds-cycle">
                  同步周期
                  <BiSelect
                    id="bi-ds-cycle"
                    aria-label="同步周期"
                    value={form.frequency}
                    disabled={!form.enabled}
                    onChange={(e) => change({ frequency: e.target.value as SyncFrequency })}
                  >
                    <option value="HOURLY">每隔几小时</option>
                    <option value="DAILY">每天</option>
                    <option value="WEEKLY">每周</option>
                  </BiSelect>
                </label>
                {form.frequency === 'HOURLY' && (
                  <label>
                    间隔
                    <BiSelect
                      aria-label="间隔"
                      value={form.everyHours}
                      disabled={!form.enabled}
                      onChange={(e) => change({ everyHours: Number(e.target.value) })}
                    >
                      {SYNC_HOURS.map((h) => (
                        <option key={h} value={h}>
                          {h} 小时
                        </option>
                      ))}
                    </BiSelect>
                  </label>
                )}
                {form.frequency === 'WEEKLY' && (
                  <label>
                    星期
                    <BiSelect
                      aria-label="星期"
                      value={form.weekday}
                      disabled={!form.enabled}
                      onChange={(e) => change({ weekday: Number(e.target.value) })}
                    >
                      {WEEKDAYS.map((d, i) => (
                        <option key={d} value={i + 1}>
                          {d}
                        </option>
                      ))}
                    </BiSelect>
                  </label>
                )}
                <label>
                  {form.frequency === 'HOURLY' ? '起算时间' : '时间'}
                  <input
                    type="time"
                    aria-label="同步时间"
                    value={form.time}
                    disabled={!form.enabled}
                    onChange={(e) => e.target.value && change({ time: e.target.value })}
                  />
                </label>
              </div>
            )}
            <button
              className="primary"
              type="button"
              disabled={busy || !dirty}
              onClick={() => void save()}
            >
              保存
            </button>
            <p className="muted">
              {view.enabled && view.next ? `下次：${formatTime(view.next)}` : '未开启'}
              {view.lastRun &&
                ` · 上次：${formatTime(view.lastRun)} ${view.lastOk ? '成功' : '失败'}，${view.lastResult ?? ''}`}
            </p>
            <p className="muted small">
              同步失败时通知数据管理员。已发布数据集用到的表或列被删除、改名或改了类型时，通知数据集和数据源的负责人。
            </p>
            {message && (
              <p role={message.ok ? 'status' : 'alert'} className={message.ok ? '' : 'error'}>
                {message.text}
              </p>
            )}
          </fieldset>
        </BiDialog>
      )}
    </>
  )
}
