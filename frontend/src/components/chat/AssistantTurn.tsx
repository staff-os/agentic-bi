import { isQuestionFile } from '../../lib/questionFiles'
import { Spinner } from '@heroui/react'
import {
  CheckCircle2,
  ChevronDown,
  ChevronRight,
  Circle,
  Database,
  FileText,
  Loader2,
  CircleMinus,
  Sparkles,
  XCircle,
} from 'lucide-react'
import { useState } from 'react'
import type { BusinessControls } from '../../lib/business'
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
import type { PlanActionContext } from './PlanActions'
import { operationOf } from './DeliveryMarker'
import { OperationButton } from './Diagnostics'
import { DialogueReply } from './DialogueReply'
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
        <Loader2 className="h-3.5 w-3.5 shrink-0 animate-spin text-foreground" aria-hidden="true" />
      )
    case 'skipped':
      return <CircleMinus className="h-3.5 w-3.5 shrink-0 text-muted" aria-hidden="true" />
    case 'failed':
      return <XCircle className="h-3.5 w-3.5 shrink-0 text-danger" aria-hidden="true" />
    default:
      return <Circle className="h-3.5 w-3.5 shrink-0 text-muted/60" aria-hidden="true" />
  }
}

export interface TurnContext {
  business?: BusinessControls
  onPin: (key: string) => void
  onUnpin: (key: string) => void
  pinLimitReached: boolean
  pinnedKeys: string[]
  busy: boolean
  planNodes: Record<string, TaskNode[]>
  planConfirmed: Set<string>
  planActions: PlanActionContext
  datasetNames: ReadonlyMap<string, string>
  onAsk: (text: string, opts?: AskOptions) => void
  onRevise?: (text: string) => void
  onSaved: () => void
  savedQuestions: ReadonlySet<string>
  canBuildDashboards: boolean
  onOpenDashboard?: (id: string) => void
  onOpenAnalysis?: (query: SemanticQuery) => void
  /** Who new alerts are for; missing when the user may not create any. */
  alertsAs?: string
  onOpenAlert?: (id: string) => void
  onFocusArtifact?: () => void
  artifactActive?: boolean
}

/** The user's message of a turn, rendered as an editorial prompt card (Monochrome Graphite). */
export function UserMessage({ turn }: { turn: Turn }) {
  const user = turn.user
  if (!user) return null
  const limited = messageDatasets(user)
  return (
    <div className="user-message bi-prompt-card flex w-fit max-w-[94%] flex-col gap-1.5 self-end wrap-anywhere">
      <div className="meta flex flex-wrap items-center justify-between gap-2 text-[11.5px] text-muted">
        <span className="bi-num inline-flex items-center gap-1.5">
          <span>{user.payload.reanalysisOf ? '重新分析' : '提问'}</span>
          <span aria-hidden="true">·</span>
          <time dateTime={user.at}>{shortTime(user.at)}</time>
        </span>
        {limited.length > 0 && (
          <span className="inline-flex min-w-0 items-center gap-1 rounded-md bg-[var(--bi-teal-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--bi-teal)]">
            <Database className="h-3 w-3 shrink-0" aria-hidden="true" />
            <span>限定：{limited.map((d) => d.name).join('、')}</span>
          </span>
        )}
      </div>
      <div className="bubble user text-[16px] leading-snug font-semibold tracking-tight whitespace-pre-wrap text-foreground">
        {bubbleText(user.payload)}
      </div>
    </div>
  )
}

