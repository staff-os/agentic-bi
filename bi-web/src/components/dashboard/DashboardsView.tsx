import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import { STATUS_LABEL, VISIBILITY_LABEL, type DashboardSummary } from '../../lib/dashboard'
import { formatTime } from '../../lib/datasource'
import type { Catalog } from '../../lib/types'
import { DashboardPage } from './DashboardPage'

type Scope = 'all' | 'mine' | 'shared'

/** Dashboards: the list and one dashboard at a time. */
export function DashboardsView({
  user,
  openId,
  openView = null,
  onAsk,
}: {
  user: string
  /** A dashboard to open directly (e.g. after adding an answer to it). */
  openId?: string | null
  /** The view of a shared link to open that dashboard with. */
  openView?: string | null
  onAsk: (question: string) => void
}) {
  const [open, setOpen] = useState<string | null>(openId ?? null)
  // The link's view applies to the first opening only.
  const [view, setView] = useState<string | null>(openView)
  const [catalog, setCatalog] = useState<Catalog | null>(null)
  const [canCreate, setCanCreate] = useState(false)

  useEffect(() => {
    api.catalog().then(setCatalog, () => setCatalog(null))
    api.dashboards.capabilities().then(
      (c) => setCanCreate(c.canCreate),
      () => setCanCreate(false),
    )
  }, [])

  return (
    <main className="datasources dashboards">
      {open ? (
        <DashboardPage
          id={open}
          me={user}
          canSubscribe={canCreate}
          catalog={catalog}
          onBack={() => {
            setOpen(null)
            setView(null)
          }}
          onAsk={onAsk}
          initialView={open === openId ? view : null}
        />
      ) : (
        <DashboardList user={user} canCreate={canCreate} onOpen={setOpen} />
      )}
    </main>
  )
}

function DashboardList({
  user,
  canCreate,
  onOpen,
}: {
  user: string
  canCreate: boolean
  onOpen: (id: string) => void
}) {
  const [items, setItems] = useState<DashboardSummary[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [q, setQ] = useState('')
  const [scope, setScope] = useState<Scope>('all')
  const [creating, setCreating] = useState(false)

  useEffect(() => {
    api.dashboards.list().then(setItems, (e: Error) => setError(e.message))
  }, [])

  const needle = q.trim().toLowerCase()
  const shown = (items ?? []).filter(
    (d) =>
      (scope === 'all' || (scope === 'mine' ? d.owner === user : d.owner !== user)) &&
      (!needle || d.title.toLowerCase().includes(needle)),
  )
  return (
    <>
      <div className="page-head">
        <h2>看板</h2>
        {canCreate && (
          <button type="button" className="primary" onClick={() => setCreating(true)}>
            新建看板
          </button>
        )}
      </div>
      <p className="muted">
        把常看的指标放在一起。团队每个人打开同一个看板，看到的都是自己数据权限内的数字。
      </p>
      <div className="filters">
        <input
          type="search"
          aria-label="搜索看板"
          placeholder="按名称搜索"
          value={q}
          onChange={(e) => setQ(e.target.value)}
        />
        <select aria-label="范围" value={scope} onChange={(e) => setScope(e.target.value as Scope)}>
          <option value="all">全部</option>
          <option value="mine">我创建的</option>
          <option value="shared">共享给我的</option>
        </select>
      </div>
      {error && <p role="alert">{error}</p>}
      {items === null && !error && <p role="status">加载中…</p>}
      {items && shown.length === 0 && (
        <p className="empty">
          {q || scope !== 'all'
            ? '没有符合条件的看板。'
            : canCreate
              ? '还没有看板。可以在问数里把答案加到看板，或者点「新建看板」。'
              : '还没有共享给你的看板。'}
        </p>
      )}
      {shown.length > 0 && (
        <table className="grid" aria-label="看板列表">
          <thead>
            <tr>
              <th scope="col">名称</th>
              <th scope="col">创建人</th>
              <th scope="col">状态</th>
              <th scope="col">可见范围</th>
              <th scope="col">更新</th>
            </tr>
          </thead>
          <tbody>
            {shown.map((d) => (
              <tr key={d.id}>
                <td>
                  <button type="button" className="link" onClick={() => onOpen(d.id)}>
                    {d.title}
                  </button>
                  <div className="muted small">{d.widgets} 个组件</div>
                </td>
                <td>{d.owner}</td>
                <td>
                  <span className={`badge db-${d.status.toLowerCase()}`}>
                    {STATUS_LABEL[d.status]}
                  </span>
                </td>
                <td>{VISIBILITY_LABEL[d.visibility]}</td>
                <td>{formatTime(d.updatedAt)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {creating && <CreateDialog onCreated={onOpen} onClose={() => setCreating(false)} />}
    </>
  )
}

function CreateDialog({
  onCreated,
  onClose,
}: {
  onCreated: (id: string) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [title, setTitle] = useState('')
  const [description, setDescription] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])
  return (
    <dialog ref={ref} className="publish-dialog" aria-label="新建看板" onClose={onClose}>
      <h3>新建看板</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          if (!title.trim()) {
            setError('请输入看板名称')
            return
          }
          setBusy(true)
          api.dashboards.create(title.trim(), description.trim()).then(
            (v) => onCreated(v.id),
            (err: Error) => {
              setError(err.message)
              setBusy(false)
            },
          )
        }}
      >
        <div className="field">
          <label htmlFor="nd-title">名称</label>
          <input
            id="nd-title"
            maxLength={64}
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>
        <div className="field">
          <label htmlFor="nd-desc">描述（可选）</label>
          <input
            id="nd-desc"
            maxLength={500}
            value={description}
            onChange={(e) => setDescription(e.target.value)}
          />
        </div>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary" disabled={busy}>
            创建
          </button>
        </div>
      </form>
    </dialog>
  )
}
