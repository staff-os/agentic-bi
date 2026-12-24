/** Browser sign-in through the company's identity provider. */

/** Where to send the browser, and what to hand back afterwards. */
export interface SsoStart {
  authorizationUrl: string
  state: string
  transaction: string
}

interface Pending {
  state: string
  transaction: string
  /** The query the page had, such as a shared dashboard link. */
  search: string
}

const PENDING = 'bi.sso'

/** The address the provider returns to; it has to be registered there exactly like this. */
export function ssoRedirectUri(): string {
  return window.location.origin + window.location.pathname
}

/** Leaves for the provider's sign-in page, remembering where the user wanted to go. */
export async function leaveForSso(
  start: (redirectUri: string) => Promise<SsoStart>,
  leave: (url: string) => void = (url) => window.location.assign(url),
): Promise<void> {
  const s = await start(ssoRedirectUri())
  const pending: Pending = {
    state: s.state,
    transaction: s.transaction,
    search: window.location.search,
  }
  sessionStorage.setItem(PENDING, JSON.stringify(pending))
  leave(s.authorizationUrl)
}

function takePending(): Pending | null {
  const raw = sessionStorage.getItem(PENDING)
  sessionStorage.removeItem(PENDING)
  try {
    return raw ? (JSON.parse(raw) as Pending) : null
  } catch {
    return null
  }
}

/**
 * Finishes the sign-in when the provider has just returned to this page, and puts back the address
 * the user started from. Null when the page was opened any other way.
 */
export function returnFromSso<T>(
  finish: (code: string, state: string, transaction: string) => Promise<T>,
): Promise<T> | null {
  const query = new URLSearchParams(window.location.search)
  const state = query.get('state')
  const code = query.get('code')
  if (!state || !(code || query.get('error'))) return null
  const pending = takePending()
  window.history.replaceState(null, '', window.location.pathname + (pending?.search ?? ''))
  if (!pending || pending.state !== state) {
    return Promise.reject(new Error('登录请求已失效，请重新登录'))
  }
  if (!code) {
    const cancelled = query.get('error') === 'access_denied'
    return Promise.reject(new Error(cancelled ? '已取消单点登录' : '单点登录未完成，请重试'))
  }
  return finish(code, state, pending.transaction)
}
