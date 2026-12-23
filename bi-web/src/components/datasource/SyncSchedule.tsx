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
import { BiSelect } from '../ui'

function timingOf(v: SyncTiming): SyncTiming {
  const { enabled, time, frequency, everyHours, weekday } = v
  return { enabled, time, frequency, everyHours, weekday }
}

/**
 * Scheduled metadata sync of a data source: on or off, how often, and what the last run found.
 * Built-in sources are managed by the deployment and show nothing.
 */
export function SyncSchedule({ sourceKey, revision }: { sourceKey: string; revision: number }) {
  const [view, setView] = useState<SyncScheduleView | null>(null)
  const [form, setForm] = useState<SyncTiming | null>(null)
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  useEffect(() => {
    api.dataSources.syncSchedule(sourceKey).then(
      (v) => {
        setView(v)
        // A reload after a sync keeps what is being edited.
        setForm((old) => old ?? timingOf(v))
      },
      () => setView(null),
    )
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
    <fieldset className="sync-schedule">
      <legend>定时同步</legend>
      <label className="check">
        <input
          type="checkbox"
          checked={form.enabled}
          onChange={(e) => change({ enabled: e.target.checked })}
        />
        自动同步元数据
      </label>
      <BiSelect
        aria-label="同步周期"
        value={form.frequency}
        disabled={!form.enabled}
        onChange={(e) => change({ frequency: e.target.value as SyncFrequency })}
      >
        <option value="HOURLY">每隔几小时</option>
        <option value="DAILY">每天</option>
        <option value="WEEKLY">每周</option>
      </BiSelect>
      {form.frequency === 'HOURLY' && (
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
      )}
      {form.frequency === 'WEEKLY' && (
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
      <button type="button" disabled={busy || !dirty} onClick={() => void save()}>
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
  )
}
