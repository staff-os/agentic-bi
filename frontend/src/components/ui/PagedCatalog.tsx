import { Button } from '@heroui/react'
import { ChevronLeft, ChevronRight, Columns2, TableProperties } from 'lucide-react'
import { useLayoutEffect, useRef, useState, type ReactNode } from 'react'
import { BiDialog } from './BiDialog'
import { BiSelect } from './BiSelect'

export function CatalogSwitch({
  split,
  setSplit,
}: {
  split: boolean
  setSplit: (split: boolean) => void
}) {
  return (
    <div role="group" aria-label="目录视图" className="bi-metric-switch">
      <button
        type="button"
        className="bi-view-button"
        aria-pressed={split}
        onClick={() => setSplit(true)}
      >
        <Columns2 size={15} aria-hidden="true" />
        分栏查阅
      </button>
      <button
        type="button"
        className="bi-view-button"
        aria-pressed={!split}
        onClick={() => setSplit(false)}
      >
        <TableProperties size={15} aria-hidden="true" />
        紧凑表格
      </button>
    </div>
  )
}

export interface CatalogNavigation {
  filterKey: string
  split: boolean
  selected: string | null
  select: (key: string) => void
  onOpen: (key: string) => void
  limit: number
  setLimit: (size: number) => void
}
interface Entry {
  key: string
  name: string
}
interface CatalogProps<T extends Entry> extends CatalogNavigation {
  label: string
  rows: T[]
  headers: ReactNode
  cells: (entry: T, button: ReactNode, descriptionId: string) => ReactNode
  describe: (entry: T) => boolean
  preview: (entry: T) => ReactNode
}

/** Keep the selected entry in sight across layout, page size and viewport changes. */
export function PagedCatalog<T extends Entry>({
  filterKey,
  rows,
  split,
  selected,
  select,
  onOpen,
  limit,
  setLimit,
  label,
  headers,
  cells,
  describe,
  preview: renderPreview,
}: CatalogProps<T>) {
  const container = useRef<HTMLDivElement>(null)
  const list = useRef<HTMLDivElement>(null)
  const [size, setSize] = useState({ width: 0, height: 0 })
  const [preview, setPreview] = useState<string | null>(null)
  useLayoutEffect(() => {
    const node = container.current
    if (!node) return
    const measure = () => {
      setSize({ width: node.clientWidth, height: node.clientHeight })
      if (node.clientWidth >= 720) setPreview(null)
    }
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
    else if (narrow) setPreview(key)
  }

  const reader = split && (!narrow || preview === active.key) ? renderPreview(active) : null
  return (
    <div ref={container} className="bi-catalog-results" data-split={split}>
      <div className="bi-metric-list">
        <div ref={list} className="bi-metric-scroll">
          <table className="grid bi-metric-grid" aria-label={label}>
            <thead>
              <tr>
                {split ? (
                  <th scope="col">
                    <div className="flex items-center justify-between">
                      {label}列表<span className="font-normal">↑ ↓ 切换{label}</span>
                    </div>
                  </th>
                ) : (
                  headers
                )}
              </tr>
            </thead>
            <tbody>
              {rows.slice(start, end).map((m, i) => {
                const current = index === start + i && (split || selected === m.key)
                const descriptionId = 'catalog-sub-' + i
                const button = (
                  <button
                    ref={index === start + i ? activeButton : undefined}
                    className="bi-entry-button truncate text-sm font-semibold"
                    type="button"
                    aria-describedby={describe(m) ? descriptionId : undefined}
                    aria-current={current || undefined}
                    title={[m.name, m.key].filter(Boolean).join(' · ')}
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
                )
                return (
                  <tr key={m.key} data-current={current}>
                    {cells(m, button, descriptionId)}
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
          : reader && (
              <BiDialog title={label + '预览'} onClose={() => setPreview(null)}>
                {reader}
              </BiDialog>
            ))}
    </div>
  )
}
