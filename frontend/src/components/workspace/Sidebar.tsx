import {
  Bell,
  BellRing,
  Building2,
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
  Target,
  SquarePen,
  User,
  Users,
  X,
  type LucideIcon,
} from 'lucide-react'
import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { api } from '../../lib/api'
import type { SessionHit, SessionInfo } from '../../lib/types'
import { AccountMenu, type AccountMenuProps } from './AccountMenu'
import { BrandMark } from './BrandMark'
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
  | 'goals'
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
  goals: Target,
  permission: Lock,
  models: Cpu,
  accounts: Users,
}

/** The two spaces, with the icons that stand for them in the collapsed rail. */
const SPACES: ['mine' | 'org', string, LucideIcon][] = [
  ['mine', '我的', User],
  ['org', '企业', Building2],
]

/** Most conversations a search returns; the server stops there. */
const MAX_HITS = 50

/** How long typing has to pause before searching. */
const SEARCH_DELAY_MS = 250

/**
 * Workspace sidebar: the only global navigation. Holds the space switch (我的 / 企业), that space's
 * pages, session history, messages and the account. Inside StaffOS the portal already shows the
 * product and the user, so the brand and the account are left out.
 */
export function Sidebar({
  account,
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
  /** Who is signed in; absent inside StaffOS, whose own header shows the product and the user. */
  account?: AccountMenuProps
  space?: 'mine' | 'org'
  onSpaceChange: (space: 'mine' | 'org') => void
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
  const searchInput = useRef<HTMLInputElement>(null)
  const [searching, setSearching] = useState('')
  const wanted = searching.trim()
  const inboxLabel = unread > 0 ? `消息，${unread} 条未读` : '消息'
  // Results keep the text they answer, so an older answer is never shown for newer text.
  const [found, setFound] = useState<{ text: string; hits: SessionHit[]; error?: string } | null>(
    null,
  )
  const updateSearch = (value: string) => {
    // 清空后重新输入相同关键词时，也要等待本次搜索完成。
    if (value.trim() !== wanted) setFound(null)
    setSearching(value)
  }
  const clearSearch = () => {
    updateSearch('')
    searchInput.current?.focus()
  }
  const onSearchKeyDown = (e: KeyboardEvent) => {
    const composing = e.nativeEvent.isComposing || e.nativeEvent.keyCode === 229
    if (e.key !== 'Escape' || (!searching && !composing)) return
    // 组字时也要阻止搜索框原生清空和导航抽屉关闭。
    e.preventDefault()
    e.stopPropagation()
    if (!composing) clearSearch()
  }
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

  const spaces = (
    <nav
      aria-label="主导航"
      className={`flex min-w-0 flex-1 gap-0.5 rounded-lg bg-surface-tertiary/70 p-0.5 ${
        collapsed ? 'flex-col' : ''
      }`}
    >
      {SPACES.map(([key, label, Icon]) => (
        <button
          key={key}
          type="button"
          aria-current={space === key ? 'page' : undefined}
          aria-label={collapsed ? label : undefined}
          title={collapsed ? label : undefined}
          onClick={() => onSpaceChange(key)}
          className={`flex flex-1 cursor-pointer items-center justify-center rounded-md border-0 py-1 text-[13px] transition-[color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
            space === key
              ? 'bg-surface font-semibold text-foreground shadow-2xs'
              : 'bg-transparent font-medium text-muted hover:text-foreground'
          }`}
        >
          {collapsed ? <Icon className="my-0.5 h-4 w-4" aria-hidden="true" /> : label}
        </button>
      ))}
    </nav>
  )

  return (
    <aside
      className={`sidebar flex min-h-0 flex-col border-r border-separator bg-surface-secondary px-2.5 py-3 ${
        collapsed ? 'collapsed items-center' : ''
      }`}
      aria-label={space === 'org' ? '企业' : '我的'}
    >
      <div
        className={`mb-3 flex w-full items-center gap-2 ${
          collapsed ? 'flex-col' : account ? 'justify-between pl-1' : ''
        }`}
      >
        {account && (
          <div className="bi-brand flex min-w-0 items-center gap-2.5">
            <BrandMark />
            <h1
              className={
                collapsed
                  ? 'sr-only'
                  : 'm-0 truncate text-[15px] font-bold tracking-tight text-foreground'
              }
            >
              智析 BI
            </h1>
          </div>
        )}
        {!account && !collapsed && spaces}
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
      {(account || collapsed) && <div className="mb-3 flex w-full">{spaces}</div>}

      {space === 'org' ? (
        <nav
          aria-label="企业导航"
          className="flex min-h-0 w-full flex-1 flex-col gap-0.5 overflow-y-auto"
        >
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
        <div
          className={
            collapsed ? 'contents' : '-mx-2.5 flex min-h-0 flex-1 flex-col overflow-y-auto px-2.5'
          }
        >
          <nav aria-label="我的导航" className="flex w-full flex-col gap-0.5">
            <button
              type="button"
              className={`new-task mb-1.5 flex cursor-pointer items-center justify-center gap-2 rounded-lg border border-accent bg-accent py-2 text-[13px] font-medium text-accent-foreground transition-opacity duration-150 hover:opacity-90 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                collapsed ? 'px-0' : 'px-3'
              }`}
              aria-current={isNewTask ? 'page' : undefined}
              aria-label={collapsed ? '新建任务' : undefined}
              title={collapsed ? '新建任务' : undefined}
              onClick={onNewTask}
            >
              <SquarePen className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
              {!collapsed && <span className="label text-current">新建任务</span>}
            </button>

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
          </nav>

          {!collapsed && (
            <section
              className="history mt-4 flex min-h-40 flex-1 flex-col border-t border-separator/80 pt-3"
              aria-label="历史记录"
            >
              <div className="mb-2 flex items-center justify-between px-1">
                <h2 className="m-0 text-[11px] font-semibold tracking-wider text-muted uppercase">
                  历史记录
                </h2>
              </div>

              <div className="mb-2 flex flex-col gap-1">
                <div className="relative">
                  <Search
                    className="pointer-events-none absolute top-1/2 left-2.5 h-3.5 w-3.5 -translate-y-1/2 text-muted"
                    aria-hidden="true"
                  />
                  <input
                    ref={searchInput}
                    type="search"
                    aria-label="搜索会话"
                    placeholder="搜索标题或问句"
                    maxLength={100}
                    value={searching}
                    onChange={(e) => updateSearch(e.target.value)}
                    onKeyDown={onSearchKeyDown}
                    className="h-8 w-full min-w-0 rounded-lg border border-border bg-surface px-8 text-xs text-foreground outline-none placeholder:text-muted focus-visible:border-accent focus-visible:ring-2 focus-visible:ring-accent/20 max-[761px]:h-10 max-[761px]:pr-10 [&::-webkit-search-cancel-button]:hidden"
                  />
                  {searching && (
                    <button
                      type="button"
                      aria-label="清空会话搜索"
                      title="清空会话搜索"
                      onClick={clearSearch}
                      onKeyDown={onSearchKeyDown}
                      className="absolute top-0 right-0 inline-flex size-8 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent p-0 text-muted hover:text-foreground focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent max-[761px]:size-10"
                    >
                      <X className="size-3.5" aria-hidden="true" />
                    </button>
                  )}
                </div>
                <p
                  role="status"
                  className={`m-0 px-1 text-[11px] text-muted ${searchState ? '' : 'sr-only'}`}
                >
                  {searchState}
                </p>
              </div>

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
            </section>
          )}
        </div>
      )}

      <div
        className={`mt-auto flex w-full shrink-0 items-center gap-1 border-t border-separator pt-2 ${collapsed ? 'flex-col-reverse' : 'justify-end'}`}
      >
        {account && <AccountMenu {...account} collapsed={collapsed} />}
        <button
          type="button"
          aria-current={page === 'inbox' ? 'page' : undefined}
          aria-label={inboxLabel}
          title={inboxLabel}
          onClick={() => onNavigate('inbox')}
          className={`inbox-button relative inline-flex size-10 shrink-0 cursor-pointer items-center justify-center rounded-lg border-0 p-0 transition-colors focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${page === 'inbox' ? 'bg-surface text-foreground' : 'bg-transparent text-muted hover:bg-surface/70 hover:text-foreground'}`}
        >
          <Bell className="size-4" aria-hidden="true" />
          {unread > 0 && (
            <span
              aria-hidden="true"
              className="count absolute top-2 right-2 size-1.5 rounded-full bg-(--bi-teal)"
            />
          )}
        </button>
      </div>
    </aside>
  )
}
