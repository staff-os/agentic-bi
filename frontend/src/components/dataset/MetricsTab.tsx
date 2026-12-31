import { useState } from 'react'
import { api } from '../../lib/api'
import {
  ADDITIVITY_LABEL,
  AGG_LABEL,
  FORMAT_LABEL,
  OP_LABEL,
  emptyMetric,
  formula,
  inferAdditivity,
  issuesFor,
  parseList,
  removeMetric,
  upsertMetric,
  validateMetric,
  withOperator,
  type AggFunction,
  type AggSpec,
  type DatasetSpec,
  type FilterSpec,
  type MetricErrors,
  type MetricSpec,
  type Polarity,
} from '../../lib/dataset'
import { formatCell } from '../../lib/format'
import type { QueryResult } from '../../lib/types'
import { Field } from '../Field'
import type { EditorContext } from './DatasetEditor'

export function MetricsTab({ ctx }: { ctx: EditorContext }) {
  const { draft, setDraft, readOnly } = ctx
  const [editing, setEditing] = useState<{ metric: MetricSpec; original: string | null } | null>(
    null,
  )
  const published = new Set(ctx.view.publishedMetrics)
  if (editing) {
    return (
      <MetricForm
        ctx={ctx}
        initial={editing.metric}
        original={editing.original}
        fixed={editing.original !== null && published.has(editing.original)}
        onCancel={() => setEditing(null)}
        onSave={(m) => {
          setDraft(upsertMetric(draft, m, editing.original))
          setEditing(null)
        }}
      />
    )
  }
  return (
    <div className="metrics-tab">
      <div className="page-head">
        <p className="muted">
          指标是问数直接使用的业务口径。发布后，指标的计算方式固定为口径
          v1；之后修改计算方式需要在「口径治理」中新建口径版本并经过评审，避免历史报表悄悄变化。
        </p>
        {!readOnly && (
          <button
            type="button"
            className="primary"
            onClick={() => setEditing({ metric: emptyMetric(), original: null })}
          >
            新建指标
          </button>
        )}
      </div>
      {draft.metrics.length === 0 && (
        <p className="empty">
          还没有指标。没有指标的数据集发布后只能用于明细查询，问数无法直接回答。
        </p>
      )}
      {draft.metrics.length > 0 && (
        <table aria-label="指标" className="grid">
          <thead>
            <tr>
              <th scope="col">指标</th>
              <th scope="col">计算方式</th>
              <th scope="col">状态</th>
              {!readOnly && <th scope="col">操作</th>}
            </tr>
          </thead>
          <tbody>
            {draft.metrics.map((m) => {
              const problems = issuesFor(ctx.issues, `metric:${m.key}`)
              return (
                <tr key={m.key}>
                  <td>
                    {m.name}
                    <div className="muted mono">{m.key}</div>
                  </td>
                  <td>
                    <span className="mono">{formula(m, draft.fields)}</span>
                    {problems.map((p, n) => (
                      <div key={n} className={p.level === 'error' ? 'error' : 'warn'}>
                        {p.message}
                      </div>
                    ))}
                  </td>
                  <td>{published.has(m.key) ? '已发布 · 口径 v1' : '草稿'}</td>
                  {!readOnly && (
                    <td>
                      <div className="row-actions">
                        <button
                          type="button"
                          onClick={() => setEditing({ metric: m, original: m.key })}
                        >
                          编辑
                        </button>
                        <button
                          type="button"
                          className="danger"
                          aria-label={`删除指标 ${m.name}`}
                          onClick={() => setDraft(removeMetric(draft, m.key))}
                        >
                          删除
                        </button>
                      </div>
                    </td>
                  )}
                </tr>
              )
            })}
          </tbody>
        </table>
      )}
    </div>
  )
}

