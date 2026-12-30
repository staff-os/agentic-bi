import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ApiError, api, auth, followSession } from './api'
import type { SessionEvent } from './types'
import type { DatasetSpec, FieldSpec, JoinSpec } from './dataset'
import type { DashboardSpec, Widget } from './dashboard'
import { blankLayout } from './analysis'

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
  it('启停和连接测试显式保留已加密的密钥', async () => {
    const draft = {
      name: '本地模型',
      url: 'https://example.com/v1',
      provider: 'Custom' as const,
      model: 'model',
      timeout: 25,
      enabled: false,
    }
    fetchMock.mockResolvedValueOnce(json({})).mockResolvedValueOnce(json({}))
    await api.models.save(3, 'm', draft)
    await api.models.test('m', draft)
    for (const [, init] of fetchMock.mock.calls) {
      expect(JSON.parse(String(init?.body))).toEqual({ ...draft, clearKey: false })
    }
  })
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

  it('logs in with username and password and updates password', async () => {
    fetchMock.mockResolvedValueOnce(
      json({
        token: 'jwt-1',
        userId: 'admin',
        displayName: '系统管理员',
        email: 'admin@example.com',
        roles: ['admin'],
        clearance: 3,
      }),
    )
    const res = await api.login('admin', 'Admin@123456')
    expect(res.userId).toBe('admin')
    expect(auth.token()).toBe('jwt-1')
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/auth/login')

    fetchMock.mockResolvedValueOnce(json({ token: 'jwt-2', userId: 'admin' }))
    await api.changePassword('Admin@123456', 'NewPass@2026')
    expect(fetchMock.mock.calls[1]?.[0]).toBe('/api/v1/auth/password')
    expect(auth.token()).toBe('jwt-2')
    auth.clear()
  })

  it('signs in without the token that is still around', async () => {
    auth.set('stale')
    fetchMock
      .mockResolvedValueOnce(json({ password: true, sso: '企业账号' }))
      .mockResolvedValueOnce(json({ authorizationUrl: 'u', state: 's', transaction: 't' }))
      .mockResolvedValueOnce(json({ token: 'sso-1' }))
    expect((await api.signInOptions()).sso).toBe('企业账号')
    await api.sso.start('http://localhost/')
    await api.sso.finish('c', 's', 't')
    for (const [, init] of fetchMock.mock.calls) {
      expect(new Headers(init?.headers).has('Authorization')).toBe(false)
    }
    expect(auth.token()).toBe('sso-1')
    auth.clear()
  })

  it('ends a session the server no longer accepts, but not a newer one', async () => {
    const ended = vi.fn()
    const stop = auth.whenEnded(ended)
    auth.set('old')
    fetchMock.mockResolvedValueOnce(json({}, 401))
    await api.catalog().catch(() => undefined)
    expect(ended).toHaveBeenCalledTimes(1)
    expect(auth.token()).toBeNull()

    auth.set('old')
    fetchMock.mockImplementationOnce(() => {
      auth.set('new')
      return Promise.resolve(json({}, 401))
    })
    await api.catalog().catch(() => undefined)
    expect(auth.token()).toBe('new')

    // A wrong password on the sign-in page is not the end of a session.
    fetchMock.mockResolvedValueOnce(json({ code: 'UNAUTHORIZED', message: '账号或密码错误' }, 401))
    await expect(api.login('admin', 'x')).rejects.toThrow('账号或密码错误')
    expect(ended).toHaveBeenCalledTimes(1)
    stop()
    auth.clear()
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
    await api.updateSession('s 1', { pinned: true })
    await api.deleteSession('s1')
    await api.confirmPlan('p1', { addDimensions: [], removeNodes: [] })
    await api.cardAction('c1', 'confirm')
    await api.cards()
    await api.demoUsers()
    expect(fetchMock.mock.calls.map((c) => c[0])).toEqual([
      '/api/v1/sessions/s1/messages',
      '/api/v1/sessions/s%201',
      '/api/v1/sessions/s1',
      '/api/v1/plans/p1/confirm',
      '/api/v1/evolution/cards/c1/confirm',
      '/api/v1/evolution/cards',
      '/api/v1/dev/users',
    ])
  })

  it('对象确认只提交卡片、动作和当前范围，不重提问句或计划', async () => {
    fetchMock.mockResolvedValueOnce(json({ accepted: true, operationId: 'op' }))
    const result = await api.business.act('s 1', 12, { action: 'confirm' }, ['sales'])
    expect(result.operationId).toBe('op')
    const [url, request] = fetchMock.mock.calls[0] ?? []
    expect(url).toBe('/api/v1/sessions/s%201/business-actions')
    expect(request?.method).toBe('POST')
    expect(JSON.parse(request?.body as string)).toEqual({
      cardSeq: 12,
      action: 'confirm',
      datasets: ['sales'],
    })
  })

  it('停止、读取可选维度、按原方案或调整后的维度重新分析', async () => {
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))
    fetchMock.mockImplementation(async () => json({}))
    await api.stopPlan('p1')
    await api.planOptions('p1')
    await api.reanalyze('p1')
    await api.reanalyze('p1', ['channel'])
    expect(fetchMock.mock.calls.map((c) => c[0])).toEqual([
      '/api/v1/plans/p1/stop',
      '/api/v1/plans/p1/options',
      '/api/v1/plans/p1/reanalyze',
      '/api/v1/plans/p1/reanalyze',
    ])
    expect(fetchMock.mock.calls[2]?.[1]?.body).toBe('{}')
    expect(fetchMock.mock.calls[3]?.[1]?.body).toBe(JSON.stringify({ dimensions: ['channel'] }))
  })

  it('reaches the saved question and feedback endpoints', async () => {
    fetchMock.mockImplementation(async () => json({}))
    const choice = { kind: 'append', text: '那华南呢', value: '订单数', label: '订单数' }
    await api.send('s1', '那华南呢', { fresh: true, choice })
    await api.questions.saved()
    await api.questions.save({ question: '本月订单数' })
    await api.questions.save({ sessionId: 's1', seq: 4 })
    await api.questions.remove('sq 1')
    await api.questions.rate('s1', 4, { rating: 'down', reason: 'time' })
    await api.questions.feedback('down')
    await api.questions.feedback()
    expect(fetchMock.mock.calls.map((c) => [c[0], c[1]?.method ?? 'GET'])).toEqual([
      ['/api/v1/sessions/s1/messages', 'POST'],
      ['/api/v1/questions/saved', 'GET'],
      ['/api/v1/questions/saved', 'POST'],
      ['/api/v1/questions/saved', 'POST'],
      ['/api/v1/questions/saved/sq%201', 'DELETE'],
      ['/api/v1/sessions/s1/answers/4/feedback', 'PUT'],
      ['/api/v1/questions/feedback?rating=down&days=30', 'GET'],
      ['/api/v1/questions/feedback?days=30', 'GET'],
    ])
    expect(JSON.parse(fetchMock.mock.calls[0]?.[1]?.body as string)).toEqual({
      text: '那华南呢',
      businessCardsVersion: 1,
      fresh: true,
      choice,
    })
  })

  it('reaches the verified question endpoints', async () => {
    fetchMock.mockImplementation(async () => json({}))
    const on = { sessionId: 's 1', seq: 4 }
    await api.questions.verified()
    await api.questions.previewVerified(on, '上周各省份的GMV')
    await api.questions.publishVerified(on, {
      question: '上周各省份的GMV',
      query: '{}',
      modelVersion: 7,
      wordings: ['original'],
    })
    await api.questions.reviewVerified('vq 1')
    await api.questions.confirmVerified('vq 1', 8)
    await api.questions.disableVerified('vq 1')
    expect(fetchMock.mock.calls.map((c) => [c[0], c[1]?.method ?? 'GET'])).toEqual([
      ['/api/v1/questions/verified', 'GET'],
      ['/api/v1/questions/feedback/s%201/4/verified/preview', 'POST'],
      ['/api/v1/questions/feedback/s%201/4/verified', 'POST'],
      ['/api/v1/questions/verified/vq%201/review', 'POST'],
      ['/api/v1/questions/verified/vq%201/confirm', 'POST'],
      ['/api/v1/questions/verified/vq%201/disable', 'POST'],
    ])
    expect(JSON.parse(fetchMock.mock.calls[4]?.[1]?.body as string)).toEqual({ modelVersion: 8 })
  })

  it('reaches the monitor and inbox endpoints', async () => {
    fetchMock.mockImplementation(async () => json({}))
    const alert = {
      type: 'alert' as const,
      metric: 'gmv',
      grain: 'week' as const,
      condition: { kind: 'threshold' as const, op: '<' as const, value: 1 },
      time: '09:00',
      recipients: ['a'],
      channels: ['inbox' as const],
    }
    const sub = {
      type: 'subscription' as const,
      dashboard: 'd',
      cadence: { every: 'day' as const, time: '09:00' },
      recipients: ['a'],
      channels: ['inbox' as const],
    }
    await api.monitor.capabilities()
    await api.monitor.recipients()
    await api.monitor.list('ALERT')
    await api.monitor.get('al1')
    await api.monitor.create('告警', alert)
    await api.monitor.create('订阅', sub)
    await api.monitor.update('al1', 3, '告警', alert)
    await api.monitor.setEnabled('al1', false)
    await api.monitor.run('al1')
    await api.monitor.runs('al1')
    await api.monitor.tryAlert(alert)
    await api.inbox.list('ALERT')
    await api.inbox.list(undefined, true)
    await api.inbox.list('SYSTEM', true)
    await api.inbox.unread()
    await api.inbox.read('m1')
    await api.inbox.readAll()
    fetchMock.mockImplementation(async () => new Response(null, { status: 204 }))
    await api.monitor.remove('al1')
    const calls = fetchMock.mock.calls.map((c) => `${c[1]?.method ?? 'GET'} ${String(c[0])}`)
    expect(calls).toEqual([
      'GET /api/v1/monitor/capabilities',
      'GET /api/v1/monitor/recipients',
      'GET /api/v1/monitor/items?kind=ALERT',
      'GET /api/v1/monitor/items/al1',
      'POST /api/v1/monitor/alerts',
      'POST /api/v1/monitor/subscriptions',
      'PUT /api/v1/monitor/items/al1?version=3',
      'PUT /api/v1/monitor/items/al1/enabled',
      'POST /api/v1/monitor/items/al1/run',
      'GET /api/v1/monitor/items/al1/runs',
      'POST /api/v1/monitor/alerts/try',
      'GET /api/v1/inbox?kind=ALERT',
      'GET /api/v1/inbox?unreadOnly=true',
      'GET /api/v1/inbox?kind=SYSTEM&unreadOnly=true',
      'GET /api/v1/inbox/unread',
      'POST /api/v1/inbox/m1/read',
      'POST /api/v1/inbox/read-all',
      'DELETE /api/v1/monitor/items/al1',
    ])
    expect(JSON.parse(String(fetchMock.mock.calls[4]?.[1]?.body))).toEqual({
      name: '告警',
      spec: alert,
    })
  })

  it('reaches the permission endpoints', async () => {
    fetchMock.mockImplementation(async () => json({}))
    const policy = {
      rowsEnabled: true,
      unmatched: 'NONE' as const,
      exempt: { everyone: false, users: [], groups: [] },
      rules: [],
      columns: [],
    }
    const group = { name: 'g', description: '', members: [], attrs: {}, clearance: null }
    await api.permissions.capabilities()
    await api.permissions.datasets()
    await api.permissions.dataset('ds trade')
    await api.permissions.saveDataset('ds_trade', 2, policy)
    await api.permissions.groups()
    await api.permissions.createGroup(group)
    await api.permissions.updateGroup('g1', 3, group)
    await api.permissions.removeGroup('g1')
    await api.permissions.users()
    await api.permissions.saveGrant('bob', { area: ['华北'] }, 2)
    await api.permissions.explain('bob', 'ds_trade')
    await api.permissions.previewQuery({ user: 'bob', dataset: 'ds_trade', metric: 'gmv' })
    await api.permissions.previewRows({ user: 'bob', dataset: 'ds_trade' })
    const calls = fetchMock.mock.calls.map((c) => `${c[1]?.method ?? 'GET'} ${String(c[0])}`)
    expect(calls).toEqual([
      'GET /api/v1/permissions/capabilities',
      'GET /api/v1/permissions/datasets',
      'GET /api/v1/permissions/datasets/ds%20trade',
      'PUT /api/v1/permissions/datasets/ds_trade?version=2',
      'GET /api/v1/permissions/groups',
      'POST /api/v1/permissions/groups',
      'PUT /api/v1/permissions/groups/g1?version=3',
      'DELETE /api/v1/permissions/groups/g1',
      'GET /api/v1/permissions/users',
      'PUT /api/v1/permissions/users/bob/grant',
      'GET /api/v1/permissions/explain?user=bob&dataset=ds_trade',
      'POST /api/v1/permissions/preview/query',
      'POST /api/v1/permissions/preview/rows',
    ])
    expect(JSON.parse(String(fetchMock.mock.calls[9]?.[1]?.body))).toEqual({
      attrs: { area: ['华北'] },
      clearance: 2,
    })
  })

  it('reaches the freshness and sync schedule endpoints', async () => {
    fetchMock.mockImplementation(async () => json({}))
    await api.freshness.list()
    await api.freshness.get('ds trade')
    await api.freshness.check('ds_trade')
    await api.freshness.updated('ds_trade')
    await api.dataSources.syncSchedule('sales')
    await api.dataSources.saveSyncSchedule('sales', {
      enabled: true,
      time: '03:00',
      frequency: 'WEEKLY',
      everyHours: 6,
      weekday: 5,
    })
    const calls = fetchMock.mock.calls.map((c) => `${c[1]?.method ?? 'GET'} ${String(c[0])}`)
    expect(calls).toEqual([
      'GET /api/v1/freshness/datasets',
      'GET /api/v1/freshness/datasets/ds%20trade',
      'POST /api/v1/freshness/datasets/ds_trade/check',
      'POST /api/v1/freshness/datasets/ds_trade/updated',
      'GET /api/v1/datasources/sales/sync-schedule',
      'PUT /api/v1/datasources/sales/sync-schedule',
    ])
    expect(JSON.parse(String(fetchMock.mock.calls[5]?.[1]?.body))).toEqual({
      enabled: true,
      time: '03:00',
      frequency: 'WEEKLY',
      everyHours: 6,
      weekday: 5,
    })
  })
})

