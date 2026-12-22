/** A list of chosen keys with a select to add more. */
export function PickList({
  label,
  values,
  options,
  onChange,
}: {
  label: string
  values: string[]
  options: { key: string; name: string }[]
  onChange: (values: string[]) => void
}) {
  const name = (k: string) => options.find((o) => o.key === k)?.name ?? k
  const free = options.filter((o) => !values.includes(o.key))
  return (
    <div className="field">
      <span className="label" id={`pick-${label}`}>
        {label}
      </span>
      <div className="row chips" role="group" aria-labelledby={`pick-${label}`}>
        {values.map((v) => (
          <span className="chip" key={v}>
            {name(v)}
            <button
              type="button"
              aria-label={`移除${label}${name(v)}`}
              onClick={() => onChange(values.filter((x) => x !== v))}
            >
              ×
            </button>
          </span>
        ))}
        <select
          aria-label={`添加${label}`}
          value=""
          onChange={(e) => {
            if (e.target.value) onChange([...values, e.target.value])
          }}
        >
          <option value="">+ 添加{label}</option>
          {free.map((o) => (
            <option key={o.key} value={o.key}>
              {o.name}
            </option>
          ))}
        </select>
      </div>
    </div>
  )
}
