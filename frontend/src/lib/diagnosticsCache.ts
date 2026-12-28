const TTL_MS = 30_000

interface Entry<T> {
  data: T
  at: number
  epoch: number
}

let sessionScope = ''
let sessionEpoch = 0
const store = new Map<string, Entry<unknown>>()

function scopedKey(key: string): string {
  return `${sessionScope}::${key}`
}

/** 切换认证会话或租户身份时调用，立即清空旧会话缓存并推进代际以拦截在途旧响应。 */
export function setDiagnosticsCacheScope(scope: string | null): void {
  const next = scope ?? ''
  if (next === sessionScope && next !== '') return
  sessionScope = next
  sessionEpoch += 1
  store.clear()
}

export function diagnosticsCacheSession(): number {
  return sessionEpoch
}

export function getDiagnosticsCache<T>(key: string): T | undefined {
  const fullKey = scopedKey(key)
  const entry = store.get(fullKey)
  if (!entry) return undefined
  if (entry.epoch !== sessionEpoch || Date.now() - entry.at > TTL_MS) {
    store.delete(fullKey)
    return undefined
  }
  return entry.data as T
}

export function setDiagnosticsCache<T>(key: string, data: T, expectedEpoch?: number): void {
  if (expectedEpoch !== undefined && expectedEpoch !== sessionEpoch) return
  store.set(scopedKey(key), { data, at: Date.now(), epoch: sessionEpoch })
}

export function invalidateDiagnosticsCache(prefix?: string): void {
  if (!prefix) {
    store.clear()
    return
  }
  const scopedPrefix = scopedKey(prefix)
  for (const key of store.keys()) {
    if (key.startsWith(scopedPrefix)) store.delete(key)
  }
}