describe('followSession', () => {
  it('触发限流时按 Retry-After 等待，并从最后收到的事件继续', async () => {
    vi.useFakeTimers()
    fetchMock
      .mockResolvedValueOnce(sse([{ seq: 1, type: 'user_message' }]))
      .mockResolvedValueOnce(new Response('', { status: 429, headers: { 'Retry-After': '9' } }))
      .mockResolvedValueOnce(
        sse([
          { seq: 1, type: 'user_message' },
          { seq: 2, type: 'answer' },
        ]),
      )
    const seen: number[] = []
    const limited = vi.fn()
    const sub = followSession('s1', (e) => seen.push(e.seq), undefined, limited)
    await vi.advanceTimersByTimeAsync(9999)
    expect(fetchMock).toHaveBeenCalledTimes(2)
    expect(limited).toHaveBeenCalledWith(true)
    await vi.advanceTimersByTimeAsync(1)
    expect(new Headers(fetchMock.mock.calls[2]?.[1]?.headers).get('Last-Event-ID')).toBe('1')
    expect(seen).toEqual([1, 2])
    expect(limited.mock.calls).toEqual([[true], [false]])
    sub.close()
  })

  it('缺少有效重试时间时逐步退避，离开会话取消等待', async () => {
    vi.useFakeTimers()
    fetchMock.mockImplementation(
      async () => new Response('', { status: 429, headers: { 'Retry-After': 'invalid' } }),
    )
    const sub = followSession('s1', () => {})
    await vi.advanceTimersByTimeAsync(5999)
    expect(fetchMock).toHaveBeenCalledTimes(2)
    await vi.advanceTimersByTimeAsync(1)
    expect(fetchMock).toHaveBeenCalledTimes(3)
    sub.close()
    expect(vi.getTimerCount()).toBe(0)
    await vi.advanceTimersByTimeAsync(60000)
    expect(fetchMock).toHaveBeenCalledTimes(3)
  })

  it('拒绝提问后保留重试信息，不自动重发写请求', async () => {
    vi.useFakeTimers()
    fetchMock.mockResolvedValueOnce(
      json(
        {
          code: 'RATE_LIMITED',
          message: '提问过于频繁，请 6 秒后再试',
          details: { retryAfterSeconds: 6, requestGroup: 'QUESTION' },
        },
        429,
      ),
    )
    await expect(api.send('s1', 'GMV')).rejects.toMatchObject({
      status: 429,
      details: { retryAfterSeconds: 6, requestGroup: 'QUESTION' },
    })
    await vi.advanceTimersByTimeAsync(60000)
    expect(fetchMock).toHaveBeenCalledTimes(1)
  })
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

  it('先补齐跳号的事件，再向页面交付结束事件', async () => {
    vi.useFakeTimers()
    fetchMock
      .mockResolvedValueOnce(
        sse([
          { seq: 1, type: 'user_message' },
          { seq: 3, type: 'turn_done' },
        ]),
      )
      .mockResolvedValueOnce(
        sse([
          { seq: 2, type: 'answer' },
          { seq: 3, type: 'turn_done' },
        ]),
      )
    const seen: number[] = []
    const reconnect = vi.fn()
    const sub = followSession('s1', (e) => seen.push(e.seq), reconnect)
    await vi.advanceTimersByTimeAsync(500)
    expect(seen).toEqual([1])
    expect(reconnect).toHaveBeenCalledTimes(1)
    await vi.advanceTimersByTimeAsync(1000)
    expect(new Headers(fetchMock.mock.calls[1]?.[1]?.headers).get('Last-Event-ID')).toBe('1')
    expect(seen).toEqual([1, 2, 3])
    sub.close()
  })
  it('关闭旧会话后忽略已在途的回复', async () => {
    vi.useFakeTimers()
    fetchMock.mockResolvedValueOnce(sse([{ seq: 1, type: 'user_message' }]))
    const onEvent = vi.fn()
    const sub = followSession('s1', onEvent)
    sub.close()
    await vi.advanceTimersByTimeAsync(1)
    expect(onEvent).not.toHaveBeenCalled()
  })

  it('stops on authorization failures', async () => {
    fetchMock.mockResolvedValueOnce(new Response('', { status: 403 }))
    const sub = followSession('s1', () => {})
    await new Promise((r) => setTimeout(r, 10))
    expect(fetchMock).toHaveBeenCalledTimes(1)
    sub.close()
  })
})

