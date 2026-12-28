import { afterEach, beforeEach, describe, it, expect, vi } from 'vitest'
import { api, auth, lookupDiagnostic } from './api'
import { DeliveryTracker, validId } from './diagnostics'
import type { SessionEvent } from './types'

const id = '00000000-0000-4000-8000-1234567890ab'
const previous = '00000000-0000-4000-8000-1234567890cd'
const done: SessionEvent = {
  sessionId: 's',
  operationId: id,
  seq: 4,
  type: 'turn_done',
  at: '',
  payload: { text: '不能出现在回执' },
}
const fetchMock = vi.fn<typeof fetch>()

beforeEach(() => {
  vi.stubGlobal('fetch', fetchMock)
  fetchMock.mockImplementation(async () => new Response(null, { status: 204 }))
  sessionStorage.clear()
})
afterEach(() => {
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  fetchMock.mockReset()
  sessionStorage.clear()
})

describe('按操作编号核对问数交付', () => {
  it('按服务端编号查诊断，冲突时保留响应头中的编号', async () => {
    expect(validId(id)).toBe(true)
    expect(validId('../users')).toBe(false)
    const controller = new AbortController()
    await lookupDiagnostic(id, controller.signal)
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/diagnostics/operations/' + id)
    expect(fetchMock.mock.calls[0]?.[1]?.signal).toBe(controller.signal)
    fetchMock.mockResolvedValueOnce(
      new Response('{}', { status: 409, headers: { 'X-Operation-Id': id } }),
    )
    await expect(api.send('s', '问题')).rejects.toMatchObject({ status: 409, operationId: id })
  })
  it('历史、心跳、占位和被拒绝的请求都不写展示回执', () => {
    const t = new DeliveryTracker()
    t.received(done)
    t.paint(id, true)
    const cancel = t.start()
    t.received(done)
    t.paint(id, true)
    cancel()
    const finish = t.start()
    finish(previous)
    t.received({ ...done, operationId: previous, type: 'intent' })
    t.received({ ...done, operationId: undefined })
    t.paint(previous, false)
    expect(fetchMock).not.toHaveBeenCalled()
  })
  it('SSE 比提交应答更早到达时仍只为本次提交回执，不上传正文', () => {
    const now = vi.spyOn(performance, 'now').mockReturnValue(20)
    const t = new DeliveryTracker()
    const finish = t.start()
    t.received({ ...done, operationId: previous })
    t.paint(previous, true)
    now.mockReturnValue(45)
    t.paint(id, false)
    t.received(done)
    now.mockReturnValue(102)
    t.paint(id, true)
    expect(fetchMock).not.toHaveBeenCalled()
    finish(id)
    t.paint(id, true)
    t.received(done)
    expect(
      fetchMock.mock.calls.map(([url, init]) => [url, JSON.parse(String(init?.body))]),
    ).toEqual([
      [
        '/api/v1/diagnostics/operations/' + id + '/receipt',
        { seq: 4, kind: 'received', mode: 'live' },
      ],
      [
        '/api/v1/diagnostics/operations/' + id + '/receipt',
        { seq: 4, kind: 'rendered', mode: 'live', firstMs: 25, renderMs: 82 },
      ],
    ])
  })
  it('断线后再发起的提问重新计为实时交付', () => {
    const t = new DeliveryTracker()
    const finish = t.start()
    t.disconnected()
    t.received(done)
    finish(id)
    t.start()(previous)
    t.received({ ...done, operationId: previous, seq: 9 })
    expect(fetchMock.mock.calls.map(([, init]) => JSON.parse(String(init?.body)).mode)).toEqual([
      'recovery',
      'live',
    ])
  })
  it('只在断线期间尚未收到终态的操作计为恢复。回执失败不影响会话', async () => {
    auth.set('active')
    fetchMock
      .mockResolvedValueOnce(new Response('', { status: 401 }))
      .mockRejectedValueOnce(new Error('采集不可用'))
    const t = new DeliveryTracker()
    t.start()(id)
    const finish = t.start()
    t.received(done)
    t.disconnected()
    finish(previous)
    t.paint(id, true, false)
    t.failed(previous)
    t.received({ ...done, operationId: previous, seq: 9 })
    t.received({ ...done, operationId: previous, seq: 9 })
    t.paint(previous, true)
    await Promise.resolve()
    expect(auth.token()).toBe('active')
    expect(fetchMock.mock.calls.map(([, init]) => JSON.parse(String(init?.body)))).toEqual([
      { seq: 4, kind: 'received', mode: 'live' },
      { seq: 4, kind: 'rendered', mode: 'live', renderMs: expect.any(Number) },
      { seq: 9, kind: 'received', mode: 'recovery' },
      { seq: 9, kind: 'failed', mode: 'recovery' },
    ])
  })
})
