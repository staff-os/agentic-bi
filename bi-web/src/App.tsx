import { Alert, Button, Card, Spinner } from '@heroui/react'
import {
  BarChart3,
  Bell,
  BookOpen,
  Database,
  Eye,
  EyeOff,
  Layers,
  Lock,
  LogOut,
  Moon,
  Palette,
  ShieldCheck,
  Sun,
  User,
  type LucideIcon,
} from 'lucide-react'
import { useEffect, useRef, useState } from 'react'
import { AnalysisView } from './components/analysis/AnalysisView'
import { ChatView } from './components/chat/ChatView'
import { MyData } from './components/chat/MyData'
import { DataSourcesView } from './components/datasource/DataSourcesView'
import { DashboardsView } from './components/dashboard/DashboardsView'
import { DatasetsView } from './components/dataset/DatasetsView'
import { InboxView } from './components/monitor/InboxView'
import { MetricsView } from './components/metric/MetricsView'
import { MonitorView } from './components/monitor/MonitorView'
import { PermissionsView } from './components/permission/PermissionsView'
import { StewardView } from './components/StewardView'
import { Sidebar, type MinePage, type OrgPage } from './components/workspace/Sidebar'
import { api, auth } from './lib/api'
import { currentTheme } from './lib/chartTheme'
import type { SemanticQuery } from './lib/dashboard'
import { linkTarget } from './lib/dashboardView'
import {
  applyPortalTheme,
  createPortalBridge,
  currentMount,
  isEmbeddedInPortal,
  isPortalContext,
  type PortalBridge,
  type PortalTheme,
} from './lib/portal'
import type { SessionInfo } from './lib/types'
import type { PinnedDataset } from './lib/workspace'

type OrgTab = OrgPage
type Tab = MinePage | OrgTab

const ORG_TABS: OrgTab[] = ['catalog', 'datasource', 'dataset', 'steward', 'permission']

const ORG_TAB_ICONS: Record<OrgTab, LucideIcon> = {
  catalog: BookOpen,
  datasource: Database,
  dataset: Layers,
  steward: ShieldCheck,
  permission: Lock,
}

const TAB_TITLES: Record<Tab, string> = {
  chat: '问数',
  data: '我的数据',
  analysis: '自助分析',
  dashboard: '看板',
  monitor: '订阅与告警',
  inbox: '消息中心',
  catalog: '指标目录',
  datasource: '数据源',
  dataset: '数据集',
  steward: '口径治理',
  permission: '数据权限',
}

const THEME_CYCLE: PortalTheme[] = ['light', 'dark', 'blue-nssa']
const THEME_LABEL: Record<PortalTheme, string> = {
  light: '浅色主题',
  dark: '深色主题',
  'blue-nssa': '企业蓝主题',
}

/** Below this width the side bar starts collapsed. */
const NARROW = 900

/** How often the unread count is refreshed while the app is open. */
const UNREAD_EVERY_MS = 60_000

function BrandMark({ size = 'sm' }: { size?: 'sm' | 'lg' }) {
  const box = size === 'lg' ? 'h-11 w-11 rounded-xl' : 'h-7 w-7 rounded-lg'
  const icon = size === 'lg' ? 'h-5 w-5' : 'h-4 w-4'
  return (
    <span
      aria-hidden="true"
      className={`inline-flex ${box} shrink-0 items-center justify-center bg-accent text-accent-foreground`}
    >
      <BarChart3 className={icon} />
    </span>
  )
}

