/**
 * Zero-dependency bridge and mount-path adapter for running inside StaffOS Platform
 * (`/apps/<productKey>/` + `/api/<productKey>/...`).
 */

export const PORTAL_BRIDGE_CHANNEL = 'staffos-platform-portal-v1'

export type PortalTheme = 'light' | 'dark' | 'blue-nssa'

export interface MountInfo {
  productKey: string
  mountPath: string
  apiPrefix: string
}

export interface PortalBridgeHandlers {
  onInit?: (payload: { theme: PortalTheme; productKey: string; hideChrome: boolean }) => void
  onThemeChange?: (theme: PortalTheme) => void
}

export interface PortalBridge {
  notifyRouteChange: (path: string, title?: string) => void
  notifySessionExpired: (reason?: string) => void
  destroy: () => void
}

const MOUNT_RE = /^\/apps\/([a-z][a-z0-9_-]*)(?:\/|$)/

export function parseMountPath(pathname: string): MountInfo | null {
  const m = MOUNT_RE.exec(pathname)
  if (!m?.[1]) return null
  const productKey = m[1]
  return {
    productKey,
    mountPath: `/apps/${productKey}`,
    apiPrefix: `/api/${productKey}`,
  }
}

export function currentMount(): MountInfo | null {
  if (typeof window === 'undefined') return null
  return parseMountPath(window.location.pathname)
}

/** Prefixes `/api/...` paths with `/api/<productKey>` when mounted under `/apps/<productKey>/`. */
export function apiUrl(path: string): string {
  const mount = currentMount()
  if (!mount || !path.startsWith('/api/')) return path
  if (path.startsWith(`${mount.apiPrefix}/`)) return path
  return `${mount.apiPrefix}${path}`
}

export function isEmbeddedInPortal(): boolean {
  try {
    return typeof window !== 'undefined' && window.self !== window.top
  } catch {
    return true
  }
}

export function isPortalContext(): boolean {
  return isEmbeddedInPortal() || currentMount() !== null
}

export function applyPortalTheme(theme: PortalTheme): void {
  if (typeof document !== 'undefined') {
    const root = document.documentElement
    root.dataset.theme = theme
    root.classList.remove('light', 'dark')
    root.classList.add(theme === 'dark' ? 'dark' : 'light')
  }
}

function isPortalTheme(value: unknown): value is PortalTheme {
  return value === 'light' || value === 'dark' || value === 'blue-nssa'
}

export function postSessionExpired(reason?: string): void {
  if (!isEmbeddedInPortal()) return
  window.parent.postMessage(
    {
      channel: PORTAL_BRIDGE_CHANNEL,
      type: 'SESSION_EXPIRED',
      payload: { reason },
    },
    window.location.origin,
  )
}

export function createPortalBridge(handlers: PortalBridgeHandlers = {}): PortalBridge {
  const origin = typeof window !== 'undefined' ? window.location.origin : ''

  const listener = (event: MessageEvent) => {
    if (event.origin !== origin) return
    const raw: unknown = event.data
    if (!raw || typeof raw !== 'object') return
    const msg = raw as { channel?: unknown; type?: unknown; payload?: unknown }
    if (msg.channel !== PORTAL_BRIDGE_CHANNEL) return
    if (msg.type === 'PORTAL_INIT' && msg.payload && typeof msg.payload === 'object') {
      const p = msg.payload as { theme?: unknown; productKey?: unknown; hideChrome?: unknown }
      if (isPortalTheme(p.theme)) {
        applyPortalTheme(p.theme)
        handlers.onInit?.({
          theme: p.theme,
          productKey: typeof p.productKey === 'string' ? p.productKey : 'bi',
          hideChrome: Boolean(p.hideChrome),
        })
      }
    } else if (msg.type === 'THEME_CHANGE' && msg.payload && typeof msg.payload === 'object') {
      const p = msg.payload as { theme?: unknown }
      if (isPortalTheme(p.theme)) {
        applyPortalTheme(p.theme)
        handlers.onThemeChange?.(p.theme)
      }
    }
  }

  if (typeof window !== 'undefined') {
    window.addEventListener('message', listener)
  }

  return {
    notifyRouteChange(path: string, title?: string) {
      if (!isEmbeddedInPortal()) return
      window.parent.postMessage(
        {
          channel: PORTAL_BRIDGE_CHANNEL,
          type: 'ROUTE_SYNC',
          payload: { path, title },
        },
        origin,
      )
    },
    notifySessionExpired(reason?: string) {
      postSessionExpired(reason)
    },
    destroy() {
      if (typeof window !== 'undefined') {
        window.removeEventListener('message', listener)
      }
    },
  }
}
