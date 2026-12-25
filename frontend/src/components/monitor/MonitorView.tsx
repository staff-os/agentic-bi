import { LineageButton } from '../LineageCenter'
import { Alert, Button, Spinner } from '@heroui/react'
import { BellRing, History, Pause, Pencil, Play, Plus, Trash2 } from 'lucide-react'
import { Fragment, useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { visibleSpec, type Widget } from '../../lib/dashboard'
import {
  RUN_STATUS_LABEL,
  alertForm,
  itemState,
  newAlert,
  shortTime,
  subscriptionForm,
  type ItemKind,
  type MonitorItemView,
  type MonitorRun,
} from '../../lib/monitor'
import type { Catalog } from '../../lib/types'
import { EmptyState, PageHeader, StatusChip } from '../ui'
import { ReportSchedules, MonitorMail } from './ReportSchedules'
import { AlertDialog } from './AlertDialog'
import { IncidentList } from './IncidentList'
import { SubscribeDialog } from './SubscribeDialog'

type MonitorTab = ItemKind | 'REPORT' | 'INCIDENT'

type Dialog =
  | { kind: 'alert'; item?: MonitorItemView }
  | { kind: 'subscription'; item: MonitorItemView; title: string; widgets: Widget[] }
  | null

/** The caller's subscriptions and alert rules (all of them for admins). */
export function MonitorView({
  me,
  focus,
  incident = null,
  onOpenDashboard,
  onRan,
}: {
  me: string
  /** An item to show first, e.g. from a message's 查看告警规则. */
  focus: string | null
  /** An anomaly to show first, from a message's 跟踪处理. */
  incident?: string | null
  onOpenDashboard: (id: string) => void
  /** Called after a run, which may have put messages in the caller's inbox. */
  onRan: () => void
}) {
  const [items, setItems] = useState<MonitorItemView[] | null>(null)
  const [kind, setKind] = useState<MonitorTab>(incident ? 'INCIDENT' : 'ALERT')
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [canCreate, setCanCreate] = useState(false)
  const [analyze, setAnalyze] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<{ ok: boolean; text: string } | null>(null)
  const [runsOf, setRunsOf] = useState<{ id: string; runs: MonitorRun[] | null } | null>(null)
  const [dialog, setDialog] = useState<Dialog>(null)
  const [confirm, setConfirm] = useState<MonitorItemView | null>(null)
  const [busy, setBusy] = useState<string | null>(null)
  const [reload, setReload] = useState(0)

  useEffect(() => {
    api.monitor.list().then(
      (all) => {
        setItems(all)
        const hit = focus ? all.find((i) => i.id === focus) : undefined
        if (hit) setKind(hit.kind)
      },
      (e: Error) => setError(e.message),
    )
  }, [reload, focus])
  useEffect(() => {
    api.catalog().then(setCatalog, () => setCatalog(null))
    api.monitor.capabilities().then(
      (c) => {
        setCanCreate(c.canCreate)
        setAnalyze(c.analyzeByDefault)
      },
      () => setCanCreate(false),
    )
  }, [])

  const shown = (items ?? []).filter((i) => i.kind === kind)
  const replace = (v: MonitorItemView) =>
    setItems((all) => (all ?? []).map((i) => (i.id === v.id ? v : i)))

  const act = async (item: MonitorItemView, what: () => Promise<void>) => {
    setBusy(item.id)
    setNotice(null)
    try {
      await what()
    } catch (e) {
      setNotice({ ok: false, text: (e as Error).message })
    } finally {
      setBusy(null)
    }
  }

  const runNow = (item: MonitorItemView) =>
    act(item, async () => {
      const run = await api.monitor.run(item.id)
      replace({ ...item, last: run })
      setNotice({
        ok: run.status !== 'FAILED',
        text: `「${item.name}」${item.kind === 'ALERT' ? '检查' : '发送'}完成：${run.summary}`,
      })
      onRan()
      if (runsOf?.id === item.id) setRunsOf({ id: item.id, runs: null })
      setReload((r) => r + 1)
    })

  const toggle = (item: MonitorItemView) =>
    act(item, async () => {
      replace(await api.monitor.setEnabled(item.id, !item.enabled))
    })

  const remove = (item: MonitorItemView) =>
    act(item, async () => {
      await api.monitor.remove(item.id)
      setItems((all) => (all ?? []).filter((i) => i.id !== item.id))
      setConfirm(null)
      setNotice({ ok: true, text: `已删除「${item.name}」` })
    })

  const edit = (item: MonitorItemView) =>
    act(item, async () => {
      if (item.spec.type === 'alert') {
        setDialog({ kind: 'alert', item })
        return
      }
      const board = await api.dashboards.get(item.spec.dashboard)
      const spec = visibleSpec(board)
      setDialog({
        kind: 'subscription',
        item,
        title: spec?.title ?? item.target,
        widgets: spec?.widgets ?? [],
      })
    })

  const showRuns = (item: MonitorItemView) => {
    if (runsOf?.id === item.id) {
      setRunsOf(null)
      return
    }
    setRunsOf({ id: item.id, runs: null })
    api.monitor.runs(item.id).then(
      (runs) => setRunsOf({ id: item.id, runs }),
      (e: Error) => setNotice({ ok: false, text: e.message }),
    )
  }

  const columns = kind === 'ALERT' ? 7 : 6

  return (
    <section className="monitor-view flex w-full flex-col gap-4" aria-label="订阅与告警">
      <PageHeader
        title="订阅与告警"
        subtitle="按周期自动推送看板摘要，或在核心指标触及阈值时及时预警。"
        actions={
          kind !== 'REPORT' &&
          kind !== 'INCIDENT' &&
          canCreate &&
          catalog && (
            <Button
              type="button"
              variant="primary"
              size="sm"
              className="primary gap-1.5"
              onPress={() => setDialog({ kind: 'alert' })}
            >
              <Plus className="h-4 w-4" aria-hidden="true" />
              <span>新建告警</span>
            </Button>
          )
        }
      />

      <div
        className="tabs inline-flex w-fit items-center gap-1 rounded-xl bg-surface-secondary p-1"
        role="tablist"
        aria-label="类型"
      >
        {(
          [
            ['ALERT', '告警'],
            ['INCIDENT', '异常跟踪'],
            ['SUBSCRIPTION', '订阅'],
            ['REPORT', '经营报告'],
          ] as [MonitorTab, string][]
        ).map(([k, label]) => (
          <button
            type="button"
            role="tab"
            key={k}
            aria-selected={kind === k}
            onClick={() => setKind(k)}
            className={`cursor-pointer rounded-lg border-0 px-3.5 py-1.5 text-xs transition-all ${
              kind === k
                ? 'bg-surface font-semibold text-foreground shadow-2xs'
                : 'bg-transparent font-medium text-muted hover:text-foreground'
            }`}
          >
            {label}
            {k !== 'REPORT' &&
              k !== 'INCIDENT' &&
              items &&
              ` ${items.filter((i) => i.kind === k).length}`}
          </button>
        ))}
      </div>

      {kind === 'REPORT' ? (
        <ReportSchedules me={me} catalog={canCreate ? catalog : null} />
      ) : kind === 'INCIDENT' ? (
        <IncidentList focus={incident} />
      ) : (
        <>
          {notice && (
            <p
              className={`notice m-0 rounded-xl border px-3.5 py-2 text-xs ${
                notice.ok
                  ? 'ok border-success/30 bg-success-soft text-success-soft-foreground'
                  : 'bad border-danger/30 bg-danger-soft text-danger-soft-foreground'
              }`}
              role={notice.ok ? 'status' : 'alert'}
            >
              {notice.text}
            </p>
          )}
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
          {items && shown.length === 0 && (
            <EmptyState
              icon={<BellRing className="h-5 w-5" aria-hidden="true" />}
              title={
                kind === 'ALERT'
                  ? canCreate
                    ? '还没有告警规则。点击「新建告警」，或在看板指标卡的「⋯」菜单里设置告警。'
                    : '还没有告警规则。'
                  : canCreate
                    ? '还没有订阅。打开一个已发布的看板，点击「订阅」。'
                    : '还没有订阅。'
              }
            />
          )}

          {shown.length > 0 && (
            <div className="bi-table-wrap">
              <table className="grid monitor-table" aria-label={kind === 'ALERT' ? '告警' : '订阅'}>
                <thead>
                  <tr>
                    <th scope="col">名称</th>
                    <th scope="col">{kind === 'ALERT' ? '指标' : '看板'}</th>
                    {kind === 'ALERT' && <th scope="col">条件</th>}
                    <th scope="col">{kind === 'ALERT' ? '检查' : '周期'}</th>
                    <th scope="col">下次运行</th>
                    <th scope="col">最近结果</th>
                    <th scope="col">状态</th>
                  </tr>
                </thead>
                <tbody>
                  {shown.map((i) => (
                    <Fragment key={i.id}>
                      <tr className={i.id === focus ? 'focused bg-accent-soft/40' : undefined}>
                        <td>
                          <div className="font-medium text-foreground">{i.name}</div>
                          {i.owner !== me && (
                            <div className="muted small text-xs text-muted">{i.owner} 创建</div>
                          )}
                        </td>
                        <td>
                          {i.spec.type === 'subscription' ? (
                            <button
                              type="button"
                              className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-medium text-accent hover:underline"
                              onClick={() =>
                                i.spec.type === 'subscription' && onOpenDashboard(i.spec.dashboard)
                              }
                            >
                              {i.target}
                            </button>
                          ) : (
                            <span className="text-sm">{i.target}</span>
                          )}
                        </td>
                        {kind === 'ALERT' && (
                          <td className="text-xs text-foreground">{i.condition}</td>
                        )}
                        <td className="text-xs text-muted">{i.cadence}</td>
                        <td className="bi-num text-xs text-muted">
                          {i.enabled ? shortTime(i.next) : '—'}
                        </td>
                        <td>
                          {i.last ? (
                            <div className="flex flex-col gap-0.5 text-xs">
                              <div className="flex flex-wrap items-center gap-1.5">
                                <StatusChip
                                  color={
                                    i.last.status === 'FAILED'
                                      ? 'danger'
                                      : i.last.status === 'TRIGGERED' || i.last.status === 'PARTIAL'
                                        ? 'warning'
                                        : 'success'
                                  }
                                  className={`run-${i.last.status.toLowerCase()}`}
                                >
                                  {RUN_STATUS_LABEL[i.last.status]}
                                </StatusChip>
                                <span>{i.last.summary}</span>
                              </div>
                              <div className="muted small bi-num text-[11px] text-muted">
                                {shortTime(i.last.createdAt)}
                              </div>
                            </div>
                          ) : (
                            <span className="muted text-xs text-muted">尚未运行</span>
                          )}
                        </td>
                        <td>
                          <StatusChip
                            color={i.enabled ? 'success' : 'warning'}
                            className={i.enabled ? 'status-ok' : 'warn-badge'}
                          >
                            {itemState(i)}
                          </StatusChip>
                          {i.pausedReason && (
                            <div className="muted small mt-0.5 text-[11px] text-muted">
                              {i.pausedReason}
                            </div>
                          )}
                          {i.waiting && (
                            <div className="waiting small mt-1 flex items-center gap-1 text-[11px] text-muted">
                              <StatusChip color="warning" className="warn-badge">
                                等待数据
                              </StatusChip>
                              <span>{i.waiting}</span>
                            </div>
                          )}
                        </td>
                      </tr>
                      <tr className="row-actions-line">
                        <td colSpan={columns} className="bg-surface-secondary/35 py-2">
                          <div className="row-actions flex flex-wrap items-center gap-1.5">
                            {(i.owner === me || i.canEdit) && (
                              <LineageButton
                                name={i.name}
                                target={{ kind: i.spec.type, key: i.id, version: i.version }}
                              />
                            )}
                            {i.canEdit && (
                              <>
                                <Button
                                  type="button"
                                  variant="secondary"
                                  size="sm"
                                  className="gap-1"
                                  isDisabled={busy === i.id}
                                  onPress={() => void runNow(i)}
                                >
                                  <Play className="h-3 w-3" aria-hidden="true" />
                                  <span>{i.kind === 'ALERT' ? '立即检查' : '立即发送'}</span>
                                </Button>
                                <Button
                                  type="button"
                                  variant="secondary"
                                  size="sm"
                                  className="gap-1"
                                  isDisabled={busy === i.id}
                                  onPress={() => void toggle(i)}
                                >
                                  <Pause className="h-3 w-3" aria-hidden="true" />
                                  <span>{i.enabled ? '暂停' : '恢复'}</span>
                                </Button>
                                <Button
                                  type="button"
                                  variant="secondary"
                                  size="sm"
                                  className="gap-1"
                                  isDisabled={busy === i.id || (i.kind === 'ALERT' && !catalog)}
                                  onPress={() => void edit(i)}
                                >
                                  <Pencil className="h-3 w-3" aria-hidden="true" />
                                  <span>编辑</span>
                                </Button>
                              </>
                            )}
                            <Button
                              type="button"
                              variant="ghost"
                              size="sm"
                              aria-expanded={runsOf?.id === i.id}
                              className="gap-1"
                              onPress={() => showRuns(i)}
                            >
                              <History className="h-3 w-3" aria-hidden="true" />
                              <span>运行记录</span>
                            </Button>
                            {i.canEdit && (
                              <Button
                                type="button"
                                variant="danger-soft"
                                size="sm"
                                className="danger ml-auto gap-1"
                                onPress={() => setConfirm(i)}
                              >
                                <Trash2 className="h-3 w-3" aria-hidden="true" />
                                <span>删除</span>
                              </Button>
                            )}
                          </div>
                          {confirm?.id === i.id && (
                            <div
                              className="confirm mt-2 flex flex-wrap items-center justify-between gap-2 rounded-xl border border-danger/35 bg-danger-soft/60 p-3 text-xs"
                              role="alertdialog"
                              aria-label="确认删除"
                            >
                              <p className="m-0 text-foreground">
                                删除「{i.name}」？已发出的消息会保留，运行记录会一并删除。
                              </p>
                              <div className="flex items-center gap-1.5">
                                <Button
                                  type="button"
                                  variant="ghost"
                                  size="sm"
                                  onPress={() => setConfirm(null)}
                                >
                                  取消
                                </Button>
                                <Button
                                  type="button"
                                  variant="danger"
                                  size="sm"
                                  className="danger"
                                  isDisabled={busy === i.id}
                                  onPress={() => void remove(i)}
                                >
                                  删除
                                </Button>
                              </div>
                            </div>
                          )}
                          {runsOf?.id === i.id && (
                            <>
                              <Runs runs={runsOf.runs} />
                              <MonitorMail id={i.id} />
                            </>
                          )}
                        </td>
                      </tr>
                    </Fragment>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </>
      )}
      {dialog?.kind === 'alert' && catalog && (
        <AlertDialog
          me={me}
          catalog={catalog}
          initial={
            dialog.item && dialog.item.spec.type === 'alert'
              ? alertForm(dialog.item.name, dialog.item.spec)
              : newAlert(catalog.metrics[0]?.key ?? '', me, analyze)
          }
          editing={dialog.item}
          onSaved={(v) => {
            setKind('ALERT')
            setNotice({
              ok: true,
              text: dialog.item ? `已保存「${v.name}」` : `已新建「${v.name}」`,
            })
            setReload((r) => r + 1)
          }}
          onClose={() => setDialog(null)}
        />
      )}
      {dialog?.kind === 'subscription' && dialog.item.spec.type === 'subscription' && (
        <SubscribeDialog
          me={me}
          dashboard={dialog.item.spec.dashboard}
          title={dialog.title}
          widgets={dialog.widgets}
          filters={null}
          catalog={catalog}
          initial={subscriptionForm(dialog.item.name, dialog.item.spec)}
          editing={dialog.item}
          onSaved={(v) => {
            setNotice({ ok: true, text: `已保存「${v.name}」` })
            setReload((r) => r + 1)
          }}
          onClose={() => setDialog(null)}
        />
      )}
    </section>
  )
}

/** The latest runs and each recipient's outcome. */
function Runs({ runs }: { runs: MonitorRun[] | null }) {
  if (runs === null) {
    return (
      <p role="status" className="m-0 py-2 text-xs text-muted">
        加载中…
      </p>
    )
  }
  if (runs.length === 0) {
    return <p className="muted m-0 py-2 text-xs text-muted">还没有运行记录。</p>
  }
  return (
    <div className="bi-table-wrap mt-2.5">
      <table className="grid runs" aria-label="运行记录">
        <thead>
          <tr>
            <th scope="col">时间</th>
            <th scope="col">方式</th>
            <th scope="col">结果</th>
            <th scope="col">收件人明细</th>
          </tr>
        </thead>
        <tbody>
          {runs.map((r) => (
            <tr key={r.id}>
              <td className="bi-num text-xs text-muted">{shortTime(r.createdAt)}</td>
              <td className="text-xs">{r.manual ? '手动' : '定时'}</td>
              <td className="text-xs">
                <StatusChip
                  color={
                    r.status === 'FAILED'
                      ? 'danger'
                      : r.status === 'TRIGGERED' || r.status === 'PARTIAL'
                        ? 'warning'
                        : 'success'
                  }
                  className={`run-${r.status.toLowerCase()} mr-1.5`}
                >
                  {RUN_STATUS_LABEL[r.status]}
                </StatusChip>
                <span>{r.summary}</span>
              </td>
              <td className="text-xs">
                <ul className="plain m-0 list-none p-0">
                  {r.recipients.map((x) => (
                    <li key={x.user}>
                      {x.user} · {RUN_STATUS_LABEL[x.status]}
                      {x.note ? `（${x.note}）` : ''}
                    </li>
                  ))}
                </ul>
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
