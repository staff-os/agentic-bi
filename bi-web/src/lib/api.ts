import { SseParser } from './sse'
import type {
  Catalog,
  DemoUser,
  PlanEdits,
  SessionEvent,
  SessionInfo,
  SettlementCard,
} from './types'

/** An API error with the platform's stable error code. */
export class ApiError extends Error {
  constructor(
    readonly status: number,
    readonly code: string,
    message: string,
  ) {
    super(message)
  }
}

const TOKEN_KEY = 'bi.token'

export const auth = {
  token: (): string | null => sessionStorage.getItem(TOKEN_KEY),
  set: (token: string) => sessionStorage.setItem(TOKEN_KEY, token),
  clear: () => sessionStorage.removeItem(TOKEN_KEY),
}

async function call<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers)
  const token = auth.token()
  if (token) headers.set('Authorization', `Bearer ${token}`)
  if (init.body && !headers.has('Content-Type')) headers.set('Content-Type', 'application/json')
  const res = await fetch(path, { ...init, headers })
  if (!res.ok) {
    const body = (await res.json().catch(() => ({}))) as { code?: string; message?: string }
    throw new ApiError(
      res.status,
      body.code ?? 'HTTP_' + res.status,
      body.message ?? res.statusText,
    )
  }
  return (await res.json()) as T
}

export const api = {
  demoUsers: () => call<Record<string, DemoUser>>('/api/v1/dev/users'),
  signIn: async (user: string) => {
    const r = await call<{ token: string }>(`/api/v1/dev/token/${encodeURIComponent(user)}`, {
      method: 'POST',
    })
    auth.set(r.token)
  },
  catalog: () => call<Catalog>('/api/v1/semantic/catalog'),
  sessions: () => call<SessionInfo[]>('/api/v1/sessions'),
  newSession: (title: string) =>
    call<SessionInfo>('/api/v1/sessions', { method: 'POST', body: JSON.stringify({ title }) }),
  send: (sessionId: string, text: string) =>
    call<{ accepted: boolean; settlementCards: number }>(`/api/v1/sessions/${sessionId}/messages`, {
      method: 'POST',
      body: JSON.stringify({ text }),
    }),
  confirmPlan: (planId: string, edits: PlanEdits) =>
    call<{ accepted: boolean }>(`/api/v1/plans/${planId}/confirm`, {
      method: 'POST',
      body: JSON.stringify(edits),
    }),
  cards: () => call<SettlementCard[]>('/api/v1/evolution/cards'),
  cardAction: (id: string, action: 'confirm' | 'activate' | 'reject' | 'rollback') =>
    call<SettlementCard>(`/api/v1/evolution/cards/${id}/${action}`, { method: 'POST' }),
}

/**
 * Follows a session's events. Reconnects after a dropped connection and resumes after the last
 * event received (Last-Event-ID), so no event is lost or shown twice.
 */
export function followSession(
  sessionId: string,
  onEvent: (e: SessionEvent) => void,
): { close: () => void } {
  let closed = false
  let lastSeq = 0
  let controller: AbortController | null = null

  const connect = async (): Promise<void> => {
    while (!closed) {
      controller = new AbortController()
      try {
        const headers: Record<string, string> = { Accept: 'text/event-stream' }
        const token = auth.token()
        if (token) headers.Authorization = `Bearer ${token}`
        if (lastSeq > 0) headers['Last-Event-ID'] = String(lastSeq)
        const res = await fetch(`/api/v1/sessions/${sessionId}/events`, {
          headers,
          signal: controller.signal,
        })
        if (!res.ok || !res.body) throw new ApiError(res.status, 'STREAM', 'stream failed')
        const reader = res.body.pipeThrough(new TextDecoderStream()).getReader()
        const parser = new SseParser()
        for (;;) {
          const { value, done } = await reader.read()
          if (done) break
          for (const m of parser.push(value)) {
            const event = JSON.parse(m.data) as SessionEvent
            if (event.seq > lastSeq) {
              lastSeq = event.seq
              onEvent(event)
            }
          }
        }
      } catch (e) {
        if (closed) return
        if (e instanceof ApiError && (e.status === 401 || e.status === 403)) return
      }
      if (!closed) await new Promise((r) => setTimeout(r, 1000))
    }
  }
  void connect()
  return {
    close: () => {
      closed = true
      controller?.abort()
    },
  }
}
