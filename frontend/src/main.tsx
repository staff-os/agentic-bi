import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'
import { ErrorBoundary } from './components/ErrorBoundary'
import { api } from './lib/api'
import { returnFromSso } from './lib/sso'
import './styles/app.css'

// Before anything reads the address: it still carries what the identity provider returned.
const sso = returnFromSso(api.sso.finish)

const root = document.getElementById('root')
if (root) {
  createRoot(root).render(
    <StrictMode>
      <ErrorBoundary title="工作台发生意外错误">
        <App sso={sso} />
      </ErrorBoundary>
    </StrictMode>,
  )
}
