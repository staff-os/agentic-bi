const TTL_MS = 30_000

interface Entry<T> {
  data: T
  at: number
}

const store = new Map<string, Entry<unknown>>()

export function getDiagnosticsCache<T>(key: string): T | undefined {
  const entry = store.get(key)
  if (!entry) return undefined
  if (Date.now() - entry.at > TTL_MS) {
    store.delete(key)
    return undefined
  }
  return entry.data as T
}

export function setDiagnosticsCache<T>(key: string, data: T): void {
  store.set(key, { data, at: Date.now() })
}

export function invalidateDiagnosticsCache(prefix?: string): void {
  if (!prefix) {
    store.clear()
    return
  }
  for (const key of store.keys()) {
    if (key.startsWith(prefix)) store.delete(key)
  }
}
