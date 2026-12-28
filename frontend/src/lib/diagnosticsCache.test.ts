import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  invalidateDiagnosticsCache,
  setDiagnosticsCache,
  setDiagnosticsCacheScope,
} from './diagnosticsCache'

afterEach(() => {
  setDiagnosticsCacheScope(null)
  vi.useRealTimers()
})

describe('diagnosticsCache', () => {
  it('在有效期内命中缓存，超时后自动失效', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-28T10:00:00Z'))
    setDiagnosticsCacheScope('t1:ada')
    setDiagnosticsCache('overview:24:ALL:0', { total: 3 })
    expect(getDiagnosticsCache('overview:24:ALL:0')).toEqual({ total: 3 })
    vi.advanceTimersByTime(31_000)
    expect(getDiagnosticsCache('overview:24:ALL:0')).toBeUndefined()
  })

  it('支持按前缀或全量清除缓存', () => {
    setDiagnosticsCacheScope('t1:ada')
    setDiagnosticsCache('overview:24:ALL:0', { a: 1 })
    setDiagnosticsCache('models:24', { b: 2 })
    invalidateDiagnosticsCache('overview:')
    expect(getDiagnosticsCache('overview:24:ALL:0')).toBeUndefined()
    expect(getDiagnosticsCache('models:24')).toEqual({ b: 2 })
    invalidateDiagnosticsCache()
    expect(getDiagnosticsCache('models:24')).toBeUndefined()
  })

  it('切换会话或登出时隔离并清空缓存，且阻止旧会话在途响应回填', () => {
    setDiagnosticsCacheScope('t1:ada')
    const oldEpoch = diagnosticsCacheSession()
    setDiagnosticsCache('budget', { tenant: 't1' }, oldEpoch)
    expect(getDiagnosticsCache('budget')).toEqual({ tenant: 't1' })

    // 登出后立即清空
    setDiagnosticsCacheScope(null)
    expect(getDiagnosticsCache('budget')).toBeUndefined()

    // 另一租户管理员登录，旧请求晚返回不得回填新会话缓存
    setDiagnosticsCacheScope('t2:bob')
    setDiagnosticsCache('budget', { tenant: 't1-stale' }, oldEpoch)
    expect(getDiagnosticsCache('budget')).toBeUndefined()

    const newEpoch = diagnosticsCacheSession()
    setDiagnosticsCache('budget', { tenant: 't2' }, newEpoch)
    expect(getDiagnosticsCache('budget')).toEqual({ tenant: 't2' })
  })
})