function AggInputs({
  label,
  value,
  draft,
  disabled,
  onChange,
}: {
  label: string
  value: AggSpec
  draft: DatasetSpec
  disabled: boolean
  onChange: (a: AggSpec) => void
}) {
  const needsMeasure = ['SUM', 'AVG', 'MIN', 'MAX'].includes(value.function)
  const fields = draft.fields.filter((f) => (needsMeasure ? f.role === 'MEASURE' : true))
  return (
    <div className="row">
      <Field label={`${label}聚合方式`}>
        {(id) => (
          <select
            id={id}
            disabled={disabled}
            value={value.function}
            onChange={(e) => onChange({ ...value, function: e.target.value as AggFunction })}
          >
            {(Object.keys(AGG_LABEL) as AggFunction[]).map((f) => (
              <option key={f} value={f}>
                {AGG_LABEL[f]}
              </option>
            ))}
          </select>
        )}
      </Field>
      <Field label={`${label}统计字段`}>
        {(id) => (
          <select
            id={id}
            disabled={disabled}
            value={value.field}
            onChange={(e) => onChange({ ...value, field: e.target.value })}
          >
            <option value="">选择字段</option>
            {fields.map((f) => (
              <option key={f.key} value={f.key}>
                {f.name}（{f.calc ? '计算字段' : f.column}）
              </option>
            ))}
          </select>
        )}
      </Field>
    </div>
  )
}

