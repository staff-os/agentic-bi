import { Alert, Button, Spinner } from '@heroui/react'
import { LayoutDashboard, Plus, Search } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { STATUS_LABEL, VISIBILITY_LABEL, type DashboardSummary } from '../../lib/dashboard'
import type { Arrival } from '../../lib/dashboardJump'
import { formatTime } from '../../lib/datasource'
import type { Catalog } from '../../lib/types'
import { BiDialog, BiSelect, EmptyState, PageHeader, PageShell, StatusChip } from '../ui'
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
  // The view of the link or jump the dashboard was opened with.
  const [view, setView] = useState<string | null>(openView)
  const [notice, setNotice] = useState<Arrival['notice'] | null>(null)
  // Dashboards the viewer jumped from, the latest last.
  const [trail, setTrail] = useState<{ id: string; title: string; view: string }[]>([])
  const last = trail.at(-1)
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
    <PageShell className="datasources dashboards">
      {open ? (
        <DashboardPage
          key={`${open}:${trail.length}`}
          id={open}
          me={user}
          canSubscribe={canCreate}
          catalog={catalog}
          onBack={() => {
            setOpen(null)
            setView(null)
            setNotice(null)
            setTrail([])
          }}
          onAsk={onAsk}
          initialView={view}
          initialNotice={notice}
          onJump={(to, from) => {
            setTrail([...trail, { id: open, ...from }])
            setView(to.view)
            setNotice(to.notice)
            setOpen(to.dashboard)
          }}
          cameFrom={
            last
              ? {
                  title: last.title,
                  back: () => {
                    setTrail(trail.slice(0, -1))
                    setView(last.view)
                    setNotice(null)
                    setOpen(last.id)
                  },
                }
              : null
          }
        />
      ) : (
        <DashboardList user={user} canCreate={canCreate} onOpen={setOpen} />
      )}
    </PageShell>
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
      <PageHeader
        title="看板"
        subtitle="把常看的指标放在一起。团队每个人打开同一个看板，看到的都是自己数据权限内的数字。"
        actions={
          canCreate && (
            <Button
              type="button"
              variant="primary"
              size="sm"
              className="primary gap-1.5"
              onPress={() => setCreating(true)}
            >
              <Plus className="h-4 w-4" aria-hidden="true" />
              <span>新建看板</span>
            </Button>
          )
        }
      />

      <div className="filters mb-4 flex flex-wrap items-center gap-2.5">
        <div className="relative min-w-[220px] flex-1 sm:max-w-xs">
          <Search
            className="pointer-events-none absolute top-1/2 left-3 h-4 w-4 -translate-y-1/2 text-muted"
            aria-hidden="true"
          />
          <input
            type="search"
            aria-label="搜索看板"
            placeholder="按名称搜索"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            className="bi-input w-full py-1.5 pr-3 pl-9"
          />
        </div>
        <BiSelect
          aria-label="范围"
          value={scope}
          onChange={(e) => setScope(e.target.value as Scope)}
        >
          <option value="all">全部</option>
          <option value="mine">我创建的</option>
          <option value="shared">共享给我的</option>
        </BiSelect>
      </div>

      {error && (
        <Alert status="danger" className="mb-4" role="alert">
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
          icon={<LayoutDashboard className="h-5 w-5" aria-hidden="true" />}
          title={
            q || scope !== 'all'
              ? '没有符合条件的看板。'
              : canCreate
                ? '还没有看板。可以在问数里把答案加到看板，或者点「新建看板」。'
                : '还没有共享给你的看板。'
          }
          action={
            canCreate && !q && scope === 'all' ? (
              <Button type="button" variant="primary" size="sm" onPress={() => setCreating(true)}>
                新建看板
              </Button>
            ) : undefined
          }
        />
      )}

      {shown.length > 0 && (
        <div className="bi-table-wrap">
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
                    <button
                      type="button"
                      className="link cursor-pointer border-0 bg-transparent p-0 text-left text-sm font-semibold text-foreground transition-colors hover:text-accent"
                      onClick={() => onOpen(d.id)}
                    >
                      {d.title}
                    </button>
                    <div className="muted small bi-num mt-0.5 text-xs text-muted">
                      {d.widgets} 个组件
                    </div>
                  </td>
                  <td className="text-sm text-muted">{d.owner}</td>
                  <td>
                    <StatusChip
                      color={d.status === 'PUBLISHED' ? 'success' : 'warning'}
                      className={`db-${d.status.toLowerCase()}`}
                    >
                      {STATUS_LABEL[d.status]}
                    </StatusChip>
                  </td>
                  <td>
                    <StatusChip color={d.visibility === 'TENANT' ? 'accent' : 'default'}>
                      {VISIBILITY_LABEL[d.visibility]}
                    </StatusChip>
                  </td>
                  <td className="bi-num text-xs text-muted">{formatTime(d.updatedAt)}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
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
  const [title, setTitle] = useState('')
  const [description, setDescription] = useState('')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)

  return (
    <BiDialog title="新建看板" onClose={onClose}>
      <form
        className="flex flex-col gap-4"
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
        <div className="field flex flex-col gap-1.5">
          <label htmlFor="nd-title" className="text-xs font-medium text-foreground">
            名称
          </label>
          <input
            id="nd-title"
            maxLength={64}
            placeholder="例如：华东大区销售周报"
            value={title}
            onChange={(e) => setTitle(e.target.value)}
          />
        </div>
        <div className="field flex flex-col gap-1.5">
          <label htmlFor="nd-desc" className="text-xs font-medium text-foreground">
            描述（可选）
          </label>
          <input
            id="nd-desc"
            maxLength={500}
            placeholder="简述该看板关注的业务目标"
            value={description}
            onChange={(e) => setDescription(e.target.value)}
          />
        </div>
        {error && (
          <p className="error m-0" role="alert">
            {error}
          </p>
        )}
        <div className="actions flex justify-end gap-2 border-t border-separator pt-4">
          <Button type="button" variant="ghost" size="sm" onPress={onClose}>
            取消
          </Button>
          <Button type="submit" variant="primary" size="sm" className="primary" isDisabled={busy}>
            创建
          </Button>
        </div>
      </form>
    </BiDialog>
  )
}
