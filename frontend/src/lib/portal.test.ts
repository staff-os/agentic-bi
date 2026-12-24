import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  PORTAL_BRIDGE_CHANNEL,
  apiUrl,
  applyPortalTheme,
  createPortalBridge,
  isPortalContext,
  parseMountPath,
} from './portal'

describe('portal', () => {
  afterEach(() => {
    window.history.replaceState({}, '', '/')
    delete document.documentElement.dataset.theme
    document.documentElement.classList.remove('light', 'dark')
    vi.restoreAllMocks()
  })

  it('parses StaffOS mount paths and rewrites API URLs only when mounted', () => {
    expect(parseMountPath('/')).toBeNull()
    expect(parseMountPath('/apps/bi/')).toEqual({
      productKey: 'bi',
      mountPath: '/apps/bi',
      apiPrefix: '/api/bi',
    })
    expect(parseMountPath('/apps/bi-prod/dashboards')).toEqual({
      productKey: 'bi-prod',
      mountPath: '/apps/bi-prod',
      apiPrefix: '/api/bi-prod',
    })

    expect(apiUrl('/api/v1/sessions')).toBe('/api/v1/sessions')
    expect(isPortalContext()).toBe(false)

    window.history.replaceState({}, '', '/apps/bi/')
    expect(isPortalContext()).toBe(true)
    expect(apiUrl('/api/v1/sessions')).toBe('/api/bi/api/v1/sessions')
    expect(apiUrl('/api/bi/api/v1/sessions')).toBe('/api/bi/api/v1/sessions')
    expect(apiUrl('/other')).toBe('/other')
  })

  it('handles PORTAL_INIT and THEME_CHANGE messages from the same origin', () => {
    const onInit = vi.fn()
    const onThemeChange = vi.fn()
    const bridge = createPortalBridge({ onInit, onThemeChange })

    window.dispatchEvent(
      new MessageEvent('message', {
        origin: 'https://evil.example',
        data: {
          channel: PORTAL_BRIDGE_CHANNEL,
          type: 'THEME_CHANGE',
          payload: { theme: 'dark' },
        },
      }),
    )
    expect(onThemeChange).not.toHaveBeenCalled()

    window.dispatchEvent(
      new MessageEvent('message', {
        origin: window.location.origin,
        data: {
          channel: PORTAL_BRIDGE_CHANNEL,
          type: 'PORTAL_INIT',
          payload: { theme: 'dark', productKey: 'bi', hideChrome: true },
        },
      }),
    )
    expect(document.documentElement.dataset.theme).toBe('dark')
    expect(document.documentElement.classList.contains('dark')).toBe(true)
    expect(document.documentElement.classList.contains('light')).toBe(false)
    expect(onInit).toHaveBeenCalledWith({ theme: 'dark', productKey: 'bi', hideChrome: true })

    window.dispatchEvent(
      new MessageEvent('message', {
        origin: window.location.origin,
        data: {
          channel: PORTAL_BRIDGE_CHANNEL,
          type: 'THEME_CHANGE',
          payload: { theme: 'blue-nssa' },
        },
      }),
    )
    expect(document.documentElement.dataset.theme).toBe('blue-nssa')
    expect(document.documentElement.classList.contains('light')).toBe(true)
    expect(document.documentElement.classList.contains('dark')).toBe(false)
    expect(onThemeChange).toHaveBeenCalledWith('blue-nssa')

    applyPortalTheme('light')
    expect(document.documentElement.dataset.theme).toBe('light')
    expect(document.documentElement.classList.contains('light')).toBe(true)

    // Top-level window calls should be safe no-ops.
    bridge.notifyRouteChange('/apps/bi/', '智析 BI')
    bridge.notifySessionExpired('expired')
    bridge.destroy()
  })
})