function MetricForm({
  ctx,
  initial,
  original,
  fixed,
  onCancel,
  onSave,
}: {
  ctx: EditorContext
  initial: MetricSpec
  original: string | null
  fixed: boolean
  onCancel: () => void
  onSave: (m: MetricSpec) => void
}) {
  const { draft } = ctx
  const [m, setM] = useState<MetricSpec>(initial)
  const [ratio, setRatio] = useState(initial.numerator !== null)
  const [additivityTouched, setAdditivityTouched] = useState(original !== null)
  const [errors, setErrors] = useState<MetricErrors>({})
  const [trial, setTrial] = useState<QueryResult | null>(null)
  const [trialError, setTrialError] = useState<string | null>(null)
  const [trying, setTrying] = useState(false)

  const update = (patch: Partial<MetricSpec>) =>
    setM((cur) => {
      const next = { ...cur, ...patch }
      // 本次明确选择优先，避免首次选择半可加时被旧状态重新推断为可加。
      return additivityTouched || patch.additivity !== undefined
        ? next
        : { ...next, additivity: inferAdditivity(next) }
    })
  const current = (): MetricSpec =>
    ratio
      ? {
          ...m,
          aggregation: null,
          numerator: m.numerator ?? { function: 'SUM', field: '' },
          denominator: m.denominator ?? { function: 'SUM', field: '' },
        }
      : {
          ...m,
          aggregation: m.aggregation ?? { function: 'SUM', field: '' },
          numerator: null,
          denominator: null,
        }
  const check = () => {
    const metric = current()
    const e = validateMetric(metric, draft, ctx.options.metrics, original)
    setErrors(e)
    return Object.keys(e).length === 0 ? metric : null
  }
  const runTrial = () => {
    const metric = check()
    if (!metric) return
    setTrying(true)
    setTrialError(null)
    api.datasets
      .trial(ctx.datasetKey, upsertMetric(draft, metric, original), metric.key)
      .then(setTrial, (e: Error) => setTrialError(e.message))
      .finally(() => setTrying(false))
  }
  const setFilter = (i: number, patch: Partial<FilterSpec>) =>
    update({ filters: m.filters.map((f, n) => (n === i ? { ...f, ...patch } : f)) })
  const cur = current()
  return (
    <form
      aria-label={original ? `编辑指标 ${initial.name}` : '新建指标'}
      className="metric-form"
      onSubmit={(e) => {
        e.preventDefault()
        const metric = check()
        if (metric) onSave(metric)
      }}
    >
      <h3>{original ? `编辑指标 ${initial.name}` : '新建指标'}</h3>
      {fixed && (
        <p className="note">
          这个指标已发布，计算方式（聚合、字段、条件）已固定为口径
          v1。修改计算方式请到「口径治理」新建口径版本；这里只能修改名称、同义词、描述和展示设置。
        </p>
      )}
      <fieldset>
        <legend>基本信息</legend>
        <div className="row">
          <Field label="名称" error={errors.name}>
            {(id, d) => (
              <input
                id={id}
                aria-describedby={d}
                value={m.name}
                onChange={(e) => update({ name: e.target.value })}
              />
            )}
          </Field>
          <Field
            label="标识"
            error={errors.key}
            hint={original ? '发布后不可修改' : '小写字母、数字、下划线'}
          >
            {(id, d) => (
              <input
                id={id}
                aria-describedby={d}
                className="mono"
                disabled={original !== null && fixed}
                value={m.key}
                onChange={(e) => update({ key: e.target.value })}
              />
            )}
          </Field>
        </div>
        <div className="row">
          <Field label="同义词" hint="用逗号分隔，问数时也能识别">
            {(id, d) => (
              <input
                id={id}
                aria-describedby={d}
                defaultValue={m.synonyms.join('，')}
                onBlur={(e) => update({ synonyms: parseList(e.target.value) })}
              />
            )}
          </Field>
          <Field label="描述">
            {(id) => (
              <input
                id={id}
                value={m.description}
                onChange={(e) => update({ description: e.target.value })}
              />
            )}
          </Field>
        </div>
      </fieldset>
      <fieldset disabled={fixed}>
        <legend>计算方式</legend>
        <div className="bi-choice-group mb-3" role="radiogroup" aria-label="计算方式">
          <label className="bi-choice">
            <input
              type="radio"
              name="metric-kind"
              checked={!ratio}
              onChange={() => setRatio(false)}
            />
            <span>聚合</span>
          </label>
          <label className="bi-choice">
            <input
              type="radio"
              name="metric-kind"
              checked={ratio}
              onChange={() => setRatio(true)}
            />
            <span>比率（分子 / 分母）</span>
          </label>
        </div>
        {!ratio && cur.aggregation && (
          <AggInputs
            label=""
            value={cur.aggregation}
            draft={draft}
            disabled={fixed}
            onChange={(a) => update({ aggregation: a })}
          />
        )}
        {ratio && cur.numerator && cur.denominator && (
          <>
            <AggInputs
              label="分子"
              value={cur.numerator}
              draft={draft}
              disabled={fixed}
              onChange={(a) => update({ numerator: a })}
            />
            <AggInputs
              label="分母"
              value={cur.denominator}
              draft={draft}
              disabled={fixed}
              onChange={(a) => update({ denominator: a })}
            />
          </>
        )}
        {(errors.aggregation || errors.ratio) && (
          <p className="error">{errors.aggregation ?? errors.ratio}</p>
        )}
        <div className="metric-subblock">
          <div className="metric-subblock-head">
            <h4>口径条件</h4>
            <button
              type="button"
              className="bi-link-btn text-xs"
              onClick={() =>
                update({ filters: [...m.filters, { field: '', op: 'eq', values: [] }] })
              }
            >
              + 添加条件
            </button>
          </div>
          <p className="muted small m-0">
            只统计满足条件的行，例如“是否测试账号 等于 0”。多个条件同时满足。
          </p>
          {m.filters.map((f, i) => (
            <div className="bi-inline-row" key={i}>
              <select
                aria-label={`条件 ${i + 1} 字段`}
                value={f.field}
                onChange={(e) => setFilter(i, { field: e.target.value })}
              >
                <option value="">字段</option>
                {draft.fields.map((x) => (
                  <option key={x.key} value={x.key}>
                    {x.name}
                  </option>
                ))}
              </select>
              <select
                aria-label={`条件 ${i + 1} 运算符`}
                value={f.op}
                onChange={(e) => setFilter(i, withOperator(f, e.target.value))}
              >
                {Object.entries(OP_LABEL).map(([op, label]) => (
                  <option key={op} value={op}>
                    {label}
                  </option>
                ))}
              </select>
              <input
                key={f.op === 'is_null' ? 'none' : 'values'}
                aria-label={`条件 ${i + 1} 取值`}
                className="min-w-[160px] flex-1"
                placeholder="多个取值用逗号分隔"
                disabled={f.op === 'is_null'}
                defaultValue={f.values.join('，')}
                onBlur={(e) => setFilter(i, { values: parseList(e.target.value) })}
              />
              <button
                type="button"
                className="bi-link-btn text-xs"
                onClick={() => update({ filters: m.filters.filter((_, n) => n !== i) })}
              >
                删除
              </button>
            </div>
          ))}
          {errors.filters && <p className="error m-0">{errors.filters}</p>}
        </div>
        <Field label="可加性" hint="决定按维度汇总时能否直接相加">
          {(id, d) => (
            <select
              id={id}
              aria-describedby={d}
              value={m.additivity}
              onChange={(e) => {
                setAdditivityTouched(true)
                update({ additivity: e.target.value as MetricSpec['additivity'] })
              }}
            >
              {Object.entries(ADDITIVITY_LABEL).map(([k, label]) => (
                <option key={k} value={k}>
                  {label}
                </option>
              ))}
            </select>
          )}
        </Field>
      </fieldset>
      <fieldset>
        <legend>展示</legend>
        <div className="row">
          <Field label="单位">
            {(id) => (
              <input
                id={id}
                placeholder="如：元、次、%"
                value={m.unit}
                onChange={(e) => update({ unit: e.target.value })}
              />
            )}
          </Field>
          <Field label="格式">
            {(id) => (
              <select id={id} value={m.format} onChange={(e) => update({ format: e.target.value })}>
                {Object.entries(FORMAT_LABEL).map(([k, label]) => (
                  <option key={k} value={k}>
                    {label}
                  </option>
                ))}
              </select>
            )}
          </Field>
          <Field label="方向">
            {(id) => (
              <select
                id={id}
                value={m.polarity}
                onChange={(e) => update({ polarity: e.target.value as Polarity })}
              >
                <option value="HIGHER_BETTER">越大越好</option>
                <option value="LOWER_BETTER">越小越好</option>
                <option value="NEUTRAL">中性</option>
              </select>
            )}
          </Field>
        </div>
      </fieldset>
      <p className="metric-formula-bar">
        计算方式：<span className="mono">{formula(cur, draft.fields)}</span>
      </p>
      <div className="actions">
        <button type="submit" className="primary">
          确定
        </button>
        <button type="button" disabled={trying} onClick={runTrial}>
          {trying ? '试算中…' : '试算最近 7 天'}
        </button>
        <button type="button" onClick={onCancel}>
          取消
        </button>
      </div>
      {trialError && (
        <p role="alert" className="error">
          {trialError}
        </p>
      )}
      {trial && <TrialResult result={trial} />}
    </form>
  )
}

function TrialResult({ result }: { result: QueryResult & { sql?: string } }) {
  return (
    <section className="trial" aria-label="试算结果">
      <h4>试算结果</h4>
      {result.rows.length === 0 ? (
        <p className="empty">最近 7 天没有数据。请确认主时间字段和口径条件。</p>
      ) : (
        <table className="grid" aria-label="试算数据">
          <thead>
            <tr>
              {result.columns.map((c) => (
                <th scope="col" key={c.name}>
                  {c.label}
                </th>
              ))}
            </tr>
          </thead>
          <tbody>
            {result.rows.map((r, i) => (
              <tr key={i}>
                {result.columns.map((c) => (
                  <td key={c.name}>{formatCell(r[c.name], c)}</td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {result.sql && (
        <details>
          <summary>生成的 SQL</summary>
          <pre className="mono">{result.sql}</pre>
        </details>
      )}
    </section>
  )
}
