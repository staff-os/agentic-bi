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
import { Sidebar, type MinePage } from './components/workspace/Sidebar'
import { api, auth } from './lib/api'
import type { SemanticQuery } from './lib/dashboard'
import { linkTarget } from './lib/dashboardView'
import {
  createPortalBridge,
  currentMount,
  isEmbeddedInPortal,
  isPortalContext,
  type PortalBridge,
} from './lib/portal'
import type { DemoUser, SessionInfo } from './lib/types'
import type { PinnedDataset } from './lib/workspace'

type OrgTab = 'catalog' | 'datasource' | 'dataset' | 'steward' | 'permission'
type Tab = MinePage | OrgTab

const ORG_TABS: OrgTab[] = ['catalog', 'datasource', 'dataset', 'steward', 'permission']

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

/** Below this width the side bar starts collapsed. */
const NARROW = 900

/** How often the unread count is refreshed while the app is open. */
const UNREAD_EVERY_MS = 60_000

/** Sign-in with a demo user (dev and e2e profiles); production signs in through OIDC. */
function SignIn({ onSignedIn }: { onSignedIn: (user: string) => void }) {
  const [users, setUsers] = useState<Record<string, DemoUser>>({})
  const [error, setError] = useState<string | null>(null)
  useEffect(() => {
    api.demoUsers().then(setUsers, (e: Error) => setError(e.message))
  }, [])
  return (
    <main className="signin">
      <h1>智析 BI</h1>
      <p>选择一个演示账号登录：</p>
      {error && <p role="alert">{error}</p>}
      <ul>
        {Object.entries(users).map(([id, u]) => (
          <li key={id}>
            <button
              type="button"
              onClick={() =>
                void api.signIn(id).then(
                  () => onSignedIn(id),
                  (e: Error) => setError(e.message),
                )
              }
            >
              {u.name}（{id}）
            </button>
          </li>
        ))}
      </ul>
    </main>
  )
}

export function App() {
  const portalMode = isPortalContext()
  const embedded = isEmbeddedInPortal()
  const bridgeRef = useRef<PortalBridge | null>(null)
  const [user, setUser] = useState<string | null>(() =>
    auth.token() ? sessionStorage.getItem('bi.user') : null,
  )
  const [displayName, setDisplayName] = useState<string | null>(() =>
    auth.token() ? sessionStorage.getItem('bi.user') : null,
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
    const bridge = createPortalBridge()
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
        <main className="signin">
          <h1>智析 BI</h1>
          <p>正在校验 StaffOS 会话…</p>
        </main>
      )
    }
    if (portalMode && portalError) {
      return (
        <main className="signin">
          <h1>智析 BI</h1>
          <p role="alert">无法完成 StaffOS 登录校验：{portalError}</p>
          <button
            type="button"
            onClick={() => {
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
          </button>
        </main>
      )
    }
    return (
      <SignIn
        onSignedIn={(u) => {
          sessionStorage.setItem('bi.user', u)
          setUser(u)
          setDisplayName(u)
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
  return (
    <div className="app">
      <header>
        <h1>智析 BI</h1>
        <nav aria-label="主导航" className="spaces">
          <button type="button" aria-current={!org ? 'page' : undefined} onClick={() => go('chat')}>
            我的
          </button>
          <button
            type="button"
            aria-current={org ? 'page' : undefined}
            onClick={() => go('catalog')}
          >
            企业
          </button>
        </nav>
        <button
          type="button"
          className="inbox-button"
          aria-current={tab === 'inbox' ? 'page' : undefined}
          aria-label={unread > 0 ? `消息，${unread} 条未读` : '消息'}
          onClick={() => go('inbox')}
        >
          消息{unread > 0 && <span className="count">{unread > 99 ? '99+' : unread}</span>}
        </button>
        <span className="user">{displayName ?? user}</span>
        {!(authMode === 'staffos' && embedded) && (
          <button
            type="button"
            onClick={() => {
              auth.clear()
              setUser(null)
              setDisplayName(null)
            }}
          >
            退出
          </button>
        )}
      </header>
      {org ? (
        <div className="org">
          <nav aria-label="企业导航" className="org-tabs">
            {orgTabs.map(([key, label]) => (
              <button
                type="button"
                key={key}
                aria-current={tab === key ? 'page' : undefined}
                onClick={() => go(key)}
              >
                {label}
              </button>
            ))}
          </nav>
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
        </div>
      ) : (
        <div className={collapsed ? 'mine collapsed' : 'mine'}>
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
          <div className="mine-main">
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
              <main className="datasources">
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
              <main className="datasources">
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
          </div>
        </div>
      )}
    </div>
  )
}