describe('data source api', () => {
  it('builds query strings and handles empty responses', async () => {
    fetchMock.mockResolvedValueOnce(json([]))
    await api.dataSources.list({ q: 'sales', type: 'MYSQL', status: '' })
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/datasources?q=sales&type=MYSQL')

    fetchMock.mockResolvedValueOnce(json([]))
    await api.dataSources.list()
    expect(fetchMock.mock.calls[1]?.[0]).toBe('/api/v1/datasources')

    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))
    await expect(api.dataSources.remove('a b')).resolves.toBeUndefined()
    expect(fetchMock.mock.calls[2]?.[0]).toBe('/api/v1/datasources/a%20b')
    expect(fetchMock.mock.calls[2]?.[1]?.method).toBe('DELETE')

    fetchMock.mockResolvedValueOnce(json({ ok: true }))
    await api.dataSources.testDraft({ name: 'n', type: 'H2', settings: { params: {} } }, 'sales')
    expect(fetchMock.mock.calls[3]?.[0]).toBe('/api/v1/datasources/test?key=sales')

    fetchMock.mockResolvedValueOnce(json({ columns: [], rows: [], masked: [] }))
    await api.dataSources.preview('sales', 'public', 'orders')
    expect(fetchMock.mock.calls[4]?.[0]).toBe(
      '/api/v1/datasources/sales/preview?schema=public&name=orders',
    )
  })

  it('calls every data source endpoint with the right method', async () => {
    const calls: [() => Promise<unknown>, string, string][] = [
      [() => api.dataSources.types(), '/api/v1/datasources/types', 'GET'],
      [() => api.dataSources.get('s'), '/api/v1/datasources/s', 'GET'],
      [
        () => api.dataSources.create({ name: 'n', type: 'H2', settings: { params: {} } }),
        '/api/v1/datasources',
        'POST',
      ],
      [
        () => api.dataSources.update('s', 3, { name: 'n', type: 'H2', settings: { params: {} } }),
        '/api/v1/datasources/s?version=3',
        'PUT',
      ],
      [() => api.dataSources.test('s'), '/api/v1/datasources/s/test', 'POST'],
      [() => api.dataSources.sync('s'), '/api/v1/datasources/s/sync', 'POST'],
      [() => api.dataSources.syncRun('s'), '/api/v1/datasources/s/sync', 'GET'],
      [() => api.dataSources.file('s'), '/api/v1/datasources/s/file', 'GET'],
      [
        () => api.dataSources.restoreFile('s', 4, 2),
        '/api/v1/datasources/s/file/restore?version=4&revision=2',
        'POST',
      ],
      [
        () => api.dataSources.sheets(new File(['x'], 'a.xlsx')),
        '/api/v1/datasources/upload/sheets',
        'POST',
      ],
      [() => api.dataSources.tables('s', 'ord'), '/api/v1/datasources/s/tables?q=ord', 'GET'],
      [
        () => api.dataSources.table('s', 'public', 't'),
        '/api/v1/datasources/s/table?schema=public&name=t',
        'GET',
      ],
      [() => api.dataSources.usage('s'), '/api/v1/datasources/s/usage', 'GET'],
      [() => api.dataSources.activity('s'), '/api/v1/datasources/s/activity', 'GET'],
    ]
    for (const [i, [fn, url, method]] of calls.entries()) {
      fetchMock.mockResolvedValueOnce(json({}))
      await fn()
      expect(fetchMock.mock.calls[i]?.[0]).toBe(url)
      expect(fetchMock.mock.calls[i]?.[1]?.method ?? 'GET').toBe(method)
    }
  })

  it('keeps error details such as the invalid field', async () => {
    fetchMock.mockResolvedValueOnce(
      json(
        { code: 'INVALID_REQUEST', message: '主机地址格式不正确', details: { field: 'host' } },
        400,
      ),
    )
    const err = await api.dataSources
      .create({ name: 'n', type: 'MYSQL', settings: { params: {} } })
      .catch((e: unknown) => e)
    expect(err).toBeInstanceOf(ApiError)
    expect((err as ApiError).details).toEqual({ field: 'host' })
  })
})

