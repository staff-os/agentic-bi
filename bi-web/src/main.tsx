import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { App } from './App'
import { api } from './lib/api'
import { returnFromSso } from './lib/sso'
import './styles/app.css'

// Before anything reads the address: it still carries what the identity provider returned.
const sso = returnFromSso(api.sso.finish)

const root = document.getElementById('root')
if (root) {
  createRoot(root).render(
    <StrictMode>
      <App sso={sso} />
    </StrictMode>,
  )
}
