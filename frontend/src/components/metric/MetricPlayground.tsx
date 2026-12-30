import { Button } from '@heroui/react'
import { Code2, Play, SlidersHorizontal } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import type { MetricDetail } from '../../lib/metrics'
import type { QueryResult } from '../../lib/types'
import { BiSelect } from '../ui'

type Mode = 'form' | 'semq'

const RANGES: [string, string][] = [
  ['last_7_days', '近 7 天'],
  ['last_week', '上周'],
  ['last_30_days', '近 30 天'],
  ['mtd', '本月至今 (MTD)'],
  ['ytd', '本年至今 (YTD)'],
]

const GRAINS: [string, string][] = [
  ['', '汇总（不按时间拆）'],
  ['day', '按天'],
  ['week', '按周'],
  ['month', '按月'],
]

function encodeRange(rangeKey: string): Record<string, unknown> {
  if (rangeKey === 'last_7_days') return { relative: 'last_n_days', n: 7 }
  if (rangeKey === 'last_30_days') return { relative: 'last_n_days', n: 30 }
  if (rangeKey === 'mtd') return { relative: 'this_month' }
  return { relative: rangeKey }
}

function buildDefaultSemq(
  metricKey: string,
  relative: string,
  grain: string,
  dimension: string,
  limit: number,
): Record<string, unknown> {
  return {
    version: 'semq/v1',
    metrics: [{ metric: metricKey }],
    ...(dimension ? { dimensions: [{ dimension }] } : {}),
    time: {
      ...(grain ? { grain } : {}),
      range: encodeRange(relative),
    },
    limit,
  }
}