describe('dataset api', () => {
  it('calls every dataset endpoint with the right method and body', async () => {
    const d = { key: 'traffic' } as unknown as DatasetSpec
    const calc = { key: 'net' } as unknown as FieldSpec
    const join = { alias: 'r' } as unknown as JoinSpec
    const calls: [() => Promise<unknown>, string, string, unknown][] = [
      [() => api.datasets.list(), '/api/v1/datasets', 'GET', undefined],
      [() => api.datasets.options(), '/api/v1/datasets/options', 'GET', undefined],
      [
        () => api.datasets.checkSql('w', 'SELECT 1 AS a'),
        '/api/v1/datasets/sql/check',
        'POST',
        { dataSource: 'w', sql: 'SELECT 1 AS a' },
      ],
      [
        () =>
          api.datasets.create({
            key: 'traffic',
            name: '流量',
            description: '',
            domain: 'trade',
            dataSource: 'warehouse',
            table: 'fct_traffic_di',
          }),
        '/api/v1/datasets',
        'POST',
        undefined,
      ],
      [() => api.datasets.get('a b'), '/api/v1/datasets/a%20b', 'GET', undefined],
      [() => api.datasets.save('t', 2, d), '/api/v1/datasets/t?version=2', 'PUT', d],
      [
        () => api.datasets.suggestJoin('t', d, 'dim_region'),
        '/api/v1/datasets/t/joins/suggest?table=dim_region',
        'POST',
        d,
      ],
      [
        () => api.datasets.checkJoin('t', d, join),
        '/api/v1/datasets/t/joins/check',
        'POST',
        { draft: d, join },
      ],
      [
        () => api.datasets.collectValues('t', d, 'channel'),
        '/api/v1/datasets/t/fields/channel/values',
        'POST',
        d,
      ],
      [
        () => api.datasets.checkCalc('t', d, calc),
        '/api/v1/datasets/t/calc/check',
        'POST',
        { draft: d, field: calc },
      ],
      [
        () => api.datasets.previewGroups('t', d, calc),
        '/api/v1/datasets/t/calc/groups',
        'POST',
        { draft: d, field: calc },
      ],
      [() => api.datasets.preview('t', d), '/api/v1/datasets/t/preview', 'POST', d],
      [() => api.datasets.trial('t', d, 'pv'), '/api/v1/datasets/t/metrics/pv/trial', 'POST', d],
      [() => api.datasets.validate('t'), '/api/v1/datasets/t/validate', 'POST', undefined],
      [
        () => api.datasets.publish('t', 3),
        '/api/v1/datasets/t/publish?version=3',
        'POST',
        undefined,
      ],
      [() => api.datasets.activity('t'), '/api/v1/datasets/t/activity', 'GET', undefined],
    ]
    for (const [i, [fn, url, method, body]] of calls.entries()) {
      fetchMock.mockResolvedValueOnce(json({}))
      await fn()
      expect(fetchMock.mock.calls[i]?.[0]).toBe(url)
      expect(fetchMock.mock.calls[i]?.[1]?.method ?? 'GET').toBe(method)
      if (body !== undefined)
        expect(JSON.parse(String(fetchMock.mock.calls[i]?.[1]?.body))).toEqual(body)
    }
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))
    await expect(api.datasets.remove('t')).resolves.toBeUndefined()
  })
})

