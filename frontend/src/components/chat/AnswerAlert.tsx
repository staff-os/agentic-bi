import { BellPlus } from 'lucide-react'
import { useState } from 'react'
import { alertFromAnswer } from '../../lib/alertFromAnswer'
import type { AnswerSource } from '../../lib/useAnswerReuse'
import { api } from '../../lib/api'
import type { Condition } from '../../lib/conversation'
import type { SemanticQuery } from '../../lib/dashboard'
import type { MonitorItemView } from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { AlertDialog } from '../monitor/AlertDialog'

/** Turns an answer about one metric into an alert the user checks before saving. */
export function AnswerAlert({
  me,
  source,
  query,
  conditions,
  onOpen,
}: {
  me: string
  source: AnswerSource
  query: SemanticQuery
  conditions: Condition[]
  /** Shows the saved alert in 我的订阅. */
  onOpen?: (id: string) => void
}) {
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [open, setOpen] = useState(false)
  const [analyze, setAnalyze] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [saved, setSaved] = useState<MonitorItemView | null>(null)
  const start = async () => {
    setError(null)
    try {
      const [found, can] = await Promise.all([api.catalog(), api.monitor.capabilities()])
      setCatalog(found)
      setAnalyze(can.analyzeByDefault)
      setOpen(true)
    } catch (e) {
      setError((e as Error).message)
    }
  }
  const draft = open && catalog ? alertFromAnswer(query, catalog, conditions, me) : null
  return (
    <>
      <button
        type="button"
        onClick={() => void start()}
        className="inline-flex cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-muted transition-colors hover:bg-surface-secondary hover:text-foreground"
      >
        <BellPlus className="h-3.5 w-3.5" aria-hidden="true" />
        <span>设为告警</span>
      </button>
      {error && (
        <span role="alert" className="order-last basis-full text-xs text-danger">
          {error}
        </span>
      )}
      {saved && (
        <span
          role="status"
          className="order-last flex basis-full flex-wrap items-center gap-1.5 text-xs text-success-soft-foreground"
        >
          <span>
            已新建告警「{saved.name}」（{saved.cadence}）
          </span>
          {onOpen && (
            <button
              type="button"
              className="link cursor-pointer border-0 bg-transparent p-0 font-semibold text-accent hover:underline"
              onClick={() => onOpen(saved.id)}
            >
              查看告警
            </button>
          )}
        </span>
      )}
      {draft && catalog && (
        <AlertDialog
          source={source}
          me={me}
          catalog={catalog}
          initial={{ ...draft.form, analyze }}
          dropped={draft.dropped}
          onSaved={setSaved}
          onClose={() => setOpen(false)}
        />
      )}
    </>
  )
}
