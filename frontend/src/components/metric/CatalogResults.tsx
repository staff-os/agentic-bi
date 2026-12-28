import { Button } from '@heroui/react'
import {
  ArrowDownAZ,
  ArrowUpAZ,
  ChevronsUpDown,
  ChevronLeft,
  ChevronRight,
  Box,
  FunctionSquare,
  Hash,
  Percent,
  Coins,
} from 'lucide-react'
import { useLayoutEffect, useRef, useState } from 'react'
import { TYPE_LABEL, catalogStatus, versionOf, type MetricEntry } from '../../lib/metrics'
import { BiDialog, BiSelect } from '../ui'
import { MetricPreview } from './MetricPreview'

interface ResultsProps {
  filterKey: string
  rows: MetricEntry[]
  split: boolean
  reasons: Map<string, string>
  selected: string | null
  select: (key: string) => void
  onOpen: (key: string) => void
  limit: number
  setLimit: (size: number) => void
  sort: number
  onSort: () => void
  ranked: boolean
}

/** Anchor pagination to a metric, so resizing or switching views keeps it in sight. */
export function CatalogResults({
  filterKey,
  rows,
  split,
  reasons,
  selected,
  select,
  onOpen,
  limit,
  setLimit,
  sort,
  onSort,
  ranked,
}: ResultsProps) {
  const container = useRef<HTMLDivElement>(null)
  const list = useRef<HTMLDivElement>(null)
  const [size, setSize] = useState({ width: 0, height: 0 })
  const [preview, setPreview] = useState(false)
  useLayoutEffect(() => {
    const node = container.current
    if (!node) return
    const measure = () => setSize({ width: node.clientWidth, height: node.clientHeight })
    measure()
    const observer = new ResizeObserver(measure)
    observer.observe(node)
    return () => observer.disconnect()
  }, [])
  const narrow = size.width < 720
  const auto = Math.max(1, Math.floor((size.height - 94) / (split ? 62 : 44)))
  const count = split || !limit ? auto : limit
  const index = Math.max(
    0,
    rows.findIndex((r) => r.key === selected),
  )
  const active = rows[index]
  const start = Math.floor(index / count) * count
  const end = Math.min(rows.length, start + count)
  const activeButton = useRef<HTMLButtonElement>(null)
  const focusNext = useRef(false)
  useLayoutEffect(() => {
    if (focusNext.current) {
      activeButton.current?.focus()
      focusNext.current = false
    } else if (list.current) {
      list.current.scrollTop = 0
      if (!split && limit) {
        const row = list.current.querySelector<HTMLElement>('tr[data-current=true]')
        if (
          row &&
          row.getBoundingClientRect().bottom > list.current.getBoundingClientRect().bottom
        ) {
          list.current.scrollTop =
            row.getBoundingClientRect().top - list.current.getBoundingClientRect().top - 40
        }
      }
    }
  }, [start, split, count, index, limit, filterKey])
  if (!active) return null
  const choose = (key: string) => {
    select(key)
    if (!split) onOpen(key)
    else if (narrow) setPreview(true)
  }
  const Sort = sort === 0 ? ChevronsUpDown : sort === 1 ? ArrowDownAZ : ArrowUpAZ
  const reader = (
    <MetricPreview
      key={active.key}
      entry={active}
      reason={reasons.get(active.key)}
      onOpen={() => onOpen(active.key)}
    />
  )
  return (
    <div ref={container} className="bi-catalog-results" data-split={split}>
      <div className="bi-metric-list">
        <div ref={list} className="bi-metric-scroll">
          <table className="grid bi-metric-grid" aria-label="指标">
            <thead>
              <tr>
                {split ? (
                  <th scope="col">
                    <div className="flex items-center justify-between">
                      指标列表<span className="font-normal">↑ ↓ 切换指标</span>
                    </div>
                  </th>
                ) : (
                  <>
                    <th
                      scope="col"
                      aria-sort={
                        ranked
                          ? 'none'
                          : sort === 1
                            ? 'ascending'
                            : sort === -1
                              ? 'descending'
                              : 'none'
                      }
                    >
                      {ranked ? (
                        '指标名称'
                      ) : (
                        <button type="button" className="bi-sort-button" onClick={onSort}>
                          指标名称 <Sort size={14} aria-hidden="true" />
                        </button>
                      )}
                    </th>
                    <th scope="col" className="bi-metric-key">
                      标识
                    </th>
                    <th scope="col" className="bi-metric-summary">
                      口径摘要
                    </th>
                    <th scope="col" className="bi-metric-domain">
                      业务域
                    </th>
                    <th scope="col" className="bi-metric-kind">
                      类型
                    </th>
                    <th scope="col" className="bi-metric-unit">
                      单位
                    </th>
                    <th scope="col" className="bi-metric-version">
                      当前口径
                    </th>
                  </>
                )}
              </tr>
            </thead>
            <tbody>
              {rows.slice(start, end).map((m, i) => {
                const Sign =
                  m.format === 'percent' || m.unit === '%'
                    ? Percent
                    : m.format === 'currency' || ['元', 'CNY'].includes(m.unit)
                      ? Coins
                      : Hash
                const Kind = m.type === 'atomic' ? Box : FunctionSquare
                const reason = reasons.get(m.key)
                const summary = m.definition || m.description
                const status = catalogStatus(m)
                return (
                  <tr key={m.key} data-current={index === start + i && (split || !!selected)}>
                    <td>
                      <div className="bi-entry-content">
                        {split && (
                          <span className="bi-metric-sign">
                            <Sign size={16} aria-hidden="true" />
                          </span>
                        )}
                        <span className="min-w-0 flex-1">
                          <span className="flex items-center gap-1.5">
                            <button
                              ref={index === start + i ? activeButton : undefined}
                              className="bi-entry-button truncate text-sm font-semibold"
                              type="button"
                              aria-describedby={split || reason ? 'metric-sub-' + i : undefined}
                              aria-current={
                                index === start + i && (split || !!selected) ? true : undefined
                              }
                              title={[m.name, m.key, reason].filter(Boolean).join(' · ')}
                              onClick={() => choose(m.key)}
                              onKeyDown={(e) => {
                                if (!split || !['ArrowUp', 'ArrowDown'].includes(e.key)) return
                                e.preventDefault()
                                const next = rows[start + i + (e.key === 'ArrowUp' ? -1 : 1)]
                                // Tab can move focus away from the current selection without changing it.
                                if (next === active) {
                                  activeButton.current?.focus()
                                } else if (next) {
                                  focusNext.current = true
                                  select(next.key)
                                }
                              }}
                            >
                              {m.name}
                            </button>
                            {m.offline && <span className="bi-metric-status">已下线</span>}
                            {status && <span className="bi-metric-status">{status}</span>}
                          </span>
                          {(split || reason) && (
                            <span
                              id={'metric-sub-' + i}
                              className={
                                reason
                                  ? 'block truncate text-xs text-[var(--bi-teal)]'
                                  : 'mono block truncate text-xs text-muted'
                              }
                            >
                              {reason || m.key}
                            </span>
                          )}
                        </span>
                        {split && (
                          <ChevronRight
                            className="shrink-0 text-muted"
                            size={15}
                            aria-hidden="true"
                          />
                        )}
                      </div>
                    </td>
                    {!split && (
                      <>
                        <td className="bi-metric-key mono" title={m.key}>
                          {m.key}
                        </td>
                        <td className="bi-metric-summary definition-cell" title={summary}>
                          {summary || '—'}
                        </td>
                        <td className="bi-metric-domain" title={m.domainName}>
                          {m.domainName}
                        </td>
                        <td className="bi-metric-kind">
                          <Kind
                            size={14}
                            className="mr-1 inline text-[var(--bi-teal)]"
                            aria-hidden="true"
                          />
                          {TYPE_LABEL[m.type]}
                        </td>
                        <td className="bi-metric-unit" title={m.unit}>
                          {m.unit || '—'}
                        </td>
                        <td className="bi-metric-version mono">{versionOf(m.currentCaliber)}</td>
                      </>
                    )}
                  </tr>
                )
              })}
            </tbody>
          </table>
        </div>
        <div className="bi-metric-pager">
          <span className="bi-num mr-auto" aria-live="polite">
            {start + 1}–{end} / {rows.length} 项
          </span>
          {!split && (
            <BiSelect
              size="sm"
              aria-label="每页条数"
              value={limit}
              onChange={(e) => setLimit(Number(e.target.value))}
            >
              <option value={0}>适应屏幕</option>
              {[10, 20, 50].map((n) => (
                <option key={n} value={n}>
                  {n} 条 / 页
                </option>
              ))}
            </BiSelect>
          )}
          <Button
            size="sm"
            variant="ghost"
            isIconOnly
            aria-label="上一页"
            isDisabled={!start}
            onPress={() => {
              const r = rows[start - count]
              if (r) select(r.key)
            }}
          >
            <ChevronLeft size={16} />
          </Button>
          <span className="bi-num">
            {start / count + 1} / {Math.ceil(rows.length / count)}
          </span>
          <Button
            size="sm"
            variant="ghost"
            isIconOnly
            aria-label="下一页"
            isDisabled={end === rows.length}
            onPress={() => {
              const r = rows[end]
              if (r) select(r.key)
            }}
          >
            <ChevronRight size={16} />
          </Button>
        </div>
      </div>
      {split &&
        (!narrow
          ? reader
          : preview && (
              <BiDialog title="指标预览" onClose={() => setPreview(false)}>
                {reader}
              </BiDialog>
            ))}
    </div>
  )
}
