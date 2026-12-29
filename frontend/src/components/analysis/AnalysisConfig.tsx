import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  COMPARE_LABEL,
  CONDITION_OP_LABEL,
  FILTER_OP_LABEL,
  GRAIN_LABEL,
  LIMITS,
  MAX_CONDITIONS,
  MAX_FILTERS,
  MAX_METRICS,
  MAX_ROWS,
  PERIOD,
  RANGES,
  addMetric,
  addRow,
  byDomain,
  dimensionName,
  incompatibleReason,
  metricName,
  panelFields,
  rangeKey,
  rangeLabel,
  removeDimension,
  removeMetric,
  setColumn,
  setTime,
  type AnalysisLayout,
  type ConditionOp,
  type FieldPanel,
  type FilterOp,
  type LayoutCondition,
  type LayoutFilter,
} from '../../lib/analysis'

/** The field list: metrics by subject domain and dimensions, narrowed by dataset and search. */
export function FieldList({
  fields,
  layout,
  onChange,
}: {
  fields: FieldPanel
  layout: AnalysisLayout
  onChange: (next: AnalysisLayout) => void
}) {
  const [q, setQ] = useState('')
  const [dataset, setDataset] = useState('')
  const shown = panelFields(fields, dataset || null, q)
  return (
    <aside className="field-list" aria-label="字段">
      <h3>字段</h3>
      <select aria-label="数据集" value={dataset} onChange={(e) => setDataset(e.target.value)}>
        <option value="">全部数据集</option>
        {fields.datasets.map((d) => (
          <option key={d.key} value={d.key}>
            {d.name}
          </option>
        ))}
      </select>
      <input
        type="search"
        aria-label="搜索字段"
        placeholder="搜索字段…"
        value={q}
        onChange={(e) => setQ(e.target.value)}
      />
      <h4>指标</h4>
      {byDomain(shown.metrics).map(([domain, metrics]) => (
        <div key={domain} className="field-group">
          <div className="muted small">{domain}</div>
          <ul>
            {metrics.map((m) => {
              const chosen = layout.metrics.includes(m.key)
              return (
                <li key={m.key}>
                  <button
                    type="button"
                    className="field"
                    aria-label={`添加指标 ${m.name}`}
                    title={m.description || undefined}
                    disabled={chosen || layout.metrics.length >= MAX_METRICS}
                    onClick={() => onChange(addMetric(layout, m.key))}
                  >
                    + {m.name}
                    {m.type === 'composite' && <span className="muted small"> 复合</span>}
                  </button>
                </li>
              )
            })}
          </ul>
        </div>
      ))}
      <h4>维度</h4>
      <ul>
        {shown.dimensions.map((d) => {
          const why = incompatibleReason(fields, layout.metrics, d.key)
          const used = layout.rows.includes(d.key) || layout.column === d.key
          return (
            <li key={d.key} className={why ? 'field-off' : undefined}>
              <button
                type="button"
                className="field"
                aria-label={`添加行维度 ${d.name}`}
                disabled={why !== null || used || layout.rows.length >= MAX_ROWS}
                title={why ?? undefined}
                onClick={() => onChange(addRow(layout, d.key))}
              >
                + {d.name}
              </button>
              <button
                type="button"
                className="field-col"
                aria-label={`设为列维度 ${d.name}`}
                disabled={why !== null || layout.column === d.key}
                title={why ?? '放到列 / 图例'}
                onClick={() => onChange(setColumn(layout, d.key))}
              >
                列
              </button>
              {why && <div className="reason">{why}</div>}
            </li>
          )
        })}
      </ul>
    </aside>
  )
}

function Chip({ label, onRemove }: { label: string; onRemove: () => void }) {
  return (
    <span className="chip">
      {label}
      <button type="button" aria-label={`移除 ${label}`} onClick={onRemove}>
        ✕
      </button>
    </span>
  )
}

