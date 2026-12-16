import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import type { SyncScheduleView } from '../../lib/freshness'

/**
 * Daily metadata sync of a data source: on or off, the time of day, and what the last run found.
 * Built-in sources are managed by the deployment and show nothing.
 */
export function SyncSchedule({ sourceKey }: { sourceKey: string }) {
  const [view, setView] = useState<SyncScheduleView | null>(null)
  const [enabled, setEnabled] = useState(false)
  const [time, setTime] = useState('03:00')
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState<{ ok: boolean; text: string } | null>(null)

  const show = (v: SyncScheduleView) => {
    setView(v)
    setEnabled(v.enabled)
    setTime(v.time)
  }
  useEffect(() => {
    api.dataSources.syncSchedule(sourceKey).then(show, () => setView(null))
  }, [sourceKey])

  if (!view?.available) return null
  const dirty = enabled !== view.enabled || time !== view.time
  const save = async () => {
    setBusy(true)
    setMessage(null)
    try {
      const v = await api.dataSources.saveSyncSchedule(sourceKey, enabled, time)
      show(v)
      setMessage({
        ok: true,
        text: v.enabled ? `已开启，每天 ${v.time} 同步。` : '已关闭定时同步。',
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
        <input type="checkbox" checked={enabled} onChange={(e) => setEnabled(e.target.checked)} />
        每天自动同步元数据
      </label>
      <label>
        时间
        <input
          type="time"
          aria-label="同步时间"
          value={time}
          disabled={!enabled}
          onChange={(e) => e.target.value && setTime(e.target.value)}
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
        同步后检查已发布的数据集：用到的表或列不存在时，通知数据集和数据源的负责人。
      </p>
      {message && (
        <p role={message.ok ? 'status' : 'alert'} className={message.ok ? '' : 'error'}>
          {message.text}
        </p>
      )}
    </fieldset>
  )
}
