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
import { AlertDialog } from './AlertDialog'
import { SubscribeDialog } from './SubscribeDialog'

type Dialog =
  | { kind: 'alert'; item?: MonitorItemView }
  | { kind: 'subscription'; item: MonitorItemView; title: string; widgets: Widget[] }
  | null

/** The caller's subscriptions and alert rules (all of them for admins). */
export function MonitorView({
  me,
  focus,
  onOpenDashboard,
  onRan,
}: {
  me: string
  /** An item to show first, e.g. from a message's 查看告警规则. */
  focus: string | null
  onOpenDashboard: (id: string) => void
  /** Called after a run, which may have put messages in the caller's inbox. */
  onRan: () => void
}) {
  const [items, setItems] = useState<MonitorItemView[] | null>(null)
  const [kind, setKind] = useState<ItemKind>('ALERT')
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [canCreate, setCanCreate] = useState(false)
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
      (c) => setCanCreate(c.canCreate),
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
    <section className="monitor-view" aria-label="订阅与告警">
      <div className="page-head">
        <h2>订阅与告警</h2>
        <div className="head-actions">
          {canCreate && catalog && (
            <button type="button" className="primary" onClick={() => setDialog({ kind: 'alert' })}>
              新建告警
            </button>
          )}
        </div>
      </div>
      <div className="tabs" role="tablist" aria-label="类型">
        {(
          [
            ['ALERT', '告警'],
            ['SUBSCRIPTION', '订阅'],
          ] as [ItemKind, string][]
        ).map(([k, label]) => (
          <button
            type="button"
            role="tab"
            key={k}
            aria-selected={kind === k}
            onClick={() => setKind(k)}
          >
            {label}
            {items && ` ${items.filter((i) => i.kind === k).length}`}
          </button>
        ))}
      </div>
      {notice && (
        <p className={`notice ${notice.ok ? 'ok' : 'bad'}`} role={notice.ok ? 'status' : 'alert'}>
          {notice.text}
        </p>
      )}
      {error && <p role="alert">{error}</p>}
      {items === null && !error && <p role="status">加载中…</p>}
      {items && shown.length === 0 && (
        <p className="empty">
          {kind === 'ALERT'
            ? canCreate
              ? '还没有告警规则。点击「新建告警」，或在看板指标卡的「⋯」菜单里设置告警。'
              : '还没有告警规则。'
            : canCreate
              ? '还没有订阅。打开一个已发布的看板，点击「订阅」。'
              : '还没有订阅。'}
        </p>
      )}
      {shown.length > 0 && (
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
                <tr className={i.id === focus ? 'focused' : undefined}>
                  <td>
                    {i.name}
                    {i.owner !== me && <div className="muted small">{i.owner} 创建</div>}
                  </td>
                  <td>
                    {i.spec.type === 'subscription' ? (
                      <button
                        type="button"
                        className="link"
                        onClick={() =>
                          i.spec.type === 'subscription' && onOpenDashboard(i.spec.dashboard)
                        }
                      >
                        {i.target}
                      </button>
                    ) : (
                      i.target
                    )}
                  </td>
                  {kind === 'ALERT' && <td>{i.condition}</td>}
                  <td>{i.cadence}</td>
                  <td>{i.enabled ? shortTime(i.next) : '—'}</td>
                  <td>
                    {i.last ? (
                      <>
                        <span className={`badge run-${i.last.status.toLowerCase()}`}>
                          {RUN_STATUS_LABEL[i.last.status]}
                        </span>{' '}
                        {i.last.summary}
                        <div className="muted small">{shortTime(i.last.createdAt)}</div>
                      </>
                    ) : (
                      <span className="muted">尚未运行</span>
                    )}
                  </td>
                  <td>
                    <span className={i.enabled ? 'badge status-ok' : 'badge warn-badge'}>
                      {itemState(i)}
                    </span>
                    {i.pausedReason && <div className="muted small">{i.pausedReason}</div>}
                    {i.waiting && (
                      <div className="waiting small">
                        <span className="badge warn-badge">等待数据</span> {i.waiting}
                      </div>
                    )}
                  </td>
                </tr>
                <tr className="row-actions-line">
                  <td colSpan={columns}>
                    <div className="row-actions">
                      {i.canEdit && (
                        <>
                          <button
                            type="button"
                            disabled={busy === i.id}
                            onClick={() => void runNow(i)}
                          >
                            {i.kind === 'ALERT' ? '立即检查' : '立即发送'}
                          </button>
                          <button
                            type="button"
                            disabled={busy === i.id}
                            onClick={() => void toggle(i)}
                          >
                            {i.enabled ? '暂停' : '恢复'}
                          </button>
                          <button
                            type="button"
                            disabled={busy === i.id || (i.kind === 'ALERT' && !catalog)}
                            onClick={() => void edit(i)}
                          >
                            编辑
                          </button>
                        </>
                      )}
                      <button
                        type="button"
                        aria-expanded={runsOf?.id === i.id}
                        onClick={() => showRuns(i)}
                      >
                        运行记录
                      </button>
                      {i.canEdit && (
                        <button type="button" className="danger" onClick={() => setConfirm(i)}>
                          删除
                        </button>
                      )}
                    </div>
                    {confirm?.id === i.id && (
                      <div className="confirm" role="alertdialog" aria-label="确认删除">
                        <p>删除「{i.name}」？已发出的消息会保留，运行记录会一并删除。</p>
                        <button type="button" onClick={() => setConfirm(null)}>
                          取消
                        </button>
                        <button
                          type="button"
                          className="danger"
                          disabled={busy === i.id}
                          onClick={() => void remove(i)}
                        >
                          删除
                        </button>
                      </div>
                    )}
                    {runsOf?.id === i.id && <Runs runs={runsOf.runs} />}
                  </td>
                </tr>
              </Fragment>
            ))}
          </tbody>
        </table>
      )}
      {dialog?.kind === 'alert' && catalog && (
        <AlertDialog
          me={me}
          catalog={catalog}
          initial={
            dialog.item && dialog.item.spec.type === 'alert'
              ? alertForm(dialog.item.name, dialog.item.spec)
              : newAlert(catalog.metrics[0]?.key ?? '', me)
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
  if (runs === null) return <p role="status">加载中…</p>
  if (runs.length === 0) return <p className="muted">还没有运行记录。</p>
  return (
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
            <td>{shortTime(r.createdAt)}</td>
            <td>{r.manual ? '手动' : '定时'}</td>
            <td>
              <span className={`badge run-${r.status.toLowerCase()}`}>
                {RUN_STATUS_LABEL[r.status]}
              </span>{' '}
              {r.summary}
            </td>
            <td>
              <ul className="plain">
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
  )
}
