import type { AttrRow } from '../../lib/permissions'

/** Attribute name / values rows, e.g. area = 华东、华南. */
export function AttrRowsEditor({
  id,
  rows,
  attributes,
  onChange,
}: {
  /** Prefix for element ids, unique on the page. */
  id: string
  rows: AttrRow[]
  attributes: string[]
  onChange: (rows: AttrRow[]) => void
}) {
  const set = (i: number, patch: Partial<AttrRow>) =>
    onChange(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)))
  return (
    <div className="attr-rows">
      {rows.map((r, i) => (
        <div className="condition-row" key={i}>
          <input
            aria-label={`属性 ${i + 1} 名称`}
            placeholder="属性名，如 area"
            list={`${id}-attributes`}
            value={r.name}
            onChange={(e) => set(i, { name: e.target.value })}
          />
          <input
            aria-label={`属性 ${i + 1} 取值`}
            placeholder="取值，多个用顿号或逗号分隔"
            value={r.values}
            onChange={(e) => set(i, { values: e.target.value })}
          />
          <button
            type="button"
            className="link"
            aria-label={`删除属性 ${i + 1}`}
            onClick={() => onChange(rows.filter((_, j) => j !== i))}
          >
            删除
          </button>
        </div>
      ))}
      <datalist id={`${id}-attributes`}>
        {attributes.map((a) => (
          <option key={a} value={a} />
        ))}
      </datalist>
      <button type="button" onClick={() => onChange([...rows, { name: '', values: '' }])}>
        添加属性
      </button>
    </div>
  )
}

/** A clearance select; "不授予" leaves it to other sources. */
export function ClearanceSelect({
  id,
  value,
  onChange,
}: {
  id: string
  value: number | null
  onChange: (v: number | null) => void
}) {
  return (
    <select
      id={id}
      value={value === null ? '' : String(value)}
      onChange={(e) => onChange(e.target.value === '' ? null : Number(e.target.value))}
    >
      <option value="">不授予</option>
      <option value="0">0 · 公开</option>
      <option value="1">1 · 内部</option>
      <option value="2">2 · 敏感</option>
      <option value="3">3 · 机密</option>
    </select>
  )
}
