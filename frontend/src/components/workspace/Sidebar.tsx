import {
  Bell,
  BellRing,
  BookOpen,
  Cpu,
  Network,
  Database,
  Layers,
  LayoutDashboard,
  LineChart,
  Lock,
  MessageSquare,
  PanelLeftClose,
  PanelLeftOpen,
  Pin,
  Search,
  ShieldCheck,
  SquarePen,
  Users,
  type LucideIcon,
} from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import { shortTime } from '../../lib/conversation'
import type { InboxMessage } from '../../lib/monitor'
import type { SessionHit, SessionInfo } from '../../lib/types'
import { SessionMenu } from './SessionMenu'

/** Pages of the personal space. */
export type MinePage = 'chat' | 'analysis' | 'dashboard' | 'monitor' | 'data' | 'inbox'
/** Pages of the organization governance space. */
export type OrgPage =
  | 'lineage'
  | 'catalog'
  | 'datasource'
  | 'dataset'
  | 'steward'
  | 'permission'
  | 'models'
  | 'accounts'

const ENTRIES: [MinePage, string, LucideIcon][] = [
  ['analysis', '我的分析', LineChart],
  ['dashboard', '我的看板', LayoutDashboard],
  ['monitor', '我的订阅', BellRing],
  ['data', '我的数据', Database],
]

const ORG_ICONS: Record<OrgPage, LucideIcon> = {
  lineage: Network,
  catalog: BookOpen,
  datasource: Database,
  dataset: Layers,
  steward: ShieldCheck,
  permission: Lock,
  models: Cpu,
  accounts: Users,
}

/** Recent pushes listed under 历史记录. */
const RECENT_MESSAGES = 20

/** Most conversations a search returns; the server stops there. */
const MAX_HITS = 50

/** How long typing has to pause before searching. */
const SEARCH_DELAY_MS = 250

/**
 * Workspace sidebar: compact, low-contrast rail shared by both personal ("我的") and enterprise
 * ("企业") spaces, with optional embedded space switcher (when inside StaffOS) and session history.
 */
