import { Alert, Button, Spinner } from '@heroui/react'
import { Activity } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  HANDLING_LABEL,
  INCIDENT_STATUS_LABEL,
  handlingChoices,
  incidentSpan,
  shortTime,
  type Incident,
  type Handling,
} from '../../lib/monitor'
import { BiSelect, EmptyState, StatusChip } from '../ui'

/** The caller's own alert anomalies: what goes on, what recovered, and what they do about it. */
export function IncidentList({ focus }: { focus: string | null }) {
  const [items, setItems] = useState<Incident[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [reload, setReload] = useState(0)

  useEffect(() => {
    let active = true
    api.monitor.incidents().then(
      (all) => {
        if (!active) return
        setItems(all)
        setError(null)
      },
      (e: Error) => {
        if (active) setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [reload])

  return (
    <div className="flex flex-col gap-3">
      <p className="muted small m-0 text-xs text-muted">
        每个人只看到和处理自己收到的异常。恢复后会通知一次；关闭后，这次异常不再提醒，恢复后再次触发会重新提醒。
      </p>
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {items === null && !error && (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载中…</span>
        </p>
      )}
      {items && items.length === 0 && (
        <EmptyState
          icon={<Activity className="h-5 w-5" aria-hidden="true" />}
          title="没有异常记录。"
          description="告警触发后，从开始到恢复的过程会记录在这里；结束后保留 90 天。"
        />
      )}
      {items && items.length > 0 && (
        <div className="bi-table-wrap">
          <table className="grid incidents" aria-label="异常">
            <thead>
              <tr>
                <th scope="col">异常</th>
                <th scope="col">最近数值</th>
                <th scope="col">持续</th>
                <th scope="col">状态</th>
                <th scope="col">处理</th>
              </tr>
            </thead>
            <tbody>
              {items.map((i) => (
                <tr key={i.id} className={i.id === focus ? 'focused bg-accent-soft/40' : undefined}>
                  <td>
                    <div className="font-medium text-foreground">{i.subject}</div>
                    <div className="muted small text-xs text-muted">{i.rule}</div>
                  </td>
                  <td className="bi-num text-xs">{i.figure}</td>
                  <td className="text-xs">{incidentSpan(i)}</td>
                  <td>
                    <StatusChip color={i.status === 'OPEN' ? 'warning' : 'default'}>
                      {INCIDENT_STATUS_LABEL[i.status]}
                    </StatusChip>
                    <div className="muted small bi-num mt-0.5 text-[11px] text-muted">
                      {shortTime(i.updatedAt)}
                    </div>
                  </td>
                  <td>
                    <HandlingForm
                      key={`${i.handling}:${i.note ?? ''}`}
                      incident={i}
                      onSaved={() => setReload((r) => r + 1)}
                    />
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </div>
  )
}

function HandlingForm({ incident, onSaved }: { incident: Incident; onSaved: () => void }) {
  const [handling, setHandling] = useState<Handling>(incident.handling)
  const [note, setNote] = useState(incident.note ?? '')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const changed = handling !== incident.handling || note.trim() !== (incident.note ?? '')

  const save = async () => {
    setBusy(true)
    setError(null)
    try {
      await api.monitor.handleIncident(incident.id, handling, note.trim() || null)
      onSaved()
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }

  return (
    <form
      className="field-list flex flex-col gap-1"
      aria-label={`处理${incident.subject}`}
      onSubmit={(e) => {
        e.preventDefault()
        void save()
      }}
    >
      <div className="bi-inline-row">
        <BiSelect
          size="sm"
          aria-label="处理状态"
          value={handling}
          onChange={(e) => setHandling(e.target.value as Handling)}
        >
          {handlingChoices(incident.handling).map((h) => (
            <option key={h} value={h}>
              {HANDLING_LABEL[h]}
            </option>
          ))}
        </BiSelect>
        <input
          aria-label="处理备注"
          placeholder="备注"
          maxLength={200}
          value={note}
          onChange={(e) => setNote(e.target.value)}
        />
        <Button type="submit" variant="secondary" size="sm" isDisabled={busy || !changed}>
          保存
        </Button>
      </div>
      {error && (
        <p className="error m-0 text-xs" role="alert">
          {error}
        </p>
      )}
    </form>
  )
}
