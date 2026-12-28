import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  getDiagnosticsCache,
  invalidateDiagnosticsCache,
  setDiagnosticsCache,
} from './diagnosticsCache'

afterEach(() => {
  invalidateDiagnosticsCache()
  vi.useRealTimers()
})

describe('diagnosticsCache', () => {
  it('在有效期内命中缓存，超时后自动失效', () => {
    vi.useFakeTimers()
    vi.setSystemTime(new Date('2026-12-28T10:00:00Z'))
    setDiagnosticsCache('overview:24:ALL:0', { total: 3 })
    expect(getDiagnosticsCache('overview:24:ALL:0')).toEqual({ total: 3 })
    vi.advanceTimersByTime(31_000)
    expect(getDiagnosticsCache('overview:24:ALL:0')).toBeUndefined()
  })

  it('支持按前缀或全量清除缓存', () => {
    setDiagnosticsCache('overview:24:ALL:0', { a: 1 })
    setDiagnosticsCache('models:24', { b: 2 })
    invalidateDiagnosticsCache('overview:')
    expect(getDiagnosticsCache('overview:24:ALL:0')).toBeUndefined()
    expect(getDiagnosticsCache('models:24')).toEqual({ b: 2 })
    invalidateDiagnosticsCache()
    expect(getDiagnosticsCache('models:24')).toBeUndefined()
  })
})
