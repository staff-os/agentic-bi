import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import type { DashboardSummary } from '../../lib/dashboard'
import type { VisibleGoal } from '../../lib/goals'
import {
  amount,
  percent,
  progressById,
  progressPost,
  progressRead,
  progressRequest,
  goalWidget,
  type ProgressRow,
  type GoalMode,
  type ProgressView,
  type ProgressRequest,
} from '../../lib/goalProgress'
import { BiSelect, BiDialog } from '../ui'

const labels: Record<string, string> = {
  ORIGINAL: '原计划',
  CURRENT: '现行计划',
  AS_OF: '历史计划',
  NO_TARGET: '未配置目标',
  NO_ACTUAL: '缺少实绩',
  INCOMPLETE: '实绩不完整',
  HOLD: '暂停判断',
  NOT_STARTED: '尚未开始',
  ZERO_TARGET: '目标为零，不计算比例',
  FRESHNESS_UNKNOWN: '完整水位待确认',
  QUALITY_INCOMPLETE: '质量检查覆盖不足',
  QUALITY_HOLD: '质量策略暂停',
  QUALITY_WARNING: '质量检查有风险',
  DATA_LATE: '数据延迟',
  CONTROL_PENDING: '对账待复核',
  CONTROL_FAILED: '对账不一致',
  INCOMPLETE_RESULT: '未取得完整金额',
  NO_CURVE: '未配置进度曲线，无法判断快慢',
  REVIEW: '进度待核实',
  BEHIND: '落后计划',
  AHEAD: '领先计划',
  ON_TRACK: '符合计划',
  MATCHED: '一致',
  MISMATCH: '不一致',
  NOT_REQUIRED: '未要求对账',
  PENDING: '待核对',
  FULL: '完整',
  PARTIAL: '部分',
  NONE: '无覆盖',
  PASS: '通过',
  FAIL: '失败',
  UNKNOWN: '未知',
  UNCHECKED: '未检查',
}
function label(s: string) {
  return labels[s] ?? '待确认'
}
function Numbers({ row: r }: { row: ProgressRow }) {
  const extra = r.excess != null && r.excess !== '0.00'
  return (
    <section
      aria-label={label(r.selector)}
      className="flex min-w-0 flex-col gap-2 border-t border-separator pt-3"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <strong>
          {label(r.selector)}
          {r.revision != null ? ' · v' + r.revision : ''}
        </strong>
        <span className="text-xs text-muted">
          {r.state === 'OK' ? r.pace && label(r.pace) : label(r.state)}
        </span>
      </div>
      <dl className="m-0 grid grid-cols-[repeat(auto-fit,minmax(115px,1fr))] gap-3">
        {[
          ['达成率', percent(r.attainment)],
          ['实际金额', amount(r.actual)],
          ['月度目标', amount(r.target)],
          [extra ? '超额完成' : '全月还差', amount(extra ? r.excess : r.remaining)],
        ].map(([k, v]) => (
          <div key={k} className="min-w-0">
            <dt className="text-xs text-muted">{k}</dt>
            <dd className="bi-num m-0 text-base font-semibold break-all">{v}</dd>
          </div>
        ))}
      </dl>
      {r.plannedToDate != null && (
        <div className="bi-num text-xs text-muted">
          截至当日计划 {amount(r.plannedToDate)} · 进度差额 {amount(r.paceVariance)}
        </div>
      )}
    </section>
  )
}

function ProgressBody({ view }: { view: ProgressView }) {
  const r = view.result
  const reasons = [...new Set(r.rows.flatMap((row) => row.riskCodes))]
  return (
    <div className="flex min-w-0 flex-col gap-3">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <strong className="text-base">
          {view.orgId} · {view.metricName}
        </strong>
        <span className="bi-num text-xs text-muted">
          {view.month} 月度目标 · 单位 {r.unit}
        </span>
      </div>
      {r.rows.map((row, i) => (
        <Numbers key={i} row={row} />
      ))}
      {reasons.length > 0 && (
        <div role="note" className="border-l-2 border-separator pl-3 text-xs text-muted">
          {reasons.map(label).join(' · ')}，暂停自动评价
        </div>
      )}
      <details className="text-xs text-muted">
        <summary className="cursor-pointer">
          核对依据 · {r.throughDate ? '实绩截至 ' + r.throughDate : '计划期尚未开始'}
        </summary>
        <div className="bi-num mt-2 space-y-1 break-words">
          <div>
            指标口径 {r.evidence.caliberId} · 组织版本 {r.evidence.orgRev.slice(0, 10)}
          </div>
          <div>
            完整水位 {r.dataThrough ?? '待确认'} · 质量 {label(r.evidence.quality)}（
            {label(r.evidence.coverage)}） · 财务 {label(r.evidence.reconciliation)}
          </div>
          {r.rows.map((row, i) => (
            <div key={i}>
              {label(row.selector)}生效时间{' '}
              {row.effectiveAt ? new Date(row.effectiveAt).toLocaleString() : '—'}
            </div>
          ))}
          <div>读取于 {new Date(r.observedAt).toLocaleString()}。历史计划按当前可见数据重算。</div>
        </div>
      </details>
    </div>
  )
}