/** The configuration: metrics, rows, column, time, filters, conditions, sort and limit. */
export function ConfigZones({
  fields,
  layout,
  onChange,
}: {
  fields: FieldPanel
  layout: AnalysisLayout
  onChange: (next: AnalysisLayout) => void
}) {
  const mName = (k: string) => metricName(fields, k)
  const dName = (k: string) => dimensionName(fields, k)
  const range = layout.time.range
  const custom = rangeKey(range) === 'custom'
  const dims = [...layout.rows, ...(layout.column ? [layout.column] : [])]
  const filterable = fields.dimensions.filter(
    (d) =>
      !incompatibleReason(fields, layout.metrics, d.key) &&
      !layout.filters.some((f) => f.dimension === d.key),
  )
  const setFilter = (i: number, f: LayoutFilter | null) =>
    onChange({
      ...layout,
      filters: f
        ? layout.filters.map((x, j) => (j === i ? f : x))
        : layout.filters.filter((_, j) => j !== i),
    })
  const setCondition = (i: number, c: LayoutCondition | null) =>
    onChange({
      ...layout,
      conditions: c
        ? layout.conditions.map((x, j) => (j === i ? c : x))
        : layout.conditions.filter((_, j) => j !== i),
    })

  return (
    <div className="config-zones">
      <div className="zone">
        <span className="zone-label">指标</span>
        <div className="zone-body">
          {layout.metrics.map((m) => (
            <Chip key={m} label={mName(m)} onRemove={() => onChange(removeMetric(layout, m))} />
          ))}
          {layout.metrics.length === 0 && <span className="muted">从左侧字段中添加指标</span>}
        </div>
      </div>
      <div className="zone">
        <span className="zone-label">行维度</span>
        <div className="zone-body">
          {layout.rows.map((d) => (
            <Chip key={d} label={dName(d)} onRemove={() => onChange(removeDimension(layout, d))} />
          ))}
          {layout.rows.length === 0 && <span className="muted">无</span>}
        </div>
      </div>
      <div className="zone">
        <span className="zone-label">列 / 图例</span>
        <div className="zone-body">
          {layout.column ? (
            <Chip
              label={dName(layout.column)}
              onRemove={() => onChange(removeDimension(layout, layout.column ?? ''))}
            />
          ) : (
            <span className="muted">无</span>
          )}
        </div>
      </div>
      <div className="zone">
        <span className="zone-label">时间</span>
        <div className="zone-body">
          <label>
            粒度{' '}
            <select
              value={layout.time.grain ?? ''}
              onChange={(e) => onChange(setTime(layout, { grain: e.target.value || null }))}
            >
              <option value="">不拆分</option>
              {fields.grains.map((g) => (
                <option key={g} value={g}>
                  {GRAIN_LABEL[g] ?? g}
                </option>
              ))}
            </select>
          </label>
          <label>
            范围{' '}
            <select
              value={rangeKey(range)}
              onChange={(e) => {
                const key = e.target.value
                const hit = RANGES.find((o) => o.key === key)
                if (hit) onChange(setTime(layout, { range: hit.range }))
                else if (key === 'auto') onChange(setTime(layout, { range: null }))
                else if (key === 'custom')
                  onChange(setTime(layout, { range: { start: '', end: '' } }))
              }}
            >
              <option value="auto">按业务自动</option>
              {rangeKey(range) === 'original' && (
                <option value="original">{rangeLabel(range)}</option>
              )}
              {RANGES.map((o) => (
                <option key={o.key} value={o.key}>
                  {o.label}
                </option>
              ))}
              <option value="custom">自定义日期</option>
            </select>
          </label>
          {custom && (
            <>
              <input
                type="date"
                aria-label="开始日期"
                value={range?.start ?? ''}
                onChange={(e) =>
                  onChange(setTime(layout, { range: { ...range, start: e.target.value } }))
                }
              />
              <input
                type="date"
                aria-label="结束日期"
                value={range?.end ?? ''}
                onChange={(e) =>
                  onChange(setTime(layout, { range: { ...range, end: e.target.value } }))
                }
              />
            </>
          )}
          <label>
            对比{' '}
            <select
              value={layout.time.compare ?? ''}
              onChange={(e) => onChange(setTime(layout, { compare: e.target.value || null }))}
            >
              <option value="">无</option>
              {Object.entries(COMPARE_LABEL).map(([k, v]) => (
                <option key={k} value={k}>
                  {v}
                </option>
              ))}
            </select>
          </label>
        </div>
      </div>
      <div className="zone">
        <span className="zone-label">筛选</span>
        <div className="zone-body column">
          {layout.filters.map((f, i) => (
            <FilterRow
              key={f.dimension}
              filter={f}
              name={dName(f.dimension)}
              onChange={(next) => setFilter(i, next)}
            />
          ))}
          {layout.filters.length < MAX_FILTERS && filterable.length > 0 && (
            <select
              aria-label="添加筛选"
              value=""
              onChange={(e) =>
                e.target.value &&
                onChange({
                  ...layout,
                  filters: [...layout.filters, { dimension: e.target.value, op: 'in', values: [] }],
                })
              }
            >
              <option value="">+ 添加筛选…</option>
              {filterable.map((d) => (
                <option key={d.key} value={d.key}>
                  {d.name}
                </option>
              ))}
            </select>
          )}
        </div>
      </div>
      <div className="zone">
        <span className="zone-label">条件</span>
        <div className="zone-body column">
          {layout.conditions.map((c, i) => (
            <ConditionRow
              key={i}
              condition={c}
              name={mName(c.metric)}
              onChange={(next) => setCondition(i, next)}
            />
          ))}
          {layout.conditions.length < MAX_CONDITIONS && layout.metrics.length > 0 && (
            <select
              aria-label="添加条件"
              value=""
              onChange={(e) =>
                e.target.value &&
                onChange({
                  ...layout,
                  conditions: [
                    ...layout.conditions,
                    { metric: e.target.value, op: 'gt', values: [0] },
                  ],
                })
              }
            >
              <option value="">+ 添加条件…</option>
              {layout.metrics.map((m) => (
                <option key={m} value={m}>
                  {mName(m)}
                </option>
              ))}
            </select>
          )}
        </div>
      </div>
      <div className="zone">
        <span className="zone-label">排序</span>
        <div className="zone-body">
          <select
            aria-label="排序字段"
            value={layout.sort?.by ?? ''}
            onChange={(e) =>
              onChange({
                ...layout,
                sort: e.target.value
                  ? { by: e.target.value, desc: layout.sort?.desc ?? true }
                  : null,
              })
            }
          >
            <option value="">默认</option>
            {layout.time.grain && <option value={PERIOD}>时间</option>}
            {layout.metrics.map((m) => (
              <option key={m} value={m}>
                {mName(m)}
              </option>
            ))}
            {dims.map((d) => (
              <option key={d} value={d}>
                {dName(d)}
              </option>
            ))}
          </select>
          {layout.sort && (
            <select
              aria-label="排序方向"
              value={layout.sort.desc ? 'desc' : 'asc'}
              onChange={(e) =>
                onChange({
                  ...layout,
                  sort: { by: layout.sort?.by ?? '', desc: e.target.value === 'desc' },
                })
              }
            >
              <option value="desc">降序</option>
              <option value="asc">升序</option>
            </select>
          )}
          <label>
            前{' '}
            <select
              value={layout.limit}
              onChange={(e) => onChange({ ...layout, limit: Number(e.target.value) })}
            >
              {LIMITS.map((n) => (
                <option key={n} value={n}>
                  {n}
                </option>
              ))}
            </select>{' '}
            条
          </label>
          <label className="check">
            <input
              type="checkbox"
              checked={layout.total}
              onChange={(e) => onChange({ ...layout, total: e.target.checked })}
            />
            显示合计
          </label>
        </div>
      </div>
    </div>
  )
}