describe('dashboard api', () => {
  it('calls every dashboard endpoint with the right method and body', async () => {
    const spec = { title: '周报' } as unknown as DashboardSpec
    const widget = { id: 'new', kind: 'kpi' } as unknown as Widget
    const calls: [() => Promise<unknown>, string, string, unknown][] = [
      [() => api.dashboards.list(), '/api/v1/dashboards', 'GET', undefined],
      [() => api.dashboards.capabilities(), '/api/v1/dashboards/capabilities', 'GET', undefined],
      [
        () => api.dashboards.create('周报'),
        '/api/v1/dashboards',
        'POST',
        { title: '周报', description: '' },
      ],
      [() => api.dashboards.get('db 1'), '/api/v1/dashboards/db%201', 'GET', undefined],
      [() => api.dashboards.save('d', 2, spec), '/api/v1/dashboards/d?version=2', 'PUT', spec],
      [
        () => api.dashboards.publish('d', 3),
        '/api/v1/dashboards/d/publish?version=3',
        'POST',
        undefined,
      ],
      [
        () => api.dashboards.setVisibility('d', 'TENANT'),
        '/api/v1/dashboards/d/visibility',
        'PUT',
        { visibility: 'TENANT' },
      ],
      [() => api.dashboards.addWidget('d', widget), '/api/v1/dashboards/d/widgets', 'POST', widget],
      [
        () => api.dashboards.data('d', 'w1', { refresh: true }),
        '/api/v1/dashboards/d/widgets/w1/data',
        'POST',
        { refresh: true },
      ],
      [() => api.dashboards.versions('d'), '/api/v1/dashboards/d/versions', 'GET', undefined],
      [() => api.dashboards.version('d', 2), '/api/v1/dashboards/d/versions/2', 'GET', undefined],
      [
        () => api.dashboards.versionData('d', 2, 'w 1', { linkage: {} }),
        '/api/v1/dashboards/d/versions/2/widgets/w%201/data',
        'POST',
        { linkage: {} },
      ],
      [
        () => api.dashboards.restore('d', 2, 7),
        '/api/v1/dashboards/d/versions/2/restore?version=7',
        'POST',
        undefined,
      ],
      [
        () => api.dashboards.filterValues('d', 'area'),
        '/api/v1/dashboards/d/filters/area/values',
        'GET',
        undefined,
      ],
      [() => api.dashboards.preview(widget), '/api/v1/dashboards/widgets/preview', 'POST', widget],
      [
        () => api.dashboards.fromQuestion('上周GMV'),
        '/api/v1/dashboards/widgets/from-question',
        'POST',
        { question: '上周GMV' },
      ],
    ]
    for (const [i, [fn, url, method, body]] of calls.entries()) {
      fetchMock.mockResolvedValueOnce(json({}))
      await fn()
      expect(fetchMock.mock.calls[i]?.[0]).toBe(url)
      expect(fetchMock.mock.calls[i]?.[1]?.method ?? 'GET').toBe(method)
      if (body !== undefined)
        expect(JSON.parse(String(fetchMock.mock.calls[i]?.[1]?.body))).toEqual(body)
    }
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))
    await expect(api.dashboards.remove('d')).resolves.toBeUndefined()
  })

  it('exports a dashboard as a workbook', async () => {
    auth.set('tok')
    fetchMock.mockResolvedValueOnce(
      new Response('PK', {
        status: 200,
        headers: { 'Content-Disposition': "attachment; filename*=UTF-8''%E5%91%A8%E6%8A%A5.xlsx" },
      }),
    )
    const file = await api.dashboards.exportXlsx('db 1', { dimensions: {} })
    expect(file.fileName).toBe('周报.xlsx')
    expect(file.blob.size).toBe(2)
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/dashboards/db%201/export')
    expect(fetchMock.mock.calls[0]?.[1]?.method).toBe('POST')
    expect(new Headers(fetchMock.mock.calls[0]?.[1]?.headers).get('Authorization')).toBe(
      'Bearer tok',
    )
    fetchMock.mockResolvedValueOnce(json({ code: 'NOT_FOUND', message: '看板不存在' }, 404))
    await expect(api.dashboards.exportXlsx('x', {})).rejects.toMatchObject({
      code: 'NOT_FOUND',
      message: '看板不存在',
    })
    auth.clear()
    fetchMock.mockResolvedValueOnce(new Response('oops', { status: 500 }))
    await expect(api.dashboards.exportXlsx('x', {})).rejects.toMatchObject({
      code: 'HTTP_500',
      message: '导出失败',
    })
  })

  it('downloads result CSV with the token', async () => {
    auth.set('tok')
    fetchMock.mockResolvedValueOnce(new Response('a,b\n1,2', { status: 200 }))
    const blob = await api.resultCsv('r 1')
    expect(blob.size).toBe(7)
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/results/r%201/csv')
    expect(new Headers(fetchMock.mock.calls[0]?.[1]?.headers).get('Authorization')).toBe(
      'Bearer tok',
    )
    fetchMock.mockResolvedValueOnce(new Response('', { status: 404 }))
    await expect(api.resultCsv('x')).rejects.toBeInstanceOf(ApiError)
  })

  it('reaches the metric management endpoints', async () => {
    fetchMock.mockImplementation(async () => json({}))
    const def = { filters: [], timeField: 'dt', additivity: 'ADDITIVE' as const }
    const comp = {
      key: 'aov',
      name: '客单价',
      synonyms: [],
      description: '',
      unit: '',
      format: 'number',
      polarity: 'HIGHER_BETTER' as const,
      expression: 'gmv / order_cnt',
      reason: 'r',
    }
    await api.metrics.list()
    await api.metrics.reviews()
    await api.metrics.get('gmv')
    await api.metrics.trend('gmv')
    await api.metrics.createChange('gmv', def, 'r')
    await api.metrics.saveChange('gmv', 3, def, 'r')
    await api.metrics.removeChange('gmv', 3)
    await api.metrics.replay('gmv', 3, 'area')
    await api.metrics.submit('gmv', 3)
    await api.metrics.withdraw('gmv', 3)
    await api.metrics.approve('gmv', 3)
    await api.metrics.reject('gmv', 3, 'no')
    await api.metrics.rollback('gmv', 'back')
    await api.metrics.createComposite(comp)
    await api.metrics.previewComposite(comp, 'area')
    const calls = fetchMock.mock.calls.map((c) => `${c[1]?.method ?? 'GET'} ${String(c[0])}`)
    expect(calls).toEqual([
      'GET /api/v1/metrics',
      'GET /api/v1/metrics/reviews',
      'GET /api/v1/metrics/gmv',
      'GET /api/v1/metrics/gmv/trend',
      'POST /api/v1/metrics/gmv/changes',
      'PUT /api/v1/metrics/gmv/changes/3',
      'DELETE /api/v1/metrics/gmv/changes/3',
      'POST /api/v1/metrics/gmv/changes/3/replay',
      'POST /api/v1/metrics/gmv/changes/3/submit',
      'POST /api/v1/metrics/gmv/changes/3/withdraw',
      'POST /api/v1/metrics/gmv/changes/3/approve',
      'POST /api/v1/metrics/gmv/changes/3/reject',
      'POST /api/v1/metrics/gmv/rollback',
      'POST /api/v1/metrics/composites',
      'POST /api/v1/metrics/composites/preview',
    ])
    const body = (i: number) => JSON.parse(String(fetchMock.mock.calls[i]?.[1]?.body)) as unknown
    expect(body(7)).toEqual({ dimension: 'area' })
    expect(body(8)).toEqual({ dimension: null })
    expect(fetchMock.mock.calls[9]?.[1]?.body).toBeUndefined()
    expect(body(10)).toEqual({ comment: null })
    expect(body(11)).toEqual({ comment: 'no' })
    expect(body(14)).toEqual({ metric: comp, dimension: 'area' })
  })
})

