import '../styles/impact.css'

export function GraphRelations({
  upstream,
  downstream,
  describe,
  select,
}: {
  upstream: Set<string>
  downstream: Set<string>
  describe: (id: string) => string
  select: (id: string) => void
}) {
  function related(label: string, ids: Set<string>) {
    return (
      <div className="bi-network-related" role="group" aria-label={label}>
        <strong className="bi-num">
          {label}（{ids.size}）
        </strong>
        {ids.size === 0 && <span className="muted">本图中无{label}</span>}
        {[...ids].map((id) => {
          return (
            <button type="button" key={id} onClick={() => select(id)}>
              {describe(id)}
            </button>
          )
        })}
      </div>
    )
  }
  return (
    <div className="bi-network-info">
      {related('上游来源', upstream)}
      {related('下游影响', downstream)}
    </div>
  )
}
