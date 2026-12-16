import { WAIT_HOURS, type Readiness } from '../../lib/freshness'

/** 数据就绪: whether a scheduled send waits for its data, for how long, and what happens then. */
export function ReadinessFields({
  value,
  onChange,
}: {
  value: Readiness
  onChange: (next: Readiness) => void
}) {
  return (
    <fieldset>
      <legend>数据就绪</legend>
      <label className="check">
        <input
          type="checkbox"
          checked={value.wait}
          onChange={(e) => onChange({ ...value, wait: e.target.checked })}
        />
        数据未按时更新时等待
      </label>
      {value.wait && (
        <div className="rule-row">
          <label>
            最长等待
            <select
              aria-label="最长等待"
              value={value.maxHours}
              onChange={(e) => onChange({ ...value, maxHours: Number(e.target.value) })}
            >
              {WAIT_HOURS.map((h) => (
                <option key={h} value={h}>
                  {h} 小时
                </option>
              ))}
            </select>
          </label>
          <label>
            超时后
            <select
              aria-label="超时后"
              value={value.onTimeout}
              onChange={(e) =>
                onChange({ ...value, onTimeout: e.target.value === 'skip' ? 'skip' : 'send' })
              }
            >
              <option value="send">仍发送并注明数据可能未更新</option>
              <option value="skip">跳过本次</option>
            </select>
          </label>
        </div>
      )}
      <p className="muted small">
        按数据集声明的更新时效判断；数据更新后立即发送。手动「立即发送」不等待。
      </p>
    </fieldset>
  )
}