/** Standard username/password sign-in page for standalone deployments. */
function SignIn({
  theme,
  onCycleTheme,
  onSignedIn,
}: {
  theme: PortalTheme
  onCycleTheme: () => void
  onSignedIn: (userId: string, displayName: string) => void
}) {
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [submitting, setSubmitting] = useState(false)

  const ThemeIcon = theme === 'dark' ? Moon : theme === 'blue-nssa' ? Palette : Sun

  const handleSubmit = (e: React.FormEvent<HTMLFormElement>) => {
    e.preventDefault()
    const trimmed = username.trim()
    if (!trimmed) {
      setError('请输入账号')
      return
    }
    if (!password) {
      setError('请输入密码')
      return
    }
    setSubmitting(true)
    setError(null)
    void api.login(trimmed, password).then(
      (res) => onSignedIn(res.userId, res.displayName || res.userId),
      (err: Error) => {
        setError(err.message || '账号或密码错误')
        setSubmitting(false)
      },
    )
  }

  return (
    <div className="relative flex min-h-screen items-center justify-center bg-background px-4 py-12">
      <div className="absolute top-4 right-4">
        <Button
          type="button"
          variant="ghost"
          size="sm"
          isIconOnly
          aria-label={`切换主题（当前：${THEME_LABEL[theme]}）`}
          className="text-muted hover:text-foreground"
          onPress={onCycleTheme}
        >
          <ThemeIcon className="h-4 w-4" aria-hidden="true" />
        </Button>
      </div>

      <main className="signin w-full max-w-[420px]">
        <Card className="rounded-2xl border border-border bg-surface p-8 shadow-lg">
          <div className="mb-7 flex items-center gap-3.5">
            <BrandMark size="lg" />
            <div>
              <h1 className="m-0 text-xl font-semibold tracking-tight text-foreground">智析 BI</h1>
              <p className="mt-0.5 mb-0 text-xs text-muted">企业级智能问数、看板与指标治理平台</p>
            </div>
          </div>

          <h2 className="mt-0 mb-5 text-base font-semibold text-foreground">账号登录</h2>

          {error && (
            <Alert
              status="danger"
              className="mb-4 rounded-xl border border-danger/30 bg-danger-soft text-danger-soft-foreground"
              role="alert"
            >
              <Alert.Content>
                <Alert.Description>{error}</Alert.Description>
              </Alert.Content>
            </Alert>
          )}

          <form onSubmit={handleSubmit} className="grid gap-4" noValidate>
            <div className="grid gap-1.5">
              <label htmlFor="login-username" className="text-sm font-medium text-foreground">
                账号
              </label>
              <div className="relative">
                <User
                  aria-hidden="true"
                  className="pointer-events-none absolute top-1/2 left-3.5 h-4 w-4 -translate-y-1/2 text-muted"
                />
                <input
                  id="login-username"
                  name="username"
                  type="text"
                  autoComplete="username"
                  disabled={submitting}
                  value={username}
                  onChange={(e) => setUsername(e.target.value)}
                  placeholder="请输入账号"
                  className="h-10 w-full rounded-xl border border-border bg-surface pr-3.5 pl-10 text-sm text-foreground outline-none transition-colors placeholder:text-muted/70 focus:border-accent focus:ring-2 focus:ring-accent/20 disabled:cursor-not-allowed disabled:opacity-60"
                />
              </div>
            </div>

            <div className="grid gap-1.5">
              <label htmlFor="login-password" className="text-sm font-medium text-foreground">
                密码
              </label>
              <div className="relative">
                <Lock
                  aria-hidden="true"
                  className="pointer-events-none absolute top-1/2 left-3.5 h-4 w-4 -translate-y-1/2 text-muted"
                />
                <input
                  id="login-password"
                  name="password"
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="current-password"
                  disabled={submitting}
                  value={password}
                  onChange={(e) => setPassword(e.target.value)}
                  placeholder="请输入密码"
                  className="h-10 w-full rounded-xl border border-border bg-surface pr-10 pl-10 text-sm text-foreground outline-none transition-colors placeholder:text-muted/70 focus:border-accent focus:ring-2 focus:ring-accent/20 disabled:cursor-not-allowed disabled:opacity-60"
                />
                <button
                  type="button"
                  tabIndex={0}
                  aria-label={showPassword ? '隐藏密码' : '显示密码'}
                  onClick={() => setShowPassword((v) => !v)}
                  className="absolute top-1/2 right-2.5 flex h-7 w-7 -translate-y-1/2 cursor-pointer items-center justify-center rounded-lg border-0 bg-transparent text-muted transition-colors hover:text-foreground focus-visible:outline-2 focus-visible:outline-accent"
                >
                  {showPassword ? (
                    <EyeOff className="h-4 w-4" aria-hidden="true" />
                  ) : (
                    <Eye className="h-4 w-4" aria-hidden="true" />
                  )}
                </button>
              </div>
            </div>

            <Button
              type="submit"
              variant="primary"
              isDisabled={submitting}
              className="mt-2 h-10 w-full rounded-xl font-medium"
            >
              {submitting ? (
                <span className="inline-flex items-center gap-2">
                  <Spinner size="sm" color="current" />
                  <span>登录中…</span>
                </span>
              ) : (
                '登录'
              )}
            </Button>
          </form>
        </Card>
      </main>
    </div>
  )
}

