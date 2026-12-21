import { useState } from 'react'
import type { AnalysisLayout, Calculation, FieldPanel } from '../../lib/analysis'
import { BiSelect } from '../ui'
import { Field } from '../Field'

const ops: Record<string, string> = {
  sum: '求和',
  avg: '平均值',
  min: '最小值',
  max: '最大值',
  count: '非空计数',
  running: '累计求和',
  moving: '移动平均',
  lag: '上一行',
  rank: '降序排名',
  share: '组内占比',
  fixed: '固定粒度（LOD）',
}
export function Calculations({
  layout,
  fields,
  change,
}: {
  layout: AnalysisLayout
  fields: FieldPanel
  change: (l: AnalysisLayout) => void
}) {
  const [draft, setDraft] = useState<Calculation | null>(null)
  const [index, setIndex] = useState(-1)
  const items = layout.calculations ?? []
  const dimensions = [
    ...layout.rows,
    ...(layout.column ? [layout.column] : []),
    ...(layout.time.grain ? ['period'] : []),
  ]
  const name = (key: string) =>
    key === 'period'
      ? '时间'
      : (fields.metrics.find((m) => m.key === key)?.name ??
        fields.dimensions.find((d) => d.key === key)?.name ??
        key)
  const save = (c: Calculation) => {
    const next = [...items]
    next[index < 0 ? next.length : index] = { ...c, label: c.label.trim() }
    change({ ...layout, calculations: next })
    setDraft(null)
  }
  if (!layout.metrics.length) return null
  return (
    <section aria-label="分析计算字段" className="flex min-w-0 flex-col gap-2 text-sm">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h4 className="font-semibold">分析计算字段</h4>
        <button
          type="button"
          className="bi-link-btn"
          disabled={items.length >= 10 || !!draft}
          onClick={() => {
            setIndex(-1)
            setDraft({
              label: '',
              op: 'running',
              metric: layout.metrics[0] ?? '',
              by: [],
              window: 3,
            })
          }}
        >
          新增计算字段
        </button>
      </div>
      {items.map((c, i) => (
        <div key={i} className="bi-inline-row flex-wrap">
          <strong>{c.label}</strong>
          <span className="text-xs text-muted">
            {name(c.metric)} · {ops[c.op]} · {c.by.map(name).join(' / ') || '全部'}
          </span>
          <button
            type="button"
            disabled={!!draft}
            onClick={() => {
              setDraft(c)
              setIndex(i)
            }}
          >
            修改
          </button>
          <button
            type="button"
            disabled={!!draft}
            onClick={() => change({ ...layout, calculations: items.filter((_, n) => n !== i) })}
          >
            移除
          </button>
        </div>
      ))}
      {draft && (
        <fieldset className="flex min-w-0 flex-col gap-3 rounded-xl border border-border p-3">
          <legend>计算设置</legend>
          <div className="bi-form-grid-3">
            <Field label="计算字段名称">
              {(id) => (
                <input
                  id={id}
                  className="bi-input"
                  maxLength={60}
                  value={draft.label}
                  onChange={(e) => setDraft({ ...draft, label: e.target.value })}
                />
              )}
            </Field>
            <Field label="基础指标">
              {(id) => (
                <BiSelect
                  id={id}
                  value={draft.metric}
                  onChange={(e) => setDraft({ ...draft, metric: e.target.value })}
                >
                  {layout.metrics.map((k) => (
                    <option key={k} value={k}>
                      {name(k)}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            <Field label="计算函数">
              {(id) => (
                <BiSelect
                  id={id}
                  value={draft.op}
                  onChange={(e) => setDraft({ ...draft, op: e.target.value })}
                >
                  {Object.entries(ops).map(([k, v]) => (
                    <option key={k} value={k}>
                      {v}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
          </div>
          {draft.op === 'moving' && (
            <Field label="窗口长度（行）">
              {(id) => (
                <input
                  className="bi-input"
                  id={id}
                  min={1}
                  max={100}
                  type="number"
                  value={draft.window}
                  onChange={(e) => setDraft({ ...draft, window: Number(e.target.value) })}
                />
              )}
            </Field>
          )}
          <div className="bi-choice-group flex-wrap">
            <span>{draft.op === 'fixed' ? '固定维度' : '分组依据'}</span>
            {dimensions.map((k) => (
              <label key={k} className="bi-choice">
                <input
                  type="checkbox"
                  checked={draft.by.includes(k)}
                  onChange={(e) =>
                    setDraft({
                      ...draft,
                      by: e.target.checked ? [...draft.by, k] : draft.by.filter((x) => x !== k),
                    })
                  }
                />
                {name(k)}
              </label>
            ))}
          </div>
          <p className="text-xs text-muted">
            {draft.op === 'fixed'
              ? '在当前筛选范围按固定维度重新取数，留空使用全局口径。'
              : '按当前查询排序和前 N 条计算，未选分组时对全部返回行计算。'}
          </p>
          <div className="bi-inline-row">
            <button
              type="button"
              className="primary"
              disabled={
                !draft.label.trim() ||
                !layout.metrics.includes(draft.metric) ||
                items.some((x, i) => i !== index && x.label === draft.label.trim())
              }
              onClick={() => save(draft)}
            >
              应用字段
            </button>
            <button type="button" onClick={() => setDraft(null)}>
              取消
            </button>
          </div>
        </fieldset>
      )}
      {items.length > 0 && (
        <p className="text-xs text-muted">
          计算结果显示在明细和交叉表中，随分析保存和导出。含计算字段时不支持添加到看板。
        </p>
      )}
    </section>
  )
}