/** 指标详情页「即时分析」：支持表单模式与 SemQ JSON 调试模式，按当前用户权限执行并展示编译 SQL。 */
export function MetricPlayground({ detail }: { detail: MetricDetail }) {
  const [mode, setMode] = useState<Mode>('form')
  const [relative, setRelative] = useState('last_7_days')
  const [grain, setGrain] = useState('day')
  const [dimension, setDimension] = useState('')
  const [limit, setLimit] = useState(30)
  const [semqText, setSemqText] = useState(() =>
    JSON.stringify(buildDefaultSemq(detail.key, 'last_7_days', 'day', '', 30), null, 2),
  )
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const [result, setResult] = useState<QueryResult | null>(null)

  const syncFormToSemq = (
    nextRange = relative,
    nextGrain = grain,
    nextDim = dimension,
    nextLimit = limit,
  ) => {
    setSemqText(
      JSON.stringify(
        buildDefaultSemq(detail.key, nextRange, nextGrain, nextDim, nextLimit),
        null,
        2,
      ),
    )
  }

  const runQuery = async () => {
    setBusy(true)
    setError(null)
    try {
      const payload =
        mode === 'form'
          ? buildDefaultSemq(detail.key, relative, grain, dimension, limit)
          : (JSON.parse(semqText) as Record<string, unknown>)
      const res = await api.runSemQuery(payload)
      setResult(res)
    } catch (e) {
      setResult(null)
      setError(e instanceof Error ? e.message : String(e))
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className="flex flex-col gap-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-1.5" role="group" aria-label="查询模式">
          <Button
            type="button"
            size="sm"
            variant={mode === 'form' ? 'primary' : 'secondary'}
            onPress={() => setMode('form')}
          >
            <SlidersHorizontal className="h-3.5 w-3.5" aria-hidden="true" />
            <span>表单模式</span>
          </Button>
          <Button
            type="button"
            size="sm"
            variant={mode === 'semq' ? 'primary' : 'secondary'}
            onPress={() => {
              syncFormToSemq()
              setMode('semq')
            }}
          >
            <Code2 className="h-3.5 w-3.5" aria-hidden="true" />
            <span>SemQ 调试模式</span>
          </Button>
        </div>
        <Button
          type="button"
          size="sm"
          variant="primary"
          isDisabled={busy}
          onPress={() => void runQuery()}
        >
          <Play className="h-3.5 w-3.5" aria-hidden="true" />
          <span>{busy ? '执行中…' : '运行查询'}</span>
        </Button>
      </div>

      {mode === 'form' ? (
        <div className="bi-form-grid-3 rounded-xl border border-border bg-surface p-3.5">
          <div className="field m-0 flex flex-col gap-1">
            <label htmlFor="mp-range" className="text-xs font-medium text-foreground">
              时间区间
            </label>
            <BiSelect
              id="mp-range"
              size="sm"
              wrapperClassName="w-full"
              value={relative}
              onChange={(e) => {
                setRelative(e.target.value)
                syncFormToSemq(e.target.value, grain, dimension, limit)
              }}
            >
              {RANGES.map(([v, label]) => (
                <option key={v} value={v}>
                  {label}
                </option>
              ))}
            </BiSelect>
          </div>
          <div className="field m-0 flex flex-col gap-1">
            <label htmlFor="mp-grain" className="text-xs font-medium text-foreground">
              时间粒度
            </label>
            <BiSelect
              id="mp-grain"
              size="sm"
              wrapperClassName="w-full"
              value={grain}
              onChange={(e) => {
                setGrain(e.target.value)
                syncFormToSemq(relative, e.target.value, dimension, limit)
              }}
            >
              {GRAINS.map(([v, label]) => (
                <option key={v} value={v}>
                  {label}
                </option>
              ))}
            </BiSelect>
          </div>
          <div className="field m-0 flex flex-col gap-1">
            <label htmlFor="mp-dim" className="text-xs font-medium text-foreground">
              分组维度（可选）
            </label>
            <BiSelect
              id="mp-dim"
              size="sm"
              wrapperClassName="w-full"
              value={dimension}
              onChange={(e) => {
                setDimension(e.target.value)
                syncFormToSemq(relative, grain, e.target.value, limit)
              }}
            >
              <option value="">不按维度拆</option>
              {(detail.editor?.dimensions ?? []).map((d) => (
                <option key={d.key} value={d.key}>
                  {d.name} ({d.key})
                </option>
              ))}
            </BiSelect>
          </div>
          <div className="field m-0 flex flex-col gap-1">
            <label htmlFor="mp-limit" className="text-xs font-medium text-foreground">
              最大返回行数
            </label>
            <input
              id="mp-limit"
              type="number"
              className="bi-input-sm bi-num"
              min={1}
              max={500}
              value={limit}
              onChange={(e) => {
                const n = Math.max(1, Math.min(500, Number(e.target.value) || 30))
                setLimit(n)
                syncFormToSemq(relative, grain, dimension, n)
              }}
            />
          </div>
        </div>
      ) : (
        <div className="field m-0 flex flex-col gap-1.5 rounded-xl border border-border bg-surface p-3.5">
          <label htmlFor="mp-semq" className="text-xs font-medium text-foreground">
            semq/v1 查询协议 JSON（只读执行，严格应用当前用户行列权限）
          </label>
          <textarea
            id="mp-semq"
            className="mono"
            rows={9}
            value={semqText}
            onChange={(e) => setSemqText(e.target.value)}
          />
        </div>
      )}

      {error && (
        <p role="alert" className="error m-0 text-xs">
          {error}
        </p>
      )}

      {result && (
        <div className="flex flex-col gap-3 rounded-xl border border-border bg-surface p-3.5">
          <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
            <span>
              返回 <strong className="bi-num text-foreground">{result.rows.length}</strong> 行
              {result.truncated ? '（已按上限截断）' : ''}
            </span>
            {result.cached && <span>命中结果缓存</span>}
          </div>

          {result.warnings && result.warnings.length > 0 && (
            <ul className="m-0 flex list-none flex-col gap-1 p-0 text-xs text-muted">
              {result.warnings.map((w, i) => (
                <li key={i}>提示：{w}</li>
              ))}
            </ul>
          )}

          <div className="bi-table-wrap">
            <table className="bi-table w-full text-xs" aria-label="即时试算结果">
              <thead>
                <tr>
                  {result.columns.map((c) => (
                    <th scope="col" key={c.name}>
                      {c.label || c.name}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {result.rows.length === 0 ? (
                  <tr>
                    <td colSpan={result.columns.length} className="text-center text-muted">
                      无匹配数据
                    </td>
                  </tr>
                ) : (
                  result.rows.map((row, rIdx) => (
                    <tr key={rIdx}>
                      {result.columns.map((c) => {
                        const cell = row[c.name]
                        return (
                          <td key={c.name} className={typeof cell === 'number' ? 'bi-num' : ''}>
                            {cell === null || cell === undefined ? '—' : String(cell)}
                          </td>
                        )
                      })}
                    </tr>
                  ))
                )}
              </tbody>
            </table>
          </div>

          {result.sql && (
            <details className="border-t border-separator pt-2 text-xs">
              <summary className="cursor-pointer font-medium text-foreground">查看编译 SQL</summary>
              <pre className="mono mt-2 overflow-x-auto rounded-lg bg-surface-secondary/50 p-2.5 text-xs">
                {result.sql}
              </pre>
            </details>
          )}
        </div>
      )}
    </div>
  )
}