export function App() {
  const portalMode = isPortalContext()
  const embedded = isEmbeddedInPortal()
  const bridgeRef = useRef<PortalBridge | null>(null)
  const [theme, setTheme] = useState<PortalTheme>(() => currentTheme())
  // When embedded inside StaffOS Portal, hide the redundant top chrome by default.
  const [hideChrome, setHideChrome] = useState<boolean>(embedded)
  const [user, setUser] = useState<string | null>(() =>
    auth.token() ? sessionStorage.getItem('bi.user') : null,
  )
  const [displayName, setDisplayName] = useState<string | null>(() =>
    auth.token()
      ? (sessionStorage.getItem('bi.displayName') ?? sessionStorage.getItem('bi.user'))
      : null,
  )
  const [authMode, setAuthMode] = useState<'staffos' | 'jwt'>('jwt')
  const [booting, setBooting] = useState(() => !auth.token() && portalMode)
  const [portalError, setPortalError] = useState<string | null>(null)
  // A shared dashboard link (?dashboard=…&view=…) opens that dashboard first.
  const [link] = useState(() => linkTarget(window.location.search))
  const [tab, setTab] = useState<Tab>(link ? 'dashboard' : 'chat')
  // Clicking a tab again starts it over (e.g. back to the data source list).
  const [visit, setVisit] = useState(0)
  // A question picked elsewhere (e.g. after publishing a dataset) to ask in 问数.
  const [question, setQuestion] = useState('')
  // Whether to ask that question right away.
  const [autoAsk, setAutoAsk] = useState(false)
  // A table picked in a data source's detail to start a dataset on.
  const [modelOn, setModelOn] = useState<{ dataSource: string; table: string } | null>(null)
  const [openDataset, setOpenDataset] = useState<string | null>(null)
  // A metric to open in 指标目录 (e.g. from a message about its caliber).
  const [openMetric, setOpenMetric] = useState<string | null>(null)
  // A dashboard to open (e.g. after adding an answer to it).
  const [board, setBoard] = useState<string | null>(link?.dashboard ?? null)
  const [canBuild, setCanBuild] = useState(false)
  // An answer's query to open in 分析.
  const [analysisQuery, setAnalysisQuery] = useState<SemanticQuery | null>(null)
  const [canManage, setCanManage] = useState(false)
  // A subscription or alert rule to show first in 订阅与告警.
  const [item, setItem] = useState<string | null>(null)
  const [unread, setUnread] = useState(0)
  const [unreadTick, setUnreadTick] = useState(0)
  const [sessions, setSessions] = useState<SessionInfo[]>([])
  // The open conversation in 问数; null is a new task.
  const [current, setCurrent] = useState<string | null>(null)
  // Data a new task starts limited to.
  const [pinned, setPinned] = useState<PinnedDataset[]>([])
  const [collapsed, setCollapsed] = useState(() => window.innerWidth < NARROW)
  const org = (ORG_TABS as string[]).includes(tab)

  useEffect(() => {
    const bridge = createPortalBridge({
      onInit: ({ theme: next, hideChrome: nextHide }) => {
        setTheme(next)
        if (nextHide) setHideChrome(true)
      },
      onThemeChange: (next) => setTheme(next),
    })
    bridgeRef.current = bridge
    return () => {
      bridge.destroy()
      bridgeRef.current = null
    }
  }, [])

  useEffect(() => {
    const pageTitle = `${TAB_TITLES[tab]} - 智析 BI`
    document.title = pageTitle
    const mount = currentMount()
    const base = mount ? `${mount.mountPath}/` : '/'
    bridgeRef.current?.notifyRouteChange(base + window.location.search, pageTitle)
  }, [tab])

  useEffect(() => {
    if (user || !portalMode) return
    let cancelled = false
    api
      .me()
      .then((me) => {
        if (cancelled) return
        setUser(me.userId)
        setDisplayName(me.displayName || me.userId)
        setAuthMode(me.authMode === 'staffos' ? 'staffos' : 'jwt')
        setPortalError(null)
        setBooting(false)
      })
      .catch((e: Error) => {
        if (cancelled) return
        setPortalError(e.message)
        setBooting(false)
      })
    return () => {
      cancelled = true
    }
  }, [user, portalMode])

  useEffect(() => {
    if (!user) return
    api.dashboards.capabilities().then(
      (c) => setCanBuild(c.canCreate),
      () => setCanBuild(false),
    )
    api.permissions.capabilities().then(
      (c) => setCanManage(c.canManage),
      () => setCanManage(false),
    )
  }, [user])

  useEffect(() => {
    if (!user) return
    api.sessions().then(setSessions, () => setSessions([]))
  }, [user])

  useEffect(() => {
    if (!user) return
    const refresh = () =>
      api.inbox.unread().then(
        (u) => setUnread(u.count),
        () => undefined,
      )
    void refresh()
    const timer = window.setInterval(() => void refresh(), UNREAD_EVERY_MS)
    return () => window.clearInterval(timer)
  }, [user, tab, unreadTick])

  const cycleTheme = () => {
    const next = THEME_CYCLE[(THEME_CYCLE.indexOf(theme) + 1) % THEME_CYCLE.length] ?? 'light'
    applyPortalTheme(next)
    setTheme(next)
  }

  const go = (next: Tab) => {
    setTab(next)
    setQuestion('')
    setAutoAsk(false)
    setModelOn(null)
    setOpenDataset(null)
    setOpenMetric(null)
    setBoard(null)
    setAnalysisQuery(null)
    setItem(null)
    setPinned([])
    setCurrent(null)
    setVisit((v) => v + 1)
  }

  /** Starts a new task with a question (asked right away when auto). */
  const ask = (q: string, auto: boolean) => {
    go('chat')
    setQuestion(q)
    setAutoAsk(auto)
  }

  const openBoard = (id: string) => {
    go('dashboard')
    setBoard(id)
  }

  const sessionChanged = (s: SessionInfo) =>
    setSessions((list) => {
      const rest = list.filter((x) => x.id !== s.id)
      const pinnedOnes = rest.filter((x) => x.pinned)
      const others = rest.filter((x) => !x.pinned)
      return s.pinned
        ? [s, ...pinnedOnes, ...others]
        : [...pinnedOnes, s, ...others].sort(
            (a, b) =>
              Number(Boolean(b.pinned)) - Number(Boolean(a.pinned)) ||
              b.createdAt.localeCompare(a.createdAt),
          )
    })

  const sessionDeleted = (id: string) => {
    setSessions((list) => list.filter((x) => x.id !== id))
    if (current === id) go('chat')
  }

  if (!user) {
    if (booting) {
      return (
        <div className="flex min-h-screen items-center justify-center bg-background px-4">
          <main className="signin w-full max-w-[400px]">
            <Card className="flex flex-col items-center gap-4 rounded-2xl border border-border bg-surface p-8 text-center shadow-lg">
              <BrandMark size="lg" />
              <h1 className="m-0 text-lg font-semibold text-foreground">智析 BI</h1>
              <div className="flex items-center gap-2.5 text-sm text-muted">
                <Spinner size="sm" />
                <p className="m-0">正在校验 StaffOS 会话…</p>
              </div>
            </Card>
          </main>
        </div>
      )
    }
    if (portalMode && portalError) {
      return (
        <div className="flex min-h-screen items-center justify-center bg-background px-4">
          <main className="signin w-full max-w-[440px]">
            <Card className="rounded-2xl border border-border bg-surface p-7 shadow-lg">
              <div className="mb-4 flex items-center gap-3">
                <BrandMark size="lg" />
                <h1 className="m-0 text-lg font-semibold text-foreground">智析 BI</h1>
              </div>
              <Alert status="danger" className="mb-5" role="alert">
                <Alert.Content>
                  <Alert.Description>无法完成 StaffOS 登录校验：{portalError}</Alert.Description>
                </Alert.Content>
              </Alert>
              <Button
                type="button"
                variant="primary"
                onPress={() => {
                  setPortalError(null)
                  setBooting(true)
                  api
                    .me()
                    .then((me) => {
                      setUser(me.userId)
                      setDisplayName(me.displayName || me.userId)
                      setAuthMode(me.authMode === 'staffos' ? 'staffos' : 'jwt')
                      setBooting(false)
                    })
                    .catch((e: Error) => {
                      setPortalError(e.message)
                      setBooting(false)
                    })
                }}
              >
                重试
              </Button>
            </Card>
          </main>
        </div>
      )
    }
    return (
      <SignIn
        theme={theme}
        onCycleTheme={cycleTheme}
        onSignedIn={(u, name) => {
          sessionStorage.setItem('bi.user', u)
          sessionStorage.setItem('bi.displayName', name)
          setUser(u)
          setDisplayName(name)
          setAuthMode('jwt')
        }}
      />
    )
  }

  const orgTabs: [OrgTab, string][] = [
    ['catalog', '指标目录'],
    ['datasource', '数据源'],
    ['dataset', '数据集'],
    ['steward', '口径治理'],
    ...(canManage ? ([['permission', '数据权限']] as [OrgTab, string][]) : []),
  ]
  const session = sessions.find((x) => x.id === current) ?? null
  const userLabel = displayName ?? user
  const userInitial = userLabel.slice(0, 1).toUpperCase()
  const ThemeIcon = theme === 'dark' ? Moon : theme === 'blue-nssa' ? Palette : Sun

  const orgContent = (
    <>
      {tab === 'catalog' && (
        <MetricsView
          key={visit}
          open={openMetric}
          onOpenDashboard={openBoard}
          onOpenItem={(id) => {
            go('monitor')
            setItem(id)
          }}
          onAsk={(q) => ask(q, true)}
        />
      )}
      {tab === 'datasource' && (
        <DataSourcesView
          key={visit}
          onModel={(dataSource, table) => {
            go('dataset')
            setModelOn({ dataSource, table })
          }}
        />
      )}
      {tab === 'dataset' && (
        <DatasetsView
          key={visit}
          preset={modelOn}
          open={openDataset}
          onAsk={(q) => ask(q, false)}
        />
      )}
      {tab === 'steward' && (
        <StewardView
          key={visit}
          onOpenMetric={(key) => {
            go('catalog')
            setOpenMetric(key)
          }}
          onAsk={(q) => ask(q, true)}
        />
      )}
      {tab === 'permission' && canManage && <PermissionsView key={visit} />}
    </>
  )

  const mineContent = (
    <>
      {tab === 'chat' && (
        <ChatView
          key={visit}
          session={session}
          userName={user}
          initialText={question}
          autoAsk={autoAsk}
          initialPinned={pinned}
          canBuildDashboards={canBuild}
          onCreated={(s) => {
            setSessions((list) => [s, ...list])
            setCurrent(s.id)
          }}
          onChanged={sessionChanged}
          onDeleted={sessionDeleted}
          onOpenDashboard={openBoard}
          onOpenAnalysis={(q) => {
            go('analysis')
            setAnalysisQuery(q)
          }}
        />
      )}
      {tab === 'data' && (
        <MyData
          onAsk={(d) => {
            go('chat')
            setPinned([d])
          }}
        />
      )}
      {tab === 'analysis' && (
        <AnalysisView
          key={visit}
          fromQuery={analysisQuery}
          canSave={canBuild}
          onOpenDashboard={openBoard}
        />
      )}
      {tab === 'dashboard' && (
        <DashboardsView
          key={visit}
          user={user}
          openId={board}
          openView={board && board === link?.dashboard ? link.view : null}
          onAsk={(q) => ask(q, false)}
        />
      )}
      {tab === 'monitor' && (
        <main className="datasources bi-page-shell mx-auto w-full max-w-[1360px] min-w-0 px-6 py-6">
          <MonitorView
            key={visit}
            me={user}
            focus={item}
            onRan={() => setUnreadTick((t) => t + 1)}
            onOpenDashboard={openBoard}
          />
        </main>
      )}
      {tab === 'inbox' && (
        <main className="datasources bi-page-shell mx-auto w-full max-w-[1360px] min-w-0 px-6 py-6">
          <InboxView
            key={visit}
            onRead={() => setUnreadTick((t) => t + 1)}
            onAsk={(q) => ask(q, true)}
            onOpenDashboard={openBoard}
            onOpenItem={(id) => {
              go('monitor')
              setItem(id)
            }}
            onOpenDataset={(key) => {
              go('dataset')
              setOpenDataset(key)
            }}
            onOpenMetric={(key) => {
              go('catalog')
              setOpenMetric(key)
            }}
          />
        </main>
      )}
    </>
  )

  return (
    <div className="app flex h-screen flex-col bg-background text-foreground">
      {!hideChrome && (
        <header className="flex h-[52px] shrink-0 items-center gap-3 border-b border-separator bg-surface px-4 sm:px-5">
          <div className="flex items-center gap-2.5">
            <BrandMark />
            <h1 className="m-0 text-[15px] font-bold tracking-tight text-foreground">智析 BI</h1>
          </div>

          <nav aria-label="主导航" className="spaces flex flex-1 items-center justify-center">
            <div className="inline-flex items-center gap-0.5 rounded-lg border border-separator bg-surface-secondary p-0.5">
              <button
                type="button"
                aria-current={!org ? 'page' : undefined}
                onClick={() => go('chat')}
                className={`cursor-pointer rounded-md border-0 px-4 py-1 text-[13px] transition-[color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                  !org
                    ? 'bg-surface font-semibold text-foreground shadow-2xs'
                    : 'bg-transparent font-medium text-muted hover:text-foreground'
                }`}
              >
                我的
              </button>
              <button
                type="button"
                aria-current={org ? 'page' : undefined}
                onClick={() => go('catalog')}
                className={`cursor-pointer rounded-md border-0 px-4 py-1 text-[13px] transition-[color,box-shadow] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                  org
                    ? 'bg-surface font-semibold text-foreground shadow-2xs'
                    : 'bg-transparent font-medium text-muted hover:text-foreground'
                }`}
              >
                企业
              </button>
            </div>
          </nav>

          <div className="flex items-center gap-1.5">
            {!embedded && (
              <Button
                type="button"
                variant="ghost"
                size="sm"
                isIconOnly
                aria-label={`切换主题（当前：${THEME_LABEL[theme]}）`}
                className="text-muted hover:text-foreground"
                onPress={cycleTheme}
              >
                <ThemeIcon className="h-4 w-4" aria-hidden="true" />
              </Button>
            )}

            <button
              type="button"
              className={`inbox-button inline-flex cursor-pointer items-center gap-1.5 rounded-lg border px-2.5 py-1.5 text-[13px] font-medium transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-accent ${
                tab === 'inbox'
                  ? 'border-border bg-surface-secondary text-foreground'
                  : 'border-transparent bg-transparent text-muted hover:bg-surface-secondary hover:text-foreground'
              }`}
              aria-current={tab === 'inbox' ? 'page' : undefined}
              aria-label={unread > 0 ? `消息，${unread} 条未读` : '消息'}
              onClick={() => go('inbox')}
            >
              <Bell className="h-4 w-4" aria-hidden="true" />
              <span>消息</span>
              {unread > 0 && (
                <span className="count bi-num inline-flex min-w-5 items-center justify-center rounded-full bg-danger px-1.5 py-0.5 text-[10px] leading-none font-semibold text-danger-foreground">
                  {unread > 99 ? '99+' : unread}
                </span>
              )}
            </button>

            <div className="hidden items-center gap-2 rounded-lg border border-separator bg-surface-secondary/75 py-1 pr-2.5 pl-1.5 sm:flex">
              <span
                aria-hidden="true"
                className="flex h-5 w-5 items-center justify-center rounded-md bg-accent text-[11px] font-semibold text-accent-foreground"
              >
                {userInitial}
              </span>
              <span className="user text-xs font-medium text-foreground">{userLabel}</span>
            </div>
            <span className="user text-xs font-medium text-muted sm:hidden">{userLabel}</span>

            {!(authMode === 'staffos' && embedded) && (
              <Button
                type="button"
                variant="ghost"
                size="sm"
                className="gap-1.5 px-2.5 text-muted hover:text-foreground"
                onPress={() => {
                  auth.clear()
                  sessionStorage.removeItem('bi.user')
                  sessionStorage.removeItem('bi.displayName')
                  setUser(null)
                  setDisplayName(null)
                }}
              >
                <LogOut className="h-3.5 w-3.5" aria-hidden="true" />
                <span>退出</span>
              </Button>
            )}
          </div>
        </header>
      )}

      {hideChrome ? (
        <div
          className={`mine grid min-h-0 flex-1 transition-[grid-template-columns] duration-200 ${
            collapsed ? 'collapsed grid-cols-[56px_1fr]' : 'grid-cols-[236px_1fr]'
          }`}
        >
          <Sidebar
            embedded
            space={org ? 'org' : 'mine'}
            onSpaceChange={(s) => go(s === 'org' ? 'catalog' : 'chat')}
            page={tab}
            orgTabs={orgTabs}
            onNavigate={(p) => go(p)}
            sessions={sessions}
            current={tab === 'chat' ? current : null}
            onNewTask={() => go('chat')}
            onOpenSession={(id) => {
              setTab('chat')
              setCurrent(id)
            }}
            onSessionChanged={sessionChanged}
            onSessionDeleted={sessionDeleted}
            unread={unread}
            collapsed={collapsed}
            onToggle={() => setCollapsed((c) => !c)}
          />
          <div className="mine-main relative flex min-w-0 flex-col overflow-auto bg-background">
            {org ? orgContent : mineContent}
          </div>
        </div>
      ) : org ? (
        <div className="org flex min-h-0 flex-1 flex-col overflow-auto">
          <nav
            aria-label="企业导航"
            className="org-tabs sticky top-0 z-10 flex shrink-0 items-center gap-1 border-b border-separator bg-surface px-5"
          >
            {orgTabs.map(([key, label]) => {
              const Icon = ORG_TAB_ICONS[key]
              const active = tab === key
              return (
                <button
                  type="button"
                  key={key}
                  aria-current={active ? 'page' : undefined}
                  onClick={() => go(key)}
                  className={`relative inline-flex cursor-pointer items-center gap-2 border-0 border-b-2 bg-transparent px-3.5 py-3 text-sm transition-colors duration-150 focus-visible:outline-2 focus-visible:outline-offset-[-2px] focus-visible:outline-accent ${
                    active
                      ? 'border-accent font-semibold text-accent'
                      : 'border-transparent font-medium text-muted hover:text-foreground'
                  }`}
                >
                  <Icon className="h-4 w-4" aria-hidden="true" />
                  <span>{label}</span>
                </button>
              )
            })}
          </nav>

          <div className="flex-1">{orgContent}</div>
        </div>
      ) : (
        <div
          className={`mine grid min-h-0 flex-1 transition-[grid-template-columns] duration-200 ${
            collapsed ? 'collapsed grid-cols-[56px_1fr]' : 'grid-cols-[240px_1fr]'
          }`}
        >
          <Sidebar
            page={tab as MinePage}
            onNavigate={(p) => go(p)}
            sessions={sessions}
            current={tab === 'chat' ? current : null}
            onNewTask={() => go('chat')}
            onOpenSession={(id) => {
              setTab('chat')
              setCurrent(id)
            }}
            onSessionChanged={sessionChanged}
            onSessionDeleted={sessionDeleted}
            unread={unread}
            collapsed={collapsed}
            onToggle={() => setCollapsed((c) => !c)}
          />
          <div className="mine-main relative flex min-w-0 flex-col overflow-auto">
            {mineContent}
          </div>
        </div>
      )}
    </div>
  )
}
