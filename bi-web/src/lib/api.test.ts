import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, api, auth, followSession } from './api'
import type { SessionEvent } from './types'

function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  })
}

function sse(events: { seq: number; type: string }[]): Response {
  const text = events
    .map((e) => `id:${e.seq}\nevent:${e.type}\ndata:${JSON.stringify({ ...e, payload: {} })}\n\n`)
    .join('')
  return new Response(text, { headers: { 'Content-Type': 'text/event-stream' } })
}

const fetchMock = vi.fn<typeof fetch>()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  sessionStorage.clear()
})

afterEach(() => {
  fetchMock.mockReset()
  vi.unstubAllGlobals()
  vi.useRealTimers()
})

describe('api', () => {
  it('signs in and sends the token on later calls', async () => {
    fetchMock.mockResolvedValueOnce(json({ token: 'tok' }))
    await api.signIn('alice')
    expect(auth.token()).toBe('tok')

    fetchMock.mockResolvedValueOnce(json({ id: 's1', title: 't', createdAt: '' }))
    await api.newSession('t')
    const [url, init] = fetchMock.mock.calls[1] ?? []
    expect(url).toBe('/api/v1/sessions')
    const headers = new Headers(init?.headers)
    expect(headers.get('Authorization')).toBe('Bearer tok')
    expect(headers.get('Content-Type')).toBe('application/json')
    auth.clear()
    expect(auth.token()).toBeNull()
  })

  it('turns error bodies into ApiError with the stable code', async () => {
    fetchMock.mockResolvedValueOnce(
      json({ code: 'PERMISSION_DENIED', message: 'no access', details: {} }, 403),
    )
    const err = await api.catalog().catch((e: unknown) => e)
    expect(err).toBeInstanceOf(ApiError)
    expect(err).toMatchObject({ status: 403, code: 'PERMISSION_DENIED', message: 'no access' })

    fetchMock.mockResolvedValueOnce(new Response('oops', { status: 502, statusText: 'Bad' }))
    await expect(api.sessions()).rejects.toMatchObject({ code: 'HTTP_502' })
  })

  it('posts messages, plan confirmations and card actions', async () => {
    fetchMock.mockImplementation(async () => json({ accepted: true }))
    await api.send('s1', '上周GMV')
    await api.confirmPlan('p1', { addDimensions: [], removeNodes: [] })
    await api.cardAction('c1', 'confirm')
    await api.cards()
    await api.demoUsers()
    expect(fetchMock.mock.calls.map((c) => c[0])).toEqual([
      '/api/v1/sessions/s1/messages',
      '/api/v1/plans/p1/confirm',
      '/api/v1/evolution/cards/c1/confirm',
      '/api/v1/evolution/cards',
      '/api/v1/dev/users',
    ])
  })
})

describe('followSession', () => {
  it('resumes after a dropped stream without losing or repeating events', async () => {
    vi.useFakeTimers()
    fetchMock
      .mockResolvedValueOnce(
        sse([
          { seq: 1, type: 'user_message' },
          { seq: 2, type: 'answer' },
        ]),
      )
      .mockResolvedValueOnce(
        sse([
          { seq: 2, type: 'answer' },
          { seq: 3, type: 'turn_done' },
        ]),
      )
      .mockImplementation(() => new Promise(() => {}))
    const seen: SessionEvent[] = []
    const sub = followSession('s1', (e) => seen.push(e))
    await vi.advanceTimersByTimeAsync(1500)
    sub.close()
    expect(seen.map((e) => e.seq)).toEqual([1, 2, 3])
    const second = new Headers(fetchMock.mock.calls[1]?.[1]?.headers)
    expect(second.get('Last-Event-ID')).toBe('2')
  })

  it('stops on authorization failures', async () => {
    fetchMock.mockResolvedValueOnce(new Response('', { status: 403 }))
    const sub = followSession('s1', () => {})
    await new Promise((r) => setTimeout(r, 10))
    expect(fetchMock).toHaveBeenCalledTimes(1)
    sub.close()
  })
})
