import './goals.css'
import { amount as formatAmount } from '../../lib/goalProgress'
import { Button } from '@heroui/react'
import { ArrowRight, CalendarDays, RefreshCw } from 'lucide-react'
import { useEffect, useState } from 'react'
import {
  goals,
  visibleGoals,
  pairAmounts,
  actions,
  verbs,
  versionNames,
  type GoalAmount,
  type GoalCandidate,
  type GoalHistory,
  type GoalCapabilities,
  type GoalPlan,
  type GoalVersion,
  type VisibleGoal,
} from '../../lib/goals'
import { ConfirmDialog, PageShell, PageHeader, BiSelect } from '../ui'
import { Field } from '../Field'
import { GoalProgressPanel } from './GoalProgressPanel'
import { NewGoal, GrantGoal, ImportGoal, goalProblem, useGoalAction } from './GoalForms'

type Workspace = { plans: GoalPlan[]; choices: GoalCandidate[]; visible: VisibleGoal[] }
type Selection = {
  planId: string
  month: string
  metric: string
  org: string
  manage: boolean
  visible?: VisibleGoal
}

function planOptions({ plans, choices, visible }: Workspace) {
  const result: Selection[] = plans.map((p) => {
    const live = visible.find((v) => v.planId === p.planId)
    const c =
      live ?? choices.find((x) => x.metricKey === p.metricKey && x.orgDimension === p.orgDimension)
    return {
      planId: p.planId,
      month: p.month,
      metric: c?.metricName ?? p.metricKey,
      org: c?.orgName ?? p.orgDimension,
      manage: true,
      visible: live,
    }
  })
  for (const v of visible)
    if (!result.some((p) => p.planId === v.planId))
      result.push({
        planId: v.planId,
        month: v.month,
        metric: v.metricName,
        org: v.orgName,
        manage: false,
        visible: v,
      })
  return result
}

export function GoalsPage({ user, access }: { user: string; access: GoalCapabilities }) {
  const [generation, reload] = useState(0)
  const [picked, pick] = useState('')
  const [workspace, load] = useState<Workspace>()
  const [create, open] = useState(false)
  const [error, problem] = useState('')
  const [search, filter] = useState('')
  useEffect(() => {
    let active = true
    Promise.all([goals.list(), goals.candidates(), visibleGoals()]).then(
      ([plans, choices, visible]) => {
        if (active) load({ plans, choices, visible })
      },
      (e: unknown) => {
        if (active) problem(goalProblem(e))
      },
    )
    return () => {
      active = false
    }
  }, [generation])
  function refresh(id: string) {
    pick(id)
    problem('')
    load(undefined)
    open(false)
    filter('')
    reload((n) => n + 1)
  }
  const items = workspace
    ? planOptions(workspace).filter((x) =>
        (x.month + x.org + x.metric).toLowerCase().includes(search.trim().toLowerCase()),
      )
    : []
  const selected = items.find((x) => x.planId === picked) ?? items[0]
  return (
    <PageShell ariaLabel="经营目标" className="bi-goals-page text-sm">
      <PageHeader
        title="经营目标"
        subtitle="按组织管理月度目标，核对计划版本和实际进度。"
        actions={
          <>
            <Button size="sm" variant="outline" onPress={() => refresh(picked)}>
              <RefreshCw aria-hidden size={14} />
              刷新
            </Button>
            {access.canCreate && (
              <Button size="sm" isDisabled={!workspace} onPress={() => open(true)}>
                新建计划
              </Button>
            )}
          </>
        }
      />
      {error && (
        <p role="alert" className="notice bad">
          {error}
        </p>
      )}
      {!workspace && !error && <p role="status">正在读取计划…</p>}
      {workspace && (
        <div className="grid min-w-0 gap-6 lg:grid-cols-[minmax(200px,260px)_minmax(0,1fr)]">
          <div className="min-w-0">
            <Field label="查找月度计划">
              {(id) => (
                <input
                  type="search"
                  id={id}
                  placeholder="按月份、指标或组织维度"
                  value={search}
                  onChange={(e) => filter(e.target.value)}
                />
              )}
            </Field>
            <div
              className="mt-3 max-h-60 overflow-y-auto lg:max-h-[65vh]"
              aria-label="计划列表"
              role="group"
            >
              {items.map((p) => (
                <button
                  type="button"
                  key={p.planId}
                  aria-pressed={selected?.planId === p.planId}
                  onClick={() => pick(p.planId)}
                  className="flex w-full min-w-0 cursor-pointer flex-col gap-1 border-0 border-l-3 border-l-transparent bg-transparent px-3 py-3 text-left text-sm text-foreground hover:bg-surface-secondary aria-pressed:border-l-accent aria-pressed:bg-surface-secondary"
                >
                  <span className="break-all font-medium">
                    {p.metric} · {p.org}
                  </span>
                  <span className="bi-num flex items-center gap-1 text-xs text-muted">
                    <CalendarDays size={13} aria-hidden />
                    {p.month} · {p.visible ? '已发布' : p.manage ? '管理中' : '查看'}
                  </span>
                </button>
              ))}
              {!items.length && (
                <p className="text-muted">{search ? '未找到匹配计划。' : '暂无授权计划。'}</p>
              )}
            </div>
          </div>
          {selected ? (
            <div className="min-w-0" key={selected.planId}>
              {selected.manage ? (
                <Manager planId={selected.planId} user={user} done={refresh} />
              ) : (
                <h3 className="mb-4 text-base font-semibold">
                  {selected.month} · {selected.metric}
                </h3>
              )}
              {selected.visible && access.progressEnabled && (
                <GoalProgressPanel plan={selected.visible} />
              )}
              {selected.visible && !access.progressEnabled && (
                <PublishedGoal plan={selected.visible} />
              )}
            </div>
          ) : (
            <div className="rounded-lg border border-separator p-8 text-muted">
              {access.canCreate
                ? '选择已发布的正向金额指标和组织维度，新建首个月度计划。'
                : '获得计划授权后可在这里查看目标。'}
            </div>
          )}
        </div>
      )}
      {create && workspace && (
        <NewGoal close={() => open(false)} choices={workspace.choices} done={refresh} />
      )}
    </PageShell>
  )
}