export function Sidebar({
  embedded = false,
  space = 'mine',
  onSpaceChange,
  page,
  orgTabs = [],
  onNavigate,
  sessions,
  current,
  onNewTask,
  onOpenSession,
  onSessionChanged,
  onSessionDeleted,
  unread,
  collapsed,
  onToggle,
}: {
  /** Embedded inside StaffOS Portal (no redundant outer header; space switcher lives in rail). */
  embedded?: boolean
  space?: 'mine' | 'org'
  onSpaceChange?: (space: 'mine' | 'org') => void
  page: MinePage | OrgPage
  orgTabs?: [OrgPage, string][]
  onNavigate: (page: MinePage | OrgPage) => void
  sessions: SessionInfo[]
  current: string | null
  onNewTask: () => void
  onOpenSession: (id: string) => void
  onSessionChanged: (s: SessionInfo) => void
  onSessionDeleted: (id: string) => void
  unread: number
  collapsed: boolean
  onToggle: () => void
}) {
  const [history, setHistory] = useState<'tasks' | 'pushes'>('tasks')
  const [messages, setMessages] = useState<InboxMessage[] | null>(null)

  useEffect(() => {
    if (history !== 'pushes') return
    api.inbox.list().then(
      (list) => setMessages(list.slice(0, RECENT_MESSAGES)),
      () => setMessages([]),
    )
  }, [history, unread])

  const [searching, setSearching] = useState('')
  const wanted = searching.trim()
  // Results keep the text they answer, so an older answer is never shown for newer text.
  const [found, setFound] = useState<{ text: string; hits: SessionHit[]; error?: string } | null>(
    null,
  )
  useEffect(() => {
    if (!wanted) return
    let active = true
    // Renaming, pinning or deleting a conversation changes `sessions` and searches again.
    const timer = window.setTimeout(() => {
      api.searchSessions(wanted).then(
        (hits) => {
          if (active) setFound({ text: wanted, hits })
        },
        (e: Error) => {
          if (active) setFound({ text: wanted, hits: [], error: e.message })
        },
      )
    }, SEARCH_DELAY_MS)
    return () => {
      active = false
      window.clearTimeout(timer)
    }
  }, [wanted, sessions])
  const results = wanted && found?.text === wanted ? found : null
  const listed: SessionHit[] = wanted
    ? (results?.hits ?? [])
    : sessions.map((session) => ({ session }))
  const searchState = !wanted
    ? null
    : !results
      ? '正在搜索…'
      : (results.error ??
        (results.hits.length === 0
          ? '没有找到相关会话'
          : results.hits.length >= MAX_HITS
            ? `只显示前 ${MAX_HITS} 个会话，请输入更具体的内容`
            : `找到 ${results.hits.length} 个会话`))

  const isNewTask = page === 'chat' && current === null

  return (
    <aside
      className={`sidebar flex min-h-0 flex-col border-r border-separator bg-surface-secondary px-2.5 py-3 ${
        collapsed ? 'collapsed items-center' : ''
      }`}
      aria-label={space === 'org' ? '企业' : '我的'}
    >
      {/* Top rail controls: zero wasted empty row */}
      <div
        className={`mb-3 flex w-full items-center gap-1.5 ${
          collapsed ? 'justify-center' : 'justify-between'
        }`}
      >
        {!collapsed && embedded && onSpaceChange ? (
          <nav
            aria-label="主导航"
            className="inline-flex flex-1 items-center rounded-lg border border-separator bg-surface-tertiary/70 p-0.5"
          >
            <button
              type="button"
              aria-current={space === 'mine' ? 'page' : undefined}
              onClick={() => onSpaceChange('mine')}
              className={`flex-1 cursor-pointer rounded-md border-0 py-1 text-xs transition-[color,border-color,box-shadow] duration-150 ${
                space === 'mine'
                  ? 'bg-surface font-semibold text-foreground shadow-2xs'
                  : 'bg-transparent font-medium text-muted hover:text-foreground'
              }`}
            >
              我的
            </button>
            <button
              type="button"
              aria-current={space === 'org' ? 'page' : undefined}
              onClick={() => onSpaceChange('org')}
              className={`flex-1 cursor-pointer rounded-md border-0 py-1 text-xs transition-[color,border-color,box-shadow] duration-150 ${
                space === 'org'
                  ? 'bg-surface font-semibold text-foreground shadow-2xs'
                  : 'bg-transparent font-medium text-muted hover:text-foreground'
              }`}
            >
              企业
            </button>
          </nav>
        ) : !collapsed && space === 'mine' ? (
          <button
            type="button"
            className={`new-task flex flex-1 cursor-pointer items-center justify-center gap-2 rounded-lg border px-3 py-2 text-[13px] font-medium transition-[color,border-color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
              isNewTask
                ? 'border-accent bg-accent text-accent-foreground'
                : 'border-accent bg-accent text-accent-foreground hover:opacity-90'
            }`}
            aria-current={isNewTask ? 'page' : undefined}
            onClick={onNewTask}
          >
            <SquarePen className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span className="label text-current">新建任务</span>
          </button>
        ) : !collapsed ? (
          <span className="px-2.5 text-[11px] font-semibold tracking-wider text-muted uppercase">
            企业治理
          </span>
        ) : null}

        <button
          type="button"
          className="ghost sidebar-toggle inline-flex h-8 w-8 shrink-0 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-muted transition-colors hover:bg-surface hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent"
          aria-label={collapsed ? '展开侧栏' : '收起侧栏'}
          aria-expanded={!collapsed}
          onClick={onToggle}
        >
          {collapsed ? (
            <PanelLeftOpen className="h-4 w-4" aria-hidden="true" />
          ) : (
            <PanelLeftClose className="h-4 w-4" aria-hidden="true" />
          )}
        </button>
      </div>

      {space === 'org' ? (
        <nav aria-label="企业导航" className="flex w-full flex-col gap-0.5">
          {orgTabs.map(([key, label]) => {
            const Icon = ORG_ICONS[key]
            const active = page === key
            return (
              <div key={key} className="flex flex-col">
                {key === 'models' && !collapsed && (
                  <span className="mt-3 mb-1 border-t border-separator px-2.5 pt-3 text-[11px] font-semibold tracking-wider text-muted">
                    系统管理
                  </span>
                )}
                <button
                  type="button"
                  aria-current={active ? 'page' : undefined}
                  aria-label={collapsed ? label : undefined}
                  title={collapsed ? label : undefined}
                  onClick={() => onNavigate(key)}
                  className={`flex cursor-pointer items-center gap-2.5 rounded-lg border-0 px-2.5 py-2 text-left text-[13px] transition-[color,border-color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                    collapsed ? 'justify-center px-0' : ''
                  } ${
                    active
                      ? 'bg-surface font-semibold text-foreground shadow-2xs'
                      : 'bg-transparent font-medium text-muted hover:bg-surface/70 hover:text-foreground'
                  }`}
                >
                  <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
                  {!collapsed && <span className="label text-current">{label}</span>}
                </button>
              </div>
            )
          })}
        </nav>
      ) : (
        <>
          <nav aria-label="我的导航" className="flex w-full flex-col gap-0.5">
            {(embedded || collapsed) && (
              <button
                type="button"
                className={`new-task mb-1.5 flex cursor-pointer items-center gap-2 rounded-xl border px-3 py-2 text-left text-[13px] font-semibold transition-[color,border-color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                  collapsed ? 'justify-center px-0' : 'justify-center'
                } ${
                  isNewTask
                    ? 'border-accent bg-accent text-accent-foreground shadow-xs'
                    : 'border-border bg-surface text-foreground shadow-2xs hover:border-accent/40 hover:bg-accent-soft hover:text-accent-soft-foreground'
                }`}
                aria-current={isNewTask ? 'page' : undefined}
                title={collapsed ? '新建任务' : undefined}
                onClick={onNewTask}
              >
                <SquarePen className="h-4 w-4 shrink-0" aria-hidden="true" />
                {!collapsed && <span className="label text-current">新建任务</span>}
              </button>
            )}

            {ENTRIES.map(([key, label, Icon]) => {
              const active = page === key
              return (
                <button
                  type="button"
                  key={key}
                  aria-current={active ? 'page' : undefined}
                  aria-label={collapsed ? label : undefined}
                  title={collapsed ? label : undefined}
                  onClick={() => onNavigate(key)}
                  className={`flex cursor-pointer items-center gap-2.5 rounded-lg border-0 px-2.5 py-2 text-left text-[13px] transition-[color,border-color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                    collapsed ? 'justify-center px-0' : ''
                  } ${
                    active
                      ? 'bg-surface font-semibold text-foreground shadow-2xs'
                      : 'bg-transparent font-medium text-muted hover:bg-surface/70 hover:text-foreground'
                  }`}
                >
                  <Icon className="h-4 w-4 shrink-0" aria-hidden="true" />
                  {!collapsed && <span className="label text-current">{label}</span>}
                </button>
              )
            })}

            {embedded && (
              <button
                type="button"
                aria-current={page === 'inbox' ? 'page' : undefined}
                aria-label={unread > 0 ? `消息，${unread} 条未读` : '消息'}
                title={collapsed ? '消息中心' : undefined}
                onClick={() => onNavigate('inbox')}
                className={`inbox-button flex cursor-pointer items-center gap-2.5 rounded-lg border-0 px-2.5 py-2 text-left text-[13px] transition-[color,border-color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                  collapsed ? 'justify-center px-0' : ''
                } ${
                  page === 'inbox'
                    ? 'bg-surface font-semibold text-foreground shadow-2xs'
                    : 'bg-transparent font-medium text-muted hover:bg-surface/70 hover:text-foreground'
                }`}
              >
                <Bell className="h-4 w-4 shrink-0" aria-hidden="true" />
                {!collapsed && (
                  <>
                    <span className="label text-current flex-1">消息中心</span>
                    {unread > 0 && (
                      <span className="count bi-num inline-flex min-w-5 items-center justify-center rounded-full bg-danger px-1.5 py-0.5 text-[10px] leading-none font-semibold text-danger-foreground">
                        {unread > 99 ? '99+' : unread}
                      </span>
                    )}
                  </>
                )}
              </button>
            )}
          </nav>

          {!collapsed && (
            <section
              className="history mt-4 flex min-h-0 flex-1 flex-col border-t border-separator/80 pt-3"
              aria-label="历史记录"
            >
              <div className="mb-2 flex items-center justify-between px-1">
                <h2 className="m-0 text-[11px] font-semibold tracking-wider text-muted uppercase">
                  历史记录
                </h2>
              </div>

              <div
                className="segmented mb-2 flex rounded-xl bg-surface-tertiary/70 p-0.5"
                role="group"
                aria-label="历史类型"
              >
                <button
                  type="button"
                  aria-pressed={history === 'tasks'}
                  onClick={() => setHistory('tasks')}
                  className={`flex-1 cursor-pointer rounded-[10px] border-0 py-1 text-xs transition-[color,border-color,box-shadow] duration-150 ${
                    history === 'tasks'
                      ? 'bg-surface font-semibold text-foreground shadow-2xs'
                      : 'bg-transparent font-medium text-muted hover:text-foreground'
                  }`}
                >
                  任务
                </button>
                <button
                  type="button"
                  aria-pressed={history === 'pushes'}
                  onClick={() => setHistory('pushes')}
                  className={`inline-flex flex-1 cursor-pointer items-center justify-center gap-1 rounded-[10px] border-0 py-1 text-xs transition-[color,border-color,box-shadow] duration-150 ${
                    history === 'pushes'
                      ? 'bg-surface font-semibold text-foreground shadow-2xs'
                      : 'bg-transparent font-medium text-muted hover:text-foreground'
                  }`}
                >
                  <span>推送</span>
                  {unread > 0 && (
                    <span className="count bi-num inline-flex min-w-4 items-center justify-center rounded-full bg-accent px-1 py-0.5 text-[10px] leading-none font-semibold text-accent-foreground">
                      {unread > 99 ? '99+' : unread}
                    </span>
                  )}
                </button>
              </div>

              {history === 'tasks' && (
                <div className="mb-2 flex flex-col gap-1">
                  <div className="relative">
                    <Search
                      className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-muted"
                      aria-hidden="true"
                    />
                    <input
                      type="search"
                      aria-label="搜索会话"
                      placeholder="搜索标题或问句"
                      maxLength={100}
                      value={searching}
                      onChange={(e) => setSearching(e.target.value)}
                      onKeyDown={(e) => {
                        if (e.key !== 'Escape' || !searching) return
                        // Clears the text first; a second Escape may close the drawer around it.
                        e.preventDefault()
                        e.stopPropagation()
                        setSearching('')
                      }}
                      className="h-8 w-full min-w-0 rounded-lg border border-border bg-surface pr-2 pl-8 text-xs text-foreground outline-none placeholder:text-muted focus-visible:border-accent focus-visible:ring-2 focus-visible:ring-accent/20"
                    />
                  </div>
                  <p
                    role="status"
                    className={`m-0 px-1 text-[11px] text-muted ${searchState ? '' : 'sr-only'}`}
                  >
                    {searchState}
                  </p>
                </div>
              )}

              {history === 'tasks' && (
                <nav aria-label="会话列表" className="min-h-0 flex-1 overflow-y-auto pr-0.5">
                  {!wanted && sessions.length === 0 && (
                    <p className="muted px-2 py-6 text-center text-xs text-muted">还没有对话</p>
                  )}
                  <ul className="m-0 flex list-none flex-col gap-0.5 p-0">
                    {listed.map(({ session: s, question }) => {
                      const active = s.id === current && page === 'chat'
                      return (
                        <li
                          key={s.id}
                          className={`group relative flex items-center rounded-xl transition-[color,border-color,box-shadow] ${
                            active
                              ? 'active bg-surface shadow-xs ring-1 ring-accent/15'
                              : 'hover:bg-surface/75'
                          }`}
                        >
                          <button
                            type="button"
                            className={`session flex min-w-0 flex-1 cursor-pointer items-center gap-2 truncate border-0 bg-transparent py-2 pr-1 pl-2.5 text-left text-[13px] focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent ${
                              active ? 'font-semibold text-accent' : 'text-foreground/90'
                            }`}
                            aria-current={active ? 'true' : undefined}
                            onClick={() => {
                              // A conversation started elsewhere is not in the loaded history yet.
                              if (!sessions.some((x) => x.id === s.id)) onSessionChanged(s)
                              onOpenSession(s.id)
                            }}
                          >
                            {s.pinned ? (
                              <span
                                className="pin inline-flex shrink-0 text-accent"
                                aria-label="已置顶"
                              >
                                <Pin className="h-3.5 w-3.5" aria-hidden="true" />
                              </span>
                            ) : (
                              <MessageSquare
                                className={`h-3.5 w-3.5 shrink-0 ${active ? 'text-accent' : 'text-muted/70'}`}
                                aria-hidden="true"
                              />
                            )}
                            <span className="min-w-0 flex-1">
                              <span className="block truncate">{s.title}</span>
                              {question && question !== s.title && (
                                <span
                                  className="block truncate text-[11px] font-normal text-muted"
                                  title={question}
                                >
                                  {question}
                                </span>
                              )}
                            </span>
                          </button>
                          <SessionMenu
                            session={s}
                            onChanged={onSessionChanged}
                            onDeleted={onSessionDeleted}
                          />
                        </li>
                      )
                    })}
                  </ul>
                </nav>
              )}

              {history === 'pushes' && (
                <ul
                  className="pushes m-0 flex min-h-0 flex-1 list-none flex-col gap-1 overflow-y-auto p-0 pr-0.5"
                  aria-label="最近推送"
                >
                  {messages === null && (
                    <li className="muted px-2 py-3 text-xs text-muted">加载中…</li>
                  )}
                  {messages?.length === 0 && (
                    <li className="muted px-2 py-6 text-center text-xs text-muted">还没有推送</li>
                  )}
                  {messages?.map((m) => (
                    <li key={m.id}>
                      <button
                        type="button"
                        className={`session flex w-full cursor-pointer flex-col gap-0.5 rounded-xl border-0 bg-transparent px-2.5 py-2 text-left text-[13px] transition-colors hover:bg-surface/80 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent ${
                          m.readAt ? 'text-muted' : 'unread font-medium text-foreground'
                        }`}
                        onClick={() => onNavigate('inbox')}
                      >
                        <span className="flex items-center gap-1.5">
                          {!m.readAt && (
                            <span
                              aria-hidden="true"
                              className="h-1.5 w-1.5 shrink-0 rounded-full bg-accent"
                            />
                          )}
                          <span className="truncate">{m.title}</span>
                        </span>
                        <time
                          dateTime={m.createdAt}
                          className="bi-num text-[11px] font-normal text-muted"
                        >
                          {shortTime(m.createdAt)}
                        </time>
                      </button>
                    </li>
                  ))}
                </ul>
              )}
            </section>
          )}
        </>
      )}
    </aside>
  )
}
