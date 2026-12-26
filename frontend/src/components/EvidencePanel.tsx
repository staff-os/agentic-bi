import { useState } from 'react'
import { Button } from '@heroui/react'
import { ClipboardCheck } from 'lucide-react'
import { api } from '../lib/api'
import { formatTime } from '../lib/datasource'
import { describeChange, describeFilter, type Basis } from '../lib/evidence'
import { qualityText } from '../lib/quality'
import type { SessionEvent, QueryResult } from '../lib/types'
import { BiDialog } from './ui'
import { ResultTable } from './ResultTable'

export function EvidencePanel({ event }: { event: SessionEvent }) {
  const [open, setOpen] = useState(false)
  const [basis, setBasis] = useState<Basis | null>(null)
  const [fresh, setFresh] = useState<QueryResult | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const id = event.payload.evidenceId
  const original = event.payload.result as QueryResult | undefined
  if (event.payload.evidenceUnavailable)
    return <span className="text-xs text-muted">未保存核对依据</span>
  if (typeof id !== 'string') return null
  async function fetchBasis(key: string, run: boolean) {
    if (busy) return
    setOpen(true)
    setBusy(true)
    setError('')
    setFresh(null)
    if (!run) setBasis(null)
    try {
      if (run) {
        const response = await api.evidence.recheck(key)
        setBasis(response.basis)
        setFresh(response.result)
      } else setBasis(await api.evidence.inspect(key))
    } catch (e) {
      setBasis(null)
      setError(e instanceof Error ? e.message : '无法读取核对依据')
    } finally {
      setBusy(false)
    }
  }
  return (
    <>
      <button
        type="button"
        onClick={() => void fetchBasis(id, false)}
        disabled={busy}
        className="inline-flex w-fit cursor-pointer items-center gap-1 rounded-lg border border-border bg-surface px-2.5 py-1 text-xs font-medium text-muted hover:bg-surface-secondary hover:text-foreground"
      >
        <ClipboardCheck aria-hidden="true" size={14} />
        核对依据
      </button>
      {open && (
        <BiDialog
          title="核对依据"
          wide
          onClose={() => setOpen(false)}
          subtitle="原回答保持不变。重算读取的是当前数据，无法还原源库过去的状态。"
          footer={
            <>
              <Button size="sm" variant="outline" onPress={() => setOpen(false)}>
                关闭
              </Button>
              {basis?.canRecheck && (
                <Button size="sm" isDisabled={busy} onPress={() => void fetchBasis(id, true)}>
                  {busy ? '重算中…' : '按原日期重算'}
                </Button>
              )}
            </>
          }
        >
          {busy && <p role="status">正在核对版本和访问范围…</p>}
          {error && <p role="alert">{error}</p>}
          {basis && (
            <>
              <BasisDetails basis={basis} />
              {fresh && (
                <div className="mt-4 flex min-w-0 flex-col gap-3" aria-live="polite">
                  <h3>上次回答</h3>
                  {original && <ResultTable result={original} scroll />}
                  <h3>本次重算</h3>
                  <ResultTable result={fresh} scroll />
                </div>
              )}
            </>
          )}
        </BiDialog>
      )}
    </>
  )
}

function BasisDetails({ basis: b }: { basis: Basis }) {
  const q = b.original
  const names = new Map(
    b.traces.flatMap((t) => (t.fields ?? []).map((f) => [f.fieldKey, f.fieldName] as const)),
  )
  return (
    <div className="flex min-w-0 flex-col gap-3 text-sm wrap-anywhere">
      <dl className="props">
        <div>
          <dt>返回时间</dt>
          <dd>
            {formatTime(b.servedAt)}
            {b.cached ? ' · 缓存命中' : ''}
          </dd>
        </div>
        {b.executedAt && (
          <div>
            <dt>实际取数</dt>
            <dd>{formatTime(b.executedAt)}</dd>
          </div>
        )}
        <div>
          <dt>当时质量</dt>
          <dd>{b.checked ? qualityText(b.checked) : '无历史检查记录'}</dd>
        </div>
        {b.current && (
          <div>
            <dt>当前质量</dt>
            <dd>{qualityText(b.current)}</dd>
          </div>
        )}
        {q?.filters && (
          <div>
            <dt>实际筛选</dt>
            <dd>{describeFilter(q.filters, names)}</dd>
          </div>
        )}
        {q?.having && (
          <div>
            <dt>汇总后筛选</dt>
            <dd>{describeFilter(q.having, names)}</dd>
          </div>
        )}
        {q?.limit != null && (
          <div>
            <dt>查询上限</dt>
            <dd>{q.limit} 行</dd>
          </div>
        )}
      </dl>
      {b.traces.map((t, i) => (
        <section key={i} className="border-t border-separator pt-3">
          <h3>
            {t.calibers.join('、') || '数据来源'} · 模型版本 {t.modelVersion}
          </h3>
          <p>{(t.metrics ?? []).map((m) => m.name + ' · ' + m.summary).join('；')}</p>
          {t.resolvedTime && (
            <p className="bi-num">
              本期 {t.resolvedTime.start} 至 {t.resolvedTime.end} · {t.resolvedTime.timezone}
              {Object.entries(t.resolvedTime.compare ?? {}).map(([k, v]) => (
                <span className="block" key={k}>
                  对比期 {k} · {v.start} 至 {v.end}
                </span>
              ))}
            </p>
          )}
          {t.resolvedTime?.only && (
            <details>
              <summary>实际统计日期</summary>
              {t.resolvedTime.only.dates.join('、')}
            </details>
          )}
        </section>
      ))}
      <p className="text-xs text-muted">{b.limitation}</p>
      {b.differences.length > 0 && (
        <ul role="status">
          {b.differences.map((d) => (
            <li key={d}>{describeChange(d)}</li>
          ))}
        </ul>
      )}
    </div>
  )
}