function PublishedGoal({ plan }: { plan: VisibleGoal }) {
  const [org, select] = useState(plan.orgIds[0] ?? '')
  const [values, set] = useState<{ orgId: string; target: string | null }>()
  const [error, problem] = useState('')
  useEffect(() => {
    let active = true
    goals.published(plan.planId, org).then(
      (v) => {
        if (active) set(v)
      },
      (e: unknown) => {
        if (active) problem(goalProblem(e))
      },
    )
    return () => {
      active = false
    }
  }, [plan, org])
  return (
    <section className="mt-5">
      <h3 className="text-[15px] font-semibold">当前目标（元）</h3>
      {error && <p role="alert">{error}</p>}
      <Field label="查看组织">
        {(id) => (
          <BiSelect
            id={id}
            value={org}
            onChange={(e) => {
              select(e.target.value)
              set(undefined)
              problem('')
            }}
          >
            {plan.orgIds.map((o) => (
              <option key={o}>{o}</option>
            ))}
          </BiSelect>
        )}
      </Field>
      {values && values.orgId === org && (
        <p className="bi-num mt-3 text-xl font-semibold">
          {values.target == null ? '未配置' : formatAmount(values.target)}
        </p>
      )}
    </section>
  )
}

function Manager({
  planId,
  user,
  done,
}: {
  planId: string
  user: string
  done: (id: string) => void
}) {
  const [history, set] = useState<GoalHistory>()
  const [error, problem] = useState('')
  const [panel, open] = useState<'grant' | 'import' | null>(null)
  const [focus, select] = useState<number>()
  useEffect(() => {
    let active = true
    goals.history(planId).then(
      (h) => {
        if (active) set(h)
      },
      (e: unknown) => {
        if (active) problem(goalProblem(e))
      },
    )
    return () => {
      active = false
    }
  }, [planId])
  if (error)
    return (
      <p role="alert" className="notice bad">
        {error}
      </p>
    )
  if (!history) return <p role="status">读取计划修订…</p>
  const { plan, versions } = history
  const active = versions.find((v) => v.eventNo === plan.headEvent)
  const chosen =
    versions.find((v) => v.revision === focus) ??
    versions.find((v) => v.revision === plan.openRev) ??
    active ??
    versions[0]
  const modal = { history, user, done, close: () => open(null) }
  return (
    <section className="mb-5 min-w-0">
      <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
        <div>
          <h3 className="m-0 text-base font-semibold">
            {history.metricName} · {history.orgName}
          </h3>
          <p className="bi-num mt-1 text-xs text-muted">
            {plan.month} ·{' '}
            {active?.kind === 'SET'
              ? '生效版本 V' + active.revision
              : active
                ? '目标已撤销'
                : '尚无生效版本'}
            {plan.openRev ? ' · 候选 V' + plan.openRev : ''}
          </p>
        </div>
        <div className="flex flex-wrap gap-2">
          {history.administer && (
            <Button variant="outline" size="sm" onPress={() => open('grant')}>
              计划授权
            </Button>
          )}
          {history.manage && !plan.openRev && (
            <Button size="sm" variant="outline" onPress={() => open('import')}>
              {active ? '导入调整' : '导入目标'}
            </Button>
          )}
        </div>
      </div>
      <details className="mb-4 text-xs text-muted">
        <summary className="cursor-pointer">完整组织编码 · {history.orgIds.length}</summary>
        <p className="mt-2 break-all">{history.orgIds.join('、')}</p>
      </details>
      {chosen ? (
        <>
          <div className="mb-3 flex flex-wrap gap-1" role="group" aria-label="修订版本">
            {versions.map((v) => (
              <Button
                size="sm"
                key={v.revision}
                aria-pressed={chosen === v}
                variant={chosen === v ? 'primary' : 'ghost'}
                onPress={() => select(v.revision)}
              >
                V{v.revision} · {versionLabel(v)}
              </Button>
            ))}
          </div>
          <VersionPanel
            key={chosen.revision}
            history={history}
            item={chosen}
            user={user}
            done={done}
          />
          <details className="mt-5 border-t border-separator pt-4">
            <summary className="cursor-pointer font-semibold">审批时间线</summary>
            <ol className="mt-3 space-y-2">
              {history.actions.map((a) => (
                <li
                  key={a.revision + '-' + a.seq}
                  className="flex flex-wrap items-baseline gap-3 text-sm"
                >
                  <span className="bi-num text-xs text-muted">
                    {new Date(a.at).toLocaleString()}
                  </span>
                  <span>
                    V{a.revision} ·{' '}
                    {a.operation === 'create'
                      ? '建立草稿'
                      : (verbs[a.operation as keyof typeof verbs] ?? a.operation)}
                  </span>
                  <span className="text-muted">{a.actor}</span>
                </li>
              ))}
            </ol>
          </details>
        </>
      ) : (
        <p className="rounded-lg border border-separator p-5 text-muted">
          尚无可查看的修订。录入人员可上传月度目标，校验后进入草稿。
        </p>
      )}
      {panel === 'grant' && <GrantGoal {...modal} />}
      {panel === 'import' && <ImportGoal {...modal} />}
    </section>
  )
}

