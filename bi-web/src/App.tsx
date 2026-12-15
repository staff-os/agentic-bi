import { useEffect, useState } from 'react'
import { CatalogView } from './components/CatalogView'
import { ChatView } from './components/ChatView'
import { DataSourcesView } from './components/datasource/DataSourcesView'
import { StewardView } from './components/StewardView'
import { api, auth } from './lib/api'
import type { DemoUser } from './lib/types'

type Tab = 'chat' | 'catalog' | 'datasource' | 'steward'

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
    ['catalog', '指标目录'],
    ['datasource', '数据源'],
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
      {tab === 'chat' && <ChatView />}
      {tab === 'catalog' && <CatalogView />}
      {tab === 'datasource' && <DataSourcesView key={visit} />}
      {tab === 'steward' && <StewardView />}
    </div>
  )
}
