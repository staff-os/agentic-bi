import { useEffect, useState } from 'react'
import { CatalogView } from './components/CatalogView'
import { ChatView } from './components/ChatView'
import { DataSourcesView } from './components/datasource/DataSourcesView'
import { DashboardsView } from './components/dashboard/DashboardsView'
import { DatasetsView } from './components/dataset/DatasetsView'
import { StewardView } from './components/StewardView'
import { api, auth } from './lib/api'
import type { DemoUser } from './lib/types'

type Tab = 'chat' | 'dashboard' | 'catalog' | 'datasource' | 'dataset' | 'steward'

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
  const [user, setUser] = useState<string | null>(() =>
    auth.token() ? sessionStorage.getItem('bi.user') : null,
  )
  const [tab, setTab] = useState<Tab>('chat')
  // Clicking a tab again starts it over (e.g. back to the data source list).
  const [visit, setVisit] = useState(0)
  // A question picked elsewhere (e.g. after publishing a dataset) to ask in 问数.
  const [question, setQuestion] = useState('')
  // A table picked in a data source's detail to start a dataset on.
  const [modelOn, setModelOn] = useState<{ dataSource: string; table: string } | null>(null)
  // A dashboard to open (e.g. after adding an answer to it).
  const [board, setBoard] = useState<string | null>(null)
  const [canBuild, setCanBuild] = useState(false)

  useEffect(() => {
    if (!user) return
    api.dashboards.capabilities().then(
      (c) => setCanBuild(c.canCreate),
      () => setCanBuild(false),
    )
  }, [user])

  if (!user) {
    return (
      <SignIn
        onSignedIn={(u) => {
          sessionStorage.setItem('bi.user', u)
          setUser(u)
        }}
      />
    )
  }
  const tabs: [Tab, string][] = [
    ['chat', '问数'],
    ['dashboard', '看板'],
    ['catalog', '指标目录'],
    ['datasource', '数据源'],
    ['dataset', '数据集'],
    ['steward', '口径治理'],
  ]
  return (
    <div className="app">
      <header>
        <h1>智析 BI</h1>
        <nav aria-label="主导航">
          {tabs.map(([key, label]) => (
            <button
              type="button"
              key={key}
              aria-current={tab === key ? 'page' : undefined}
              onClick={() => {
                setTab(key)
                setQuestion('')
                setModelOn(null)
                setBoard(null)
                setVisit((v) => v + 1)
              }}
            >
              {label}
            </button>
          ))}
        </nav>
        <span className="user">{user}</span>
        <button
          type="button"
          onClick={() => {
            auth.clear()
            setUser(null)
          }}
        >
          退出
        </button>
      </header>
      {tab === 'chat' && (
        <ChatView
          key={visit}
          initialText={question}
          canBuildDashboards={canBuild}
          onOpenDashboard={(id) => {
            setBoard(id)
            setTab('dashboard')
            setVisit((v) => v + 1)
          }}
        />
      )}
      {tab === 'dashboard' && (
        <DashboardsView
          key={visit}
          user={user}
          openId={board}
          onAsk={(q) => {
            setQuestion(q)
            setTab('chat')
            setVisit((v) => v + 1)
          }}
        />
      )}
      {tab === 'catalog' && <CatalogView />}
      {tab === 'datasource' && (
        <DataSourcesView
          key={visit}
          onModel={(dataSource, table) => {
            setModelOn({ dataSource, table })
            setTab('dataset')
            setVisit((v) => v + 1)
          }}
        />
      )}
      {tab === 'dataset' && (
        <DatasetsView
          key={visit}
          preset={modelOn}
          onAsk={(q) => {
            setQuestion(q)
            setTab('chat')
            setVisit((v) => v + 1)
          }}
        />
      )}
      {tab === 'steward' && <StewardView />}
    </div>
  )
}
