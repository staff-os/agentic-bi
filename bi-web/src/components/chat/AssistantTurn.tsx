import { Chip, Spinner } from '@heroui/react'
import {
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Circle,
  Loader2,
  Sparkles,
  XCircle,
} from 'lucide-react'
import { useState } from 'react'
import type { AskOptions } from '../../lib/conversation'
import { bubbleText, shortTime } from '../../lib/conversation'
import type { SemanticQuery } from '../../lib/dashboard'
import type { TaskNode } from '../../lib/types'
import {
  messageDatasets,
  TURN_STATUS,
  visibleReplies,
  type Turn,
  type TurnStep,
} from '../../lib/workspace'
import { EventCard } from '../EventCard'

function StepIcon({ state }: { state: TurnStep['state'] }) {
  switch (state) {
    case 'done':
      return (
        <CheckCircle2
          className="h-3.5 w-3.5 shrink-0 text-success-soft-foreground"
          aria-hidden="true"
        />
      )
    case 'running':
      return (
        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-accent" aria-hidden="true" />
      )
    case 'failed':
      return <XCircle className="h-3.5 w-3.5 shrink-0 text-danger" aria-hidden="true" />
    default:
      return <Circle className="h-3.5 w-3.5 shrink-0 text-muted/60" aria-hidden="true" />
  }
}

export interface TurnContext {
  planNodes: Record<string, TaskNode[]>
  planConfirmed: Set<string>
  datasetNames: ReadonlyMap<string, string>
  onAsk: (text: string, opts?: AskOptions) => void
  onSaved: () => void
  savedQuestions: ReadonlySet<string>
  canBuildDashboards: boolean
  onOpenDashboard?: (id: string) => void
  onOpenAnalysis?: (query: SemanticQuery) => void
}

/** The user's message of a turn, with the data it was limited to. */
export function UserMessage({ turn }: { turn: Turn }) {
  const user = turn.user
  if (!user) return null
  const limited = messageDatasets(user)
  return (
    <div className="user-message flex flex-col items-end gap-1">
      <div className="bubble user max-w-[82%] rounded-2xl rounded-tr-sm bg-accent px-4 py-2.5 text-sm leading-relaxed whitespace-pre-wrap text-accent-foreground shadow-xs">
        {bubbleText(user.payload)}
      </div>
      <p className="meta bi-num m-0 px-1 text-[11px] text-muted">
        {limited.length > 0 && <span>限定：{limited.map((d) => d.name).join('、')} · </span>}
        <time dateTime={user.at}>{shortTime(user.at)}</time>
      </p>
    </div>
  )
}

/** The assistant's reply to one message: who, when, how far it got, and what it found. */
export function AssistantTurn({ turn, ctx }: { turn: Turn; ctx: TurnContext }) {
  const running = turn.status === 'running'
  // Steps start open while the assistant works; the user's own toggle wins after that.
  const [toggled, setToggled] = useState<boolean | null>(null)
  const open = toggled ?? running
  const replies = visibleReplies(turn)
  const asked = typeof turn.user?.payload.text === 'string' ? turn.user.payload.text : ''
  const fresh = turn.user?.payload.fresh === true

  const statusColor =
    turn.status === 'error' ? 'danger' : turn.status === 'running' ? 'accent' : 'success'

  return (
    <article
      className={`assistant ${turn.status} flex flex-col gap-3.5`}
      aria-label="智析助手的回复"
    >
      <header className="assistant-head flex flex-wrap items-center gap-2.5">
        <span
          className="who inline-flex h-7 w-7 shrink-0 items-center justify-center rounded-xl bg-accent-soft text-accent-soft-foreground ring-1 ring-accent/15"
          aria-hidden="true"
        >
          <Sparkles className="h-3.5 w-3.5" />
        </span>
        <span className="name text-sm font-semibold text-foreground">智析助手</span>
        {turn.at && (
          <time dateTime={turn.at} className="bi-num text-xs text-muted">
            {shortTime(turn.at)}
          </time>
        )}
        <Chip
          size="sm"
          variant="soft"
          color={statusColor}
          className="status"
          role={running ? 'status' : undefined}
        >
          {TURN_STATUS[turn.status]}
        </Chip>
        <button
          type="button"
          className="link steps-toggle ml-auto inline-flex cursor-pointer items-center gap-1 rounded-full border border-separator bg-surface-secondary/70 px-2.5 py-0.5 text-xs font-medium text-muted transition-colors hover:border-border hover:bg-surface-secondary hover:text-foreground"
          aria-expanded={open}
          onClick={() => setToggled(!open)}
        >
          {open ? (
            <ChevronDown className="h-3.5 w-3.5" aria-hidden="true" />
          ) : (
            <ChevronRight className="h-3.5 w-3.5" aria-hidden="true" />
          )}
          <span className="bi-num">{turn.steps.length} 步</span>
        </button>
      </header>

      {open && (
        <ol
          className="steps m-0 ml-9 flex list-none flex-col gap-1.5 rounded-xl border border-separator/80 bg-surface-secondary/50 px-3.5 py-2.5 text-xs"
          aria-label="执行步骤"
        >
          {turn.steps.map((s, i) => (
            <li key={i} className={`${s.state} flex items-start gap-2 text-foreground`}>
              <span className="mt-0.5">
                <StepIcon state={s.state} />
              </span>
              <span>
                {s.label}
                {s.summary && <span className="muted text-muted">：{s.summary}</span>}
              </span>
            </li>
          ))}
        </ol>
      )}

      <div className="assistant-body ml-9 flex flex-col gap-4">
        {replies.map((e) => (
          <EventCard
            key={e.seq}
            event={e}
            planNodes={ctx.planNodes}
            planConfirmed={ctx.planConfirmed}
            datasetNames={ctx.datasetNames}
            turn={{ asked, fresh }}
            onAsk={ctx.onAsk}
            onSaved={ctx.onSaved}
            savedQuestions={ctx.savedQuestions}
            canBuildDashboards={ctx.canBuildDashboards}
            onOpenDashboard={ctx.onOpenDashboard}
            onOpenAnalysis={ctx.onOpenAnalysis}
          />
        ))}
        {running && replies.length === 0 && (
          <p className="thinking m-0 flex items-center gap-2 text-sm text-muted">
            <Spinner size="sm" />
            <span>正在分析…</span>
          </p>
        )}
      </div>
    </article>
  )
}
