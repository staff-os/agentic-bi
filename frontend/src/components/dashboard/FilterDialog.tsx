import { useEffect, useRef, useState } from 'react'
import { TIME_OPTIONS, timeKey, type DashboardSpec } from '../../lib/dashboard'
import type { Catalog } from '../../lib/types'

type Filters = DashboardSpec['filters']

/** Edits the dashboard's filters: the time filter and up to five dimension filters. */
export function FilterDialog({
  catalog,
  filters,
  onSave,
  onClose,
}: {
  catalog: Catalog
  filters: Filters
  onSave: (f: Filters) => void
  onClose: () => void
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const [time, setTime] = useState(filters.time ? timeKey(filters.time.default) : '')
  const [dims, setDims] = useState(filters.dimensions)
  useEffect(() => {
    const d = ref.current
    if (d && !d.open) d.showModal()
  }, [])
  const free = catalog.dimensions.filter((d) => !dims.some((x) => x.dimension === d.key))
  const dimension = (k: string) => catalog.dimensions.find((d) => d.key === k)

  return (
    <dialog ref={ref} className="publish-dialog" aria-label="设置筛选器" onClose={onClose}>
      <h3>设置筛选器</h3>
      <form
        onSubmit={(e) => {
          e.preventDefault()
          const range = TIME_OPTIONS.find((o) => o.key === time)?.range
          const keepCustom = time === 'custom' ? filters.time : undefined
          onSave({
            time: range ? { default: range } : keepCustom,
            dimensions: dims,
          })
          ref.current?.close()
        }}
      >
        <div className="field">
          <label htmlFor="fd-time">时间筛选器</label>
          <select id="fd-time" value={time} onChange={(e) => setTime(e.target.value)}>
            <option value="">不使用</option>
            {time === 'custom' && <option value="custom">保持当前自定义范围</option>}
            {TIME_OPTIONS.map((o) => (
              <option key={o.key} value={o.key}>
                默认：{o.label}
              </option>
            ))}
          </select>
          <p className="help-text muted">
            勾选了「跟随看板时间筛选」的组件会使用这里的时间范围，保留各自的粒度和对比方式。
          </p>
        </div>
        <fieldset>
          <legend>维度筛选器（最多 5 个）</legend>
          <p className="muted">
            指标所在数据集有该维度的组件会自动应用筛选，其他组件会标注“不受该筛选影响”。
          </p>
          <ul className="plain">
            {dims.map((f, i) => {
              const d = dimension(f.dimension)
              return (
                <li key={f.dimension} className="row">
                  <strong>{d?.name ?? f.dimension}</strong>
                  <label>
                    默认值
                    <select
                      value={f.default[0] ?? ''}
                      onChange={(e) =>
                        setDims(
                          dims.map((x, j) =>
                            j === i ? { ...x, default: e.target.value ? [e.target.value] : [] } : x,
                          ),
                        )
                      }
                    >
                      <option value="">全部</option>
                      {(d?.values ?? []).map((v) => (
                        <option key={v} value={v}>
                          {v}
                        </option>
                      ))}
                    </select>
                  </label>
                  <button
                    type="button"
                    className="link"
                    onClick={() => setDims(dims.filter((_, j) => j !== i))}
                  >
                    移除
                  </button>
                </li>
              )
            })}
          </ul>
          {dims.length < 5 && (
            <label>
              添加维度筛选器{' '}
              <select
                value=""
                onChange={(e) => {
                  if (e.target.value) setDims([...dims, { dimension: e.target.value, default: [] }])
                }}
              >
                <option value="">选择维度</option>
                {free.map((d) => (
                  <option key={d.key} value={d.key}>
                    {d.name}
                  </option>
                ))}
              </select>
            </label>
          )}
        </fieldset>
        <div className="actions">
          <button type="button" onClick={() => ref.current?.close()}>
            取消
          </button>
          <button type="submit" className="primary">
            确定
          </button>
        </div>
      </form>
    </dialog>
  )
}
