import { afterEach, describe, expect, it, vi } from 'vitest'
import { leaveForSso, returnFromSso, ssoRedirectUri } from './sso'

const start = () =>
  Promise.resolve({
    authorizationUrl: 'https://idp.example/auth?x=1',
    state: 's1',
    transaction: 't1',
  })

describe('single sign-on in the browser', () => {
  afterEach(() => {
    sessionStorage.clear()
    window.history.replaceState(null, '', '/')
  })

  it('comes back to the shared link it left from', async () => {
    window.history.replaceState(null, '', '/?dashboard=d1&view=v1')
    const leave = vi.fn()
    await leaveForSso(start, leave)
    expect(leave).toHaveBeenCalledWith('https://idp.example/auth?x=1')
    expect(ssoRedirectUri()).toBe(window.location.origin + '/')

    window.history.replaceState(null, '', '/?code=c1&state=s1')
    const finish = vi.fn(() => Promise.resolve('session'))
    await expect(returnFromSso(finish)).resolves.toBe('session')
    expect(finish).toHaveBeenCalledWith('c1', 's1', 't1')
    expect(window.location.search).toBe('?dashboard=d1&view=v1')
    expect(returnFromSso(finish)).toBeNull()
  })

  it('refuses an answer this page did not ask for', async () => {
    const finish = vi.fn(() => Promise.resolve('session'))
    window.history.replaceState(null, '', '/?code=c1&state=forged')
    await expect(returnFromSso(finish)).rejects.toThrow('登录请求已失效')

    await leaveForSso(start, vi.fn())
    window.history.replaceState(null, '', '/?code=c1&state=forged')
    await expect(returnFromSso(finish)).rejects.toThrow('登录请求已失效')

    sessionStorage.setItem('bi.sso', '{broken')
    window.history.replaceState(null, '', '/?code=c1&state=s1')
    await expect(returnFromSso(finish)).rejects.toThrow('登录请求已失效')
    expect(finish).not.toHaveBeenCalled()
    expect(window.location.search).toBe('')
  })

  it('says when the user cancelled or the provider failed', async () => {
    const finish = vi.fn(() => Promise.resolve('session'))
    await leaveForSso(start, vi.fn())
    window.history.replaceState(null, '', '/?error=access_denied&state=s1')
    await expect(returnFromSso(finish)).rejects.toThrow('已取消')
    await leaveForSso(start, vi.fn())
    window.history.replaceState(null, '', '/?error=server_error&state=s1')
    await expect(returnFromSso(finish)).rejects.toThrow('未完成')
  })

  it('leaves other addresses alone', () => {
    window.history.replaceState(null, '', '/?report=r1')
    expect(returnFromSso(vi.fn())).toBeNull()
    expect(window.location.search).toBe('?report=r1')
  })
})