function FilterRow({
  filter,
  name,
  onChange,
}: {
  filter: LayoutFilter
  name: string
  onChange: (next: LayoutFilter | null) => void
}) {
  const [values, setValues] = useState<string[] | null>(null)
  useEffect(() => {
    api.analysis.values(filter.dimension).then(setValues, () => setValues([]))
  }, [filter.dimension])
  const toggle = (v: string) =>
    onChange({
      ...filter,
      values: filter.values.includes(v)
        ? filter.values.filter((x) => x !== v)
        : [...filter.values, v],
    })
  return (
    <fieldset className="filter-row">
      <legend>{name}</legend>
      <select
        aria-label={`${name} 的筛选方式`}
        value={filter.op}
        onChange={(e) => onChange({ ...filter, op: e.target.value as FilterOp, values: [] })}
      >
        {Object.entries(FILTER_OP_LABEL).map(([k, v]) => (
          <option key={k} value={k}>
            {v}
          </option>
        ))}
      </select>
      {filter.op === 'like' ? (
        <input
          aria-label={`${name} 包含的文字`}
          value={filter.values[0] ?? ''}
          onChange={(e) => onChange({ ...filter, values: e.target.value ? [e.target.value] : [] })}
        />
      ) : (
        <span className="values" role="group" aria-label={`${name} 的取值`}>
          {values === null && <span className="muted">加载中…</span>}
          {values?.length === 0 && <span className="muted">没有可选的取值</span>}
          {values?.map((v) => (
            <label key={v} className="check">
              <input
                type="checkbox"
                checked={filter.values.includes(v)}
                onChange={() => toggle(v)}
              />
              {v}
            </label>
          ))}
        </span>
      )}
      <button type="button" aria-label={`移除筛选 ${name}`} onClick={() => onChange(null)}>
        ✕
      </button>
    </fieldset>
  )
}

function ConditionRow({
  condition,
  name,
  onChange,
}: {
  condition: LayoutCondition
  name: string
  onChange: (next: LayoutCondition | null) => void
}) {
  const between = condition.op === 'between'
  const value = (i: number, raw: string) => {
    const values = [...condition.values]
    values[i] = raw === '' ? Number.NaN : Number(raw)
    onChange({ ...condition, values })
  }
  const shown = (i: number) => {
    const v = condition.values[i]
    return v === undefined || Number.isNaN(v) ? '' : String(v)
  }
  return (
    <div className="condition-row" role="group" aria-label={`条件 ${name}`}>
      <span>{name}</span>
      <select
        aria-label={`${name} 的条件`}
        value={condition.op}
        onChange={(e) => {
          const op = e.target.value as ConditionOp
          const first = condition.values[0] ?? 0
          onChange({ ...condition, op, values: op === 'between' ? [first, first] : [first] })
        }}
      >
        {Object.entries(CONDITION_OP_LABEL).map(([k, v]) => (
          <option key={k} value={k}>
            {v}
          </option>
        ))}
      </select>
      <input
        type="number"
        aria-label={between ? `${name} 下限` : `${name} 的数值`}
        value={shown(0)}
        onChange={(e) => value(0, e.target.value)}
      />
      {between && (
        <input
          type="number"
          aria-label={`${name} 上限`}
          value={shown(1)}
          onChange={(e) => value(1, e.target.value)}
        />
      )}
      <button type="button" aria-label={`移除条件 ${name}`} onClick={() => onChange(null)}>
        ✕
      </button>
    </div>
  )
}