function Pin({
  request,
  reference,
  open,
}: {
  request?: ProgressRequest
  reference?: string
  open?: (id: string) => void
}) {
  const [shown, show] = useState(false)
  const [boards, setBoards] = useState<DashboardSummary[]>([])
  const [selected, select] = useState('')
  const [title, setTitle] = useState('')
  const [error, setError] = useState('')
  const [saved, setSaved] = useState('')
  const [busy, setBusy] = useState(false)
  async function start() {
    setBusy(true)
    setError('')
    try {
      const all = (await api.dashboards.list()).filter((b) => b.canEdit)
      setBoards(all)
      select(all[0]?.id ?? '')
      show(true)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  async function save() {
    if (busy || (!selected && !title.trim())) return
    setBusy(true)
    setError('')
    try {
      const ref =
        reference ?? (await progressPost<{ goalRef: string }>('references', request)).goalRef
      const id = selected || (await api.dashboards.create(title.trim())).id
      select(id)
      await api.dashboards.addWidget(id, goalWidget(ref))
      setSaved(id)
      show(false)
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className="flex flex-wrap items-center gap-2">
      <Button size="sm" variant="secondary" onPress={() => void start()} isDisabled={busy}>
        添加到看板
      </Button>
      {saved && (
        <span role="status" className="text-sm">
          已加入草稿{' '}
          {open && (
            <button type="button" className="underline" onClick={() => open(saved)}>
              打开看板
            </button>
          )}
        </span>
      )}
      {!shown && error && <span role="alert">{error}</span>}
      {shown && (
        <BiDialog
          title="添加经营目标进度"
          busy={busy}
          action={{
            label: '加入草稿',
            form: 'bi-add-goal-progress',
            disabled: !selected && !title.trim(),
          }}
          onClose={() => {
            if (!busy) show(false)
          }}
        >
          <form
            id="bi-add-goal-progress"
            className="flex flex-col gap-4"
            onSubmit={(e) => {
              e.preventDefault()
              void save()
            }}
          >
            <div className="field">
              <label htmlFor="goal-board">目标看板</label>
              <BiSelect id="goal-board" value={selected} onChange={(e) => select(e.target.value)}>
                <option value="">新建看板</option>
                {boards.map((b) => (
                  <option key={b.id} value={b.id}>
                    {b.title}
                  </option>
                ))}
              </BiSelect>
            </div>
            {!selected && (
              <div className="field">
                <label htmlFor="goal-board-title">看板名称</label>
                <input
                  id="goal-board-title"
                  maxLength={64}
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                />
              </div>
            )}
            <p className="m-0 text-sm text-muted">
              组件按查看者权限重新取数，不跟随看板筛选。现行计划随发布更新，整板导出及此组件订阅暂不可用。
            </p>
            {error && <div role="alert">{error}</div>}
          </form>
        </BiDialog>
      )}
    </div>
  )
}

function Load({
  fetchView,
  reference,
  request,
  open,
  canPin = false,
}: {
  fetchView: () => Promise<ProgressView>
  reference?: string
  request?: ProgressRequest
  open?: (id: string) => void
  canPin?: boolean
}) {
  const [view, setView] = useState<ProgressView | null>(null)
  const [error, setError] = useState('')
  const [retry, refresh] = useState(0)
  const [fetcher] = useState(() => fetchView)
  useEffect(() => {
    let live = true
    fetcher().then(
      (r) => {
        if (live) setView(r)
      },
      () => {
        if (live) setError('目标进度不可用，请核对当前授权、计划版本和数据范围。')
      },
    )
    return () => {
      live = false
    }
  }, [fetcher, retry])
  return (
    <div className="flex min-w-0 flex-col gap-3 text-sm">
      {view ? (
        <ProgressBody view={view} />
      ) : error ? (
        <div role="alert">{error}</div>
      ) : (
        <span role="status">正在核对目标和实绩…</span>
      )}
      <div className="flex flex-wrap items-center gap-3">
        {canPin && view && <Pin request={request} reference={reference} open={open} />}
        {(view || error) && (
          <button
            type="button"
            className="cursor-pointer text-xs text-muted underline"
            onClick={() => {
              setView(null)
              setError('')
              refresh((n) => n + 1)
            }}
          >
            重新核对
          </button>
        )}
      </div>
    </div>
  )
}

export function GoalReferenceCard({
  reference,
  open,
  canPin,
  board = false,
}: {
  reference: string
  open?: (id: string) => void
  canPin?: boolean
  board?: boolean
}) {
  return (
    <section
      aria-label="经营目标核对"
      className={
        board
          ? 'min-w-0 overflow-auto'
          : 'card min-w-0 rounded-xl border border-border bg-surface p-4'
      }
    >
      <div className="mb-2 text-xs font-medium text-[var(--bi-teal)]">
        {board ? '按查看人重新取数 · 不跟随看板筛选' : '经营目标进度 · 按当前权限重算'}
      </div>
      <Load
        key={reference}
        fetchView={() => progressById(reference)}
        reference={reference}
        canPin={canPin}
        open={open}
      />
    </section>
  )
}

export function GoalProgressPanel({ plan }: { plan: VisibleGoal }) {
  return <Controls key={JSON.stringify(plan)} plan={plan} />
}

function Controls({ plan }: { plan: VisibleGoal }) {
  const [org, setOrg] = useState(plan.orgIds[0] ?? '')
  const [mode, setMode] = useState<GoalMode>('CURRENT')
  const [date, setDate] = useState('')
  const [at, setAt] = useState('')
  const [canPin, setCanPin] = useState(false)
  useEffect(() => {
    let live = true
    api.dashboards.capabilities().then(
      (c) => {
        if (live) setCanPin(c.canCreate)
      },
      () => {},
    )
    return () => {
      live = false
    }
  }, [])
  const request =
    org && (mode !== 'AS_OF' || at) ? progressRequest(plan.planId, org, mode, date, at) : null
  return (
    <section aria-label="月度目标达成" className="flex min-w-0 flex-col gap-4">
      <div className="bi-form-grid-3">
        <div className="field">
          <label htmlFor="gp-org">经营组织</label>
          <BiSelect id="gp-org" value={org} onChange={(e) => setOrg(e.target.value)}>
            {plan.orgIds.map((v) => (
              <option key={v}>{v}</option>
            ))}
          </BiSelect>
        </div>
        <div className="field">
          <label htmlFor="gp-mode">对照计划</label>
          <BiSelect id="gp-mode" value={mode} onChange={(e) => setMode(e.target.value as GoalMode)}>
            <option value="CURRENT">现行计划</option>
            <option value="ORIGINAL">原计划</option>
            <option value="BOTH">原计划与现行计划</option>
            <option value="AS_OF">按历史时点</option>
          </BiSelect>
        </div>
        <div className="field">
          <label htmlFor="gp-date">实绩截止日（默认月末或今天）</label>
          <input
            id="gp-date"
            type="date"
            value={date}
            min={plan.month + '-01'}
            onChange={(e) => setDate(e.target.value)}
          />
        </div>
        {mode === 'AS_OF' && (
          <div className="field">
            <label htmlFor="gp-at">计划时点（本机时间）</label>
            <input
              id="gp-at"
              type="datetime-local"
              value={at}
              onChange={(e) => setAt(e.target.value)}
            />
          </div>
        )}
      </div>
      {request ? (
        <Load
          key={JSON.stringify(request)}
          request={request}
          canPin={canPin}
          fetchView={async () => ({
            orgId: org,
            metricName: plan.metricName,
            month: plan.month,
            result: await progressRead(request),
          })}
        />
      ) : (
        <span role="status">请选择组织和计划时点。</span>
      )}
    </section>
  )
}
