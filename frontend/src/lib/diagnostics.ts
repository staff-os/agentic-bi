import { postReceipt } from './api'
import type { SessionEvent } from './types'

export const diagnosticUi = import.meta.env.VITE_BI_DIAGNOSTICS !== 'false'

export interface OperationSummary {
  operationId: string
  traceId?: string | null
  sampled?: boolean
  entry: string
  startedAt: string
  elapsedMs: number
  status: string
  outcome: string
  delivery: string
  reason: string
  stages: { stage: string; elapsedMs: number; done: boolean; failed?: boolean }[]
  mode?: 'live' | 'recovery'
  firstMs?: number
  renderMs?: number
  cache?: string
  fallback?: boolean
  late?: boolean
}

export interface Receipt {
  seq: number
  kind: 'received' | 'rendered' | 'failed'
  mode: 'live' | 'recovery'
  firstMs?: number
  renderMs?: number
}

export function validId(id: string): boolean {
  return /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id)
}

type Sample = {
  start?: number
  seq?: number
  received?: boolean
  first?: number
  rendered?: number
  failed?: boolean
  sentOn?: number
  receivedOn?: number
}

// 一个会话页面独占。仅当前页面实际发出的操作才可回执。SSE 可能比 POST 更早到达，
// 两边都按服务端编号匹配，不按问句、当前轮次或事件相邻性猜测归属。
export class DeliveryTracker {
  private samples = new Map<string, Sample>()
  private pending = 0
  private connection = 0

  observing(id: string) {
    return this.samples.has(id) || this.pending > 0
  }

  start() {
    if (import.meta.env.VITE_BI_RECEIPTS === 'false') return () => {}
    const start = performance.now(),
      sentOn = this.connection
    let finished = false
    this.pending++
    return (id?: string) => {
      if (finished) return
      finished = true
      this.pending--
      if (id && validId(id)) {
        const sample = this.samples.get(id) ?? {}
        sample.start = start
        sample.sentOn = sentOn
        this.samples.set(id, sample)
        this.flush(id, sample)
      }
      if (!this.pending) {
        for (const [key, sample] of this.samples)
          if (sample.start === undefined) this.samples.delete(key)
      }
    }
  }

  disconnected() {
    this.connection++
  }

  received(event: SessionEvent) {
    if (event.type !== 'turn_done' || !event.operationId) return
    const sample = this.sample(event.operationId)
    if (!sample || sample.seq) return
    sample.seq = event.seq
    sample.receivedOn = this.connection
    this.flush(event.operationId, sample)
  }

  paint(id: string, complete: boolean, meaningful = true) {
    const sample = this.sample(id)
    if (!sample) return
    const now = performance.now()
    if (meaningful) sample.first ??= now
    if (complete) sample.rendered ??= now
    this.flush(id, sample)
  }

  failed(id: string) {
    const sample = this.sample(id)
    if (!sample) return
    sample.failed = true
    this.flush(id, sample)
  }

  private sample(id: string) {
    if (!this.samples.has(id) && this.pending && validId(id)) this.samples.set(id, {})
    return this.samples.get(id)
  }

  private flush(id: string, sample: Sample) {
    const { start, seq, first, rendered, failed } = sample
    const recovery = sample.sentOn !== sample.receivedOn
    if (start === undefined || !seq) return
    const base: Pick<Receipt, 'seq' | 'mode'> = { seq, mode: recovery ? 'recovery' : 'live' }
    if (!sample.received) {
      sample.received = true
      void postReceipt(id, { ...base, kind: 'received' }).catch(() => {})
    }
    if (!failed && rendered === undefined) return
    this.samples.delete(id)
    const elapsed = (end?: number) =>
      end === undefined || end - start > 3600000 ? undefined : Math.max(0, Math.round(end - start))
    void postReceipt(
      id,
      failed
        ? { ...base, kind: 'failed' }
        : {
            ...base,
            kind: 'rendered',
            firstMs: elapsed(first),
            renderMs: elapsed(rendered),
          },
    ).catch(() => {})
  }
}
