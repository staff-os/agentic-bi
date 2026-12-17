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

const STEP_MARK: Record<TurnStep['state'], string> = {
  todo: '○',
  running: '◔',
  done: '✓',
  failed: '✕',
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
    <div className="user-message">
      <div className="bubble user">{bubbleText(user.payload)}</div>
      <p className="meta">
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
  return (
    <article className={`assistant ${turn.status}`} aria-label="智析助手的回复">
      <header className="assistant-head">
        <span className="who" aria-hidden="true">
          ◆
        </span>
        <span className="name">智析助手</span>
        {turn.at && <time dateTime={turn.at}>{shortTime(turn.at)}</time>}
        <span className="status" role={running ? 'status' : undefined}>
          {TURN_STATUS[turn.status]}
        </span>
        <button
          type="button"
          className="link steps-toggle"
          aria-expanded={open}
          onClick={() => setToggled(!open)}
        >
          {turn.steps.length} 步
        </button>
      </header>
      {open && (
        <ol className="steps" aria-label="执行步骤">
          {turn.steps.map((s, i) => (
            <li key={i} className={s.state}>
              <span aria-hidden="true">{STEP_MARK[s.state]}</span> {s.label}
              {s.summary && <span className="muted">：{s.summary}</span>}
            </li>
          ))}
        </ol>
      )}
      <div className="assistant-body">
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
        {running && replies.length === 0 && <p className="thinking">正在分析…</p>}
      </div>
    </article>
  )
}
