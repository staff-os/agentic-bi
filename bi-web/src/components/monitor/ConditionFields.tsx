import {
  ANOMALY_DIRECTION_LABEL,
  ANOMALY_HISTORY,
  COMPARES,
  COMPARE_LABEL,
  CONDITION_KIND_LABEL,
  DIRECTION_LABEL,
  MATCH_LABEL,
  MAX_CONDITIONS,
  OP_LABEL,
  addCondition,
  conditionLabel,
  removeCondition,
  setCondition,
  type AlertForm,
  type Compare,
  type ConditionForm,
  type Direction,
  type Match,
  type ThresholdOp,
} from '../../lib/monitor'

/** 条件: up to five conditions and whether all of them or any one must hold. */
export function ConditionFields({
  form,
  metric,
  onChange,
}: {
  form: AlertForm
  metric?: { name: string; unit?: string | null }
  onChange: (next: AlertForm) => void
}) {
  const many = form.conditions.length > 1
  return (
    <fieldset>
      <legend>条件</legend>
      {many && (
        <div className="target-row" role="radiogroup" aria-label="条件关系">
          {(Object.keys(MATCH_LABEL) as Match[]).map((m) => (
            <label className="bi-choice" key={m}>
              <input
                type="radio"
                name="match"
                checked={form.match === m}
                onChange={() => onChange({ ...form, match: m })}
              />
              {MATCH_LABEL[m]}
            </label>
          ))}
        </div>
      )}
      {form.conditions.map((c, i) => (
        // Conditions have no identity of their own; every field is controlled.
        <div className="target-row" role="group" aria-label={`条件 ${i + 1}`} key={i}>
          <Fields
            value={c}
            grain={form.grain}
            unit={metric?.unit}
            onChange={(patch) => onChange(setCondition(form, i, patch))}
          />
          {many && (
            <button
              type="button"
              className="link"
              aria-label={`移除条件 ${i + 1}`}
              onClick={() => onChange(removeCondition(form, i))}
            >
              ✕
            </button>
          )}
        </div>
      ))}
      <div className="target-row">
        <button
          type="button"
          className="link"
          disabled={form.conditions.length >= MAX_CONDITIONS}
          onClick={() => onChange(addCondition(form))}
        >
          + 添加判断条件
        </button>
        {form.conditions.length >= MAX_CONDITIONS && (
          <span className="muted small">最多 {MAX_CONDITIONS} 个</span>
        )}
      </div>
      <p className="muted small">条件：{conditionLabel(form, metric?.name ?? '指标')}</p>
      {form.conditions.some((c) => c.kind === 'anomaly') && (
        <p className="muted small">
          异常波动与指标自身的历史比较，超出正常区间时满足。至少需要{ANOMALY_HISTORY[form.grain]}
          的数据，不足时不触发，并在运行记录中说明。
        </p>
      )}
    </fieldset>
  )
}

function Fields({
  value,
  grain,
  unit,
  onChange,
}: {
  value: ConditionForm
  grain: AlertForm['grain']
  unit?: string | null
  onChange: (patch: Partial<ConditionForm>) => void
}) {
  const directions = value.kind === 'anomaly' ? ANOMALY_DIRECTION_LABEL : DIRECTION_LABEL
  return (
    <>
      <select
        aria-label="条件类型"
        value={value.kind}
        onChange={(e) => onChange({ kind: e.target.value as ConditionForm['kind'] })}
      >
        {(Object.keys(CONDITION_KIND_LABEL) as ConditionForm['kind'][]).map((k) => (
          <option key={k} value={k}>
            {CONDITION_KIND_LABEL[k]}
          </option>
        ))}
      </select>
      {value.kind === 'change' && (
        <select
          aria-label="对比"
          value={value.compare}
          onChange={(e) => onChange({ compare: e.target.value as Compare })}
        >
          {COMPARES[grain].map((c) => (
            <option key={c} value={c}>
              {COMPARE_LABEL[c]}
            </option>
          ))}
        </select>
      )}
      {value.kind !== 'threshold' && (
        <select
          aria-label="方向"
          value={value.direction}
          onChange={(e) => onChange({ direction: e.target.value as Direction })}
        >
          {(Object.keys(directions) as Direction[]).map((d) => (
            <option key={d} value={d}>
              {directions[d]}
            </option>
          ))}
        </select>
      )}
      {value.kind === 'change' && (
        <label className="inline">
          超过
          <input
            aria-label="变化幅度"
            inputMode="decimal"
            className="short"
            value={value.percent}
            onChange={(e) => onChange({ percent: e.target.value })}
          />
          %
        </label>
      )}
      {value.kind === 'threshold' && (
        <>
          <select
            aria-label="比较"
            value={value.op}
            onChange={(e) => onChange({ op: e.target.value as ThresholdOp })}
          >
            {(Object.keys(OP_LABEL) as ThresholdOp[]).map((o) => (
              <option key={o} value={o}>
                {OP_LABEL[o]}
              </option>
            ))}
          </select>
          <input
            aria-label="阈值"
            inputMode="decimal"
            value={value.value}
            onChange={(e) => onChange({ value: e.target.value })}
          />
          {unit && <span className="muted">{unit}</span>}
        </>
      )}
    </>
  )
}