describe('analysis api', () => {
  const layout = blankLayout()

  it('calls every analysis endpoint with the right method and body', async () => {
    const save = { title: '周报', description: '', layout, shared: false }
    const query = { version: 'semq/v1', metrics: [{ metric: 'gmv' }], dimensions: [] }
    const calls: [() => Promise<unknown>, string, string, unknown][] = [
      [() => api.analysis.fields(), '/api/v1/analysis/fields', 'GET', undefined],
      [() => api.analysis.run(layout), '/api/v1/analysis/run', 'POST', layout],
      [() => api.analysis.fromQuery(query), '/api/v1/analysis/from-query', 'POST', query],
      [
        () => api.analysis.values('area 1'),
        '/api/v1/analysis/dimensions/area%201/values',
        'GET',
        undefined,
      ],
      [() => api.analysis.list('shared'), '/api/v1/analyses?scope=shared', 'GET', undefined],
      [() => api.analysis.get('a 1'), '/api/v1/analyses/a%201', 'GET', undefined],
      [() => api.analysis.create(save), '/api/v1/analyses', 'POST', save],
      [() => api.analysis.update('a', save), '/api/v1/analyses/a', 'PUT', save],
      [() => api.analysis.share('a', true), '/api/v1/analyses/a/sharing', 'PUT', { shared: true }],
    ]
    for (const [i, [fn, url, method, body]] of calls.entries()) {
      fetchMock.mockResolvedValueOnce(json({}))
      await fn()
      expect(fetchMock.mock.calls[i]?.[0]).toBe(url)
      expect(fetchMock.mock.calls[i]?.[1]?.method ?? 'GET').toBe(method)
      if (body !== undefined)
        expect(JSON.parse(String(fetchMock.mock.calls[i]?.[1]?.body))).toEqual(body)
    }
    fetchMock.mockResolvedValueOnce(new Response(null, { status: 204 }))
    await expect(api.analysis.remove('a')).resolves.toBeUndefined()
  })

  it('exports the result as a file', async () => {
    auth.set('tok')
    fetchMock.mockResolvedValueOnce(
      new Response('PK', {
        status: 200,
        headers: { 'Content-Disposition': "attachment; filename*=UTF-8''%E5%88%86%E6%9E%90.xlsx" },
      }),
    )
    const file = await api.analysis.export(layout, 'xlsx', '分析')
    expect(file.fileName).toBe('分析.xlsx')
    expect(fetchMock.mock.calls[0]?.[0]).toBe(
      '/api/v1/analysis/export?format=xlsx&title=%E5%88%86%E6%9E%90',
    )
    expect(new Headers(fetchMock.mock.calls[0]?.[1]?.headers).get('Authorization')).toBe(
      'Bearer tok',
    )
    fetchMock.mockResolvedValueOnce(
      json({ code: 'BAD_LAYOUT', message: '请至少选择一个指标' }, 400),
    )
    await expect(api.analysis.export(layout, 'csv', 'x')).rejects.toMatchObject({
      code: 'BAD_LAYOUT',
      message: '请至少选择一个指标',
    })
    auth.clear()
    fetchMock.mockResolvedValueOnce(new Response('oops', { status: 500 }))
    await expect(api.analysis.export(layout, 'csv', 'x')).rejects.toMatchObject({
      code: 'HTTP_500',
      message: '导出失败',
    })
    fetchMock.mockResolvedValueOnce(new Response('a,b', { status: 200 }))
    expect((await api.analysis.export(layout, 'csv', '周报')).fileName).toBe('周报.csv')
  })
})