function versionLabel(v: GoalVersion) {
  return (v.kind === 'WITHDRAW' ? '撤销 · ' : '') + versionNames[v.state]
}

function VersionPanel({
  history: h,
  item: v,
  user,
  done,
}: {
  history: GoalHistory
  item: GoalVersion
  user: string
  done: (id: string) => void
}) {
  const alternatives = h.versions.filter(
    (x) => x.revision !== v.revision && x.state === 'PUBLISHED' && x.kind === 'SET',
  )
  const [compare, choose] = useState(alternatives[0]?.revision ?? 0)
  const [values, set] = useState<{ rev: number; current: GoalAmount[]; base: GoalAmount[] }>()
  const [failure, problem] = useState('')
  const [confirm, ask] = useState<keyof typeof verbs | 'SET' | 'WITHDRAW'>()
  const [reason, explain] = useState('')
  const { run, busy, error } = useGoalAction()
  const p = h.plan
  useEffect(() => {
    let active = true
    Promise.all([
      goals.amounts(p.planId, v.revision),
      compare ? goals.amounts(p.planId, compare) : Promise.resolve([]),
    ]).then(
      ([current, base]) => {
        if (active) set({ rev: compare, current, base })
      },
      (e: unknown) => {
        if (active) problem(goalProblem(e))
      },
    )
    return () => {
      active = false
    }
  }, [compare, p.planId, v.revision])
  const available = actions(h, v, user)
  const copy =
    h.manage && !p.openRev && v.kind === 'SET' && v.state === 'PUBLISHED'
      ? v.eventNo === p.headEvent
        ? 'WITHDRAW'
        : 'SET'
      : null
  const restoring = confirm === 'SET' || confirm === 'WITHDRAW'
  const selected =
    confirm === 'SET'
      ? '从此版恢复为草稿'
      : confirm === 'WITHDRAW'
        ? '发起撤销'
        : confirm
          ? verbs[confirm]
          : ''
  const enabled = values?.rev === compare && !failure
  return (
    <div className="min-w-0">
      <p className="mb-1 text-sm font-medium">{v.reason}</p>
      <p className="bi-num mb-3 break-words text-xs text-muted">
        批次 {v.sourceBatch} · 录入 {v.creator}
        {v.approvedBy ? ' · 审核 ' + v.approvedBy : ''}
        {v.effectiveAt ? ' · 生效于 ' + new Date(v.effectiveAt).toLocaleString() : ''}
      </p>
      {v.kind === 'WITHDRAW' && (
        <p className="mb-2">本版撤销目标。下表显示撤销前的金额，撤销生效后不再使用。</p>
      )}
      {alternatives.length > 0 && (
        <Field label="对照已发布版本">
          {(id) => (
            <BiSelect
              id={id}
              value={compare}
              onChange={(e) => {
                choose(Number(e.target.value))
                problem('')
                ask(undefined)
              }}
            >
              <option value="0">不对照</option>
              {alternatives.map((a) => (
                <option key={a.revision} value={a.revision}>
                  V{a.revision} · {a.reason}
                </option>
              ))}
            </BiSelect>
          )}
        </Field>
      )}
      {failure && (
        <p role="alert" className="notice bad">
          {failure}
        </p>
      )}
      {enabled && (
        <div className="bi-table-wrap my-3 max-h-72">
          <table className="bi-table bi-goals-amounts" aria-label="版本金额对照">
            <thead>
              <tr>
                <th>组织</th>
                <th>上级</th>
                <th>V{v.revision}（元）</th>
                {compare > 0 && (
                  <>
                    <th>V{compare}（元）</th>
                    <th>差额（元）</th>
                  </>
                )}
              </tr>
            </thead>
            <tbody>
              {pairAmounts(values.current, values.base).map((row) => (
                <tr key={row.org}>
                  <td>{row.org}</td>
                  <td>{row.now?.parentCode || row.before?.parentCode || '—'}</td>
                  <td className="bi-num">{row.now ? formatAmount(row.now.amount) : '未配置'}</td>
                  {compare > 0 && (
                    <>
                      <td className="bi-num">
                        {row.before ? formatAmount(row.before.amount) : '未配置'}
                      </td>
                      <td className="bi-num">{formatAmount(row.diff)}</td>
                    </>
                  )}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {v.state === 'SUBMITTED' && user === v.creator && (
        <p className="mb-2 text-xs text-muted">请由另一位复核人员审核。</p>
      )}
      {enabled && (
        <div className="flex flex-wrap gap-2">
          {available.map((cmd) => (
            <Button
              key={cmd}
              size="sm"
              variant="outline"
              aria-haspopup="dialog"
              onPress={() => ask(cmd)}
            >
              {verbs[cmd]}
              <ArrowRight aria-hidden size={13} />
            </Button>
          ))}
          {copy && (
            <Button size="sm" variant="outline" aria-haspopup="dialog" onPress={() => ask(copy)}>
              {copy === 'SET' ? '恢复为新草稿' : '发起撤销'}
            </Button>
          )}
        </div>
      )}
      {confirm && (
        <ConfirmDialog
          title={selected}
          name={`${h.metricName} · ${p.month} · V${v.revision}`}
          description={
            restoring
              ? '将生成新草稿，需要再次审核发布，当前生效版本不变。'
              : confirm === 'publish'
                ? '发布将立即生效，历史版本保持不变。'
                : '请核对当前修订和金额。'
          }
          action="确认操作"
          danger={confirm === 'cancel' || confirm === 'WITHDRAW' || confirm === 'reject'}
          busy={busy}
          disabled={!enabled || (restoring && !reason.trim())}
          onClose={() => {
            ask(undefined)
            explain('')
          }}
          onConfirm={() =>
            void run(confirm + ':' + reason, async (key) => {
              if (confirm === 'SET' || confirm === 'WITHDRAW')
                await goals.copy(p, v, confirm, reason, key)
              else await goals.transition(p, v, confirm, key)
              ask(undefined)
              done(p.planId)
            })
          }
        >
          {restoring && (
            <Field label="操作理由">
              {(id) => (
                <input
                  id={id}
                  required
                  disabled={busy}
                  value={reason}
                  onChange={(e) => explain(e.target.value)}
                />
              )}
            </Field>
          )}
          {error && (
            <p role="alert" className="text-danger">
              {error}
            </p>
          )}
        </ConfirmDialog>
      )}
    </div>
  )
}
