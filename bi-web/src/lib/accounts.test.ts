import { describe, expect, it, vi } from 'vitest'
import {
  accountState,
  accountsApi,
  checkAccount,
  checkPassword,
  roleChoices,
  roleHint,
  roleLabel,
  type AccountView,
} from './accounts'

const draft = { displayName: '王小明', email: '', roles: ['viewer'], clearance: 0 }

const account: AccountView = {
  username: 'wang',
  displayName: '王小明',
  email: null,
  roles: ['viewer'],
  clearance: 0,
  enabled: true,
  temporaryPassword: false,
  lastLoginAt: null,
  lockedUntil: null,
  self: false,
}

describe('built-in accounts', () => {
  it('checks the form before it is sent', () => {
    expect(checkAccount(draft, ' Wang.Xm ')).toEqual({})
    expect(checkAccount(draft)).toEqual({})
    expect(Object.keys(checkAccount(draft, 'a b'))).toEqual(['username'])
    expect(
      Object.keys(checkAccount({ ...draft, displayName: ' ', email: 'nope', roles: [] }, 'x')),
    ).toEqual(['username', 'displayName', 'email', 'roles'])
  })

  it('checks a new password like the server does', () => {
    expect(checkPassword('', 'new-password', 'new-password')).toContain('当前密码')
    expect(checkPassword('old', 'short', 'short')).toContain('至少 8 位')
    expect(checkPassword('old', '密'.repeat(25), '密'.repeat(25))).toContain('过长')
    expect(checkPassword('same-password', 'same-password', 'same-password')).toContain('相同')
    expect(checkPassword('old', 'new-password', 'new-passwort')).toContain('不一致')
    expect(checkPassword('old', '密'.repeat(24), '密'.repeat(24))).toBeNull()
  })

  it('shows the state that matters most', () => {
    expect(accountState(account)).toBe('active')
    expect(accountState({ ...account, temporaryPassword: true })).toBe('temporary')
    const locked = { ...account, temporaryPassword: true, lockedUntil: '2026-12-15T00:15:00Z' }
    expect(accountState(locked)).toBe('locked')
    expect(accountState({ ...locked, enabled: false })).toBe('disabled')
  })

  it('names known roles and keeps unknown ones usable', () => {
    expect(roleLabel('admin')).toBe('平台管理员')
    expect(roleLabel('finance')).toBe('finance')
    expect(roleHint('finance')).toContain('业务域')
    expect(roleChoices(['viewer', 'admin'], ['admin', 'retired'])).toEqual([
      'viewer',
      'admin',
      'retired',
    ])
  })

  it('calls the account endpoints', async () => {
    const call = vi.fn(() => Promise.resolve(undefined as never))
    const api = accountsApi(call)
    await api.capabilities()
    await api.list()
    await api.create('wang', draft)
    await api.update('a@b', draft)
    await api.enable('wang', false)
    await api.resetPassword('wang')
    await api.unlock('wang')
    expect(call.mock.calls.map((c: unknown[]) => c[0])).toEqual([
      '/api/v1/accounts/capabilities',
      '/api/v1/accounts',
      '/api/v1/accounts',
      '/api/v1/accounts/a%40b',
      '/api/v1/accounts/wang/state',
      '/api/v1/accounts/wang/password',
      '/api/v1/accounts/wang/lock',
    ])
  })
})