/** The assistant's reply to one message: who, when, how far it got, and what it found. */
export function AssistantTurn({ turn, ctx }: { turn: Turn; ctx: TurnContext }) {
  const engine = turn.replies.find((e) => typeof e.payload.engine === 'string')?.payload.engine
  const running = turn.status === 'running'
  // Steps start open while the assistant works; the user's own toggle wins after that.
  const [toggled, setToggled] = useState<boolean | null>(null)
  const open =
    turn.steps.length > 0 &&
    (toggled ?? (running && !turn.replies.some((e) => e.type === 'plan_proposed')))
  const replies = visibleReplies(turn)
  const asked = typeof turn.user?.payload.text === 'string' ? turn.user.payload.text : ''
  const fresh = turn.user?.payload.fresh === true
  const file = messageDatasets(turn.user).some((d) => isQuestionFile(d.key))

  const statusDot =
    turn.status === 'error'
      ? 'bg-danger'
      : turn.status === 'running'
        ? 'bg-foreground animate-pulse'
        : turn.status === 'confirm' || turn.status === 'clarify'
          ? 'bg-warning'
          : turn.status === 'stopped'
            ? 'bg-muted'
            : 'bi-dot-teal'

  return (
    <article
      className={`assistant ${turn.status} flex flex-col gap-3.5`}
      aria-label="智析助手的回复"
    >
      <header className="assistant-head flex flex-wrap items-center gap-2">
        <span
          className="who inline-flex h-6 w-6 shrink-0 items-center justify-center rounded-md bg-accent text-accent-foreground"
          aria-hidden="true"
        >
          <Sparkles className="h-3.5 w-3.5" />
        </span>
        <span className="name text-[13.5px] font-semibold text-foreground">智析助手</span>
        {(turn.steps.length > 0 ||
          running ||
          turn.status === 'error' ||
          turn.status === 'interrupted') && (
          <span
            className="status inline-flex items-center gap-1.5 rounded-full border border-separator bg-surface px-2.5 py-0.5 text-[11.5px] font-medium text-muted"
            role={running ? 'status' : undefined}
          >
            <span className={`h-1.5 w-1.5 rounded-full ${statusDot}`} aria-hidden="true" />
            <span>{TURN_STATUS[turn.status]}</span>
          </span>
        )}
        {typeof engine === 'string' && (
          <span className="max-w-44 truncate text-xs text-muted" title={engine}>
            解析 · {engine}
          </span>
        )}
        {turn.at && (
          <time dateTime={turn.at} className="bi-num text-xs text-muted">
            {shortTime(turn.at)}
          </time>
        )}

        <OperationButton id={operationOf(turn)} />
        <div className="ml-auto flex items-center gap-1.5">
          {ctx.onFocusArtifact && (
            <button
              type="button"
              onClick={ctx.onFocusArtifact}
              className={`inline-flex cursor-pointer items-center gap-1 rounded-md border px-2 py-0.5 text-[11.5px] font-medium transition-colors ${
                ctx.artifactActive
                  ? 'border-border bg-surface text-foreground shadow-2xs'
                  : 'border-separator bg-transparent text-muted hover:bg-surface hover:text-foreground'
              }`}
            >
              <FileText className="h-3 w-3" aria-hidden="true" />
              <span>右侧研报</span>
            </button>
          )}
          {turn.steps.length > 0 && (
            <button
              type="button"
              className="link steps-toggle inline-flex cursor-pointer items-center gap-1 rounded-md border border-separator bg-surface px-2 py-0.5 text-[11.5px] font-medium text-muted transition-colors hover:border-border hover:text-foreground"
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
          )}
        </div>
      </header>

      {open && (
        <ol
          className="steps m-0 flex list-none flex-col gap-1.5 rounded-xl border border-separator bg-surface px-3.5 py-2.5 text-xs"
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

      <div className="assistant-body flex flex-col gap-4">
        {replies.map((e) =>
          e.type === 'dialogue' ? (
            <DialogueReply key={e.seq} payload={e.payload} ctx={ctx} />
          ) : (
            <EventCard
              key={e.seq}
              event={e}
              planNodes={ctx.planNodes}
              planConfirmed={ctx.planConfirmed}
              planActions={ctx.planActions}
              datasetNames={ctx.datasetNames}
              turn={{ asked, fresh, status: turn.status, file }}
              business={ctx.business}
              onAsk={ctx.onAsk}
              onRevise={ctx.busy ? undefined : ctx.onRevise}
              onSaved={ctx.onSaved}
              savedQuestions={ctx.savedQuestions}
              canBuildDashboards={ctx.canBuildDashboards}
              onOpenDashboard={ctx.onOpenDashboard}
              onOpenAnalysis={ctx.onOpenAnalysis}
              alertsAs={ctx.alertsAs}
              onOpenAlert={ctx.onOpenAlert}
            />
          ),
        )}
        {running && !open && replies.length === 0 && (
          <p className="thinking m-0 flex items-center gap-2 text-sm text-muted">
            <Spinner size="sm" />
            <span>
              {turn.steps.find((step) => step.state === 'running')?.label ??
                (turn.replies.length ? '正在回复' : '正在理解问题')}
              …
            </span>
          </p>
        )}
      </div>
    </article>
  )
}
