import { percent, replaySummary, value, weekLabel, type Replay } from '../../lib/metrics'

/** A test run: weekly values under the current and the new caliber, and last week split. */
export function ReplayTable({
  replay,
  format,
  unit,
  beforeLabel,
  afterLabel,
  dimensionName,
}: {
  replay: Replay
  format: string
  unit: string
  beforeLabel: string
  afterLabel: string
  dimensionName?: string
}) {
  const fresh = replay.weeks.every((w) => w.before === null)
  return (
    <div className="replay">
      <p>
        <strong>{replaySummary(replay)}</strong>
        <span className="muted small"> · 按 {replay.by} 的数据权限计算</span>
      </p>
      <table className="grid compact" aria-label="试算对比">
        <thead>
          <tr>
            <th scope="col">周</th>
            {!fresh && <th scope="col">{beforeLabel}</th>}
            <th scope="col">{afterLabel}</th>
            {!fresh && <th scope="col">差异</th>}
          </tr>
        </thead>
        <tbody>
          {replay.weeks.map((w) => (
            <tr key={w.label}>
              <td>{weekLabel(w.label)}</td>
              {!fresh && <td className="num">{value(w.before, format, unit)}</td>}
              <td className="num">{value(w.after, format, unit)}</td>
              {!fresh && <td className="num">{percent(w.change)}</td>}
            </tr>
          ))}
        </tbody>
      </table>
      {replay.dimension && replay.breakdown.length > 0 && (
        <>
          <h4>上周按{dimensionName ?? replay.dimension}</h4>
          <table className="grid compact" aria-label={`上周按${dimensionName ?? replay.dimension}`}>
            <thead>
              <tr>
                <th scope="col">{dimensionName ?? replay.dimension}</th>
                {!fresh && <th scope="col">{beforeLabel}</th>}
                <th scope="col">{afterLabel}</th>
                {!fresh && <th scope="col">差异</th>}
              </tr>
            </thead>
            <tbody>
              {replay.breakdown.map((r) => (
                <tr key={r.label}>
                  <td>{r.label}</td>
                  {!fresh && <td className="num">{value(r.before, format, unit)}</td>}
                  <td className="num">{value(r.after, format, unit)}</td>
                  {!fresh && <td className="num">{percent(r.change)}</td>}
                </tr>
              ))}
            </tbody>
          </table>
        </>
      )}
    </div>
  )
}
