import { useEffect, useId, useState } from 'react'
import { BiDialog } from '../ui'
import { describeCalculation } from '../../lib/analysis'
import { DAY_LABEL } from '../../lib/holidays'
import { api } from '../../lib/api'
import {
  COMPARE_LABEL,
  GRAIN_LABEL,
  HEIGHTS,
  KIND_LABEL,
  TIME_OPTIONS,
  WIDTHS,
  chartView,
  defaultLayout,
  emptyForm,
  formError,
  formToWidget,
  widgetToForm,
  type DashboardSummary,
  type DashboardView,
  type DataView,
  type Height,
  pivotColumnOf,
  type Widget,
  type WidgetForm,
  type WidgetKind,
} from '../../lib/dashboard'
import { targetNote } from '../../lib/dashboardJump'
import type { Catalog } from '../../lib/types'
import { resultTime } from '../../lib/queryTime'
import { Chart } from '../Chart'
import { PivotTable } from '../PivotTable'
import { ResultTable } from '../ResultTable'
import { RowLimit } from './WidgetCard'

const KINDS: WidgetKind[] = ['bar', 'line', 'kpi', 'table', 'pivot', 'text']

/** Adds or edits a widget: a form on the left, live data on the right. */
export function WidgetDialog({
  catalog,
  dashboardId,
  initial,
  id,
  onSave,
  onClose,
}: {
  catalog: Catalog
  dashboardId: string
  initial: Widget | null
  id: string
  onSave: (w: Widget) => void
  onClose: () => void
}) {
  const formId = useId()
  const [form, setForm] = useState<WidgetForm>(() =>
    initial ? widgetToForm(initial) : emptyForm('bar'),
  )
  const [question, setQuestion] = useState('')
  const [asking, setAsking] = useState(false)
  const [clarify, setClarify] = useState<{ text: string; options: string[] } | null>(null)
  const [loaded, setLoaded] = useState<{
    key: string
    data: DataView | null
    error: string | null
  }>({ key: '', data: null, error: null })
  const [submitted, setSubmitted] = useState(false)

  const problem = formError(form)
  const widget = problem ? null : formToWidget(form, id)
  const key = widget && widget.kind !== 'text' ? JSON.stringify(widget) : ''

  // Preview the data whenever the query changes (debounced).
  useEffect(() => {
    if (!key) return
    let live = true
    const timer = setTimeout(() => {
      api.dashboards.preview(JSON.parse(key) as Widget).then(
        (d) => {
          if (live) setLoaded({ key, data: d, error: null })
        },
        (e: Error) => {
          if (live) setLoaded({ key, data: null, error: e.message })
        },
      )
    }, 300)
    return () => {
      live = false
      clearTimeout(timer)
    }
  }, [key])
  const preview = key && loaded.key === key ? loaded.data : null
  const previewError = key && loaded.key === key ? loaded.error : null
  const previewing = Boolean(key) && loaded.key !== key

  const set = (patch: Partial<WidgetForm>) => setForm((f) => ({ ...f, ...patch }))
  const setKind = (kind: WidgetKind) =>
    setForm((f) => ({
      ...f,
      kind,
      layout: initial ? f.layout : defaultLayout(kind),
      grain: kind === 'line' && !f.grain ? 'week' : f.grain,
      // 交叉表默认取 1000 个分组，不与其他类型共用行数。
      limit: kind === f.kind || (kind !== 'pivot' && f.kind !== 'pivot') ? f.limit : '',
    }))

  const generate = async (text: string) => {
    if (!text.trim()) return
    setAsking(true)
    setClarify(null)
    try {
      const r = await api.dashboards.fromQuestion(text)
      if (r.widget) {
        const next = widgetToForm(r.widget)
        setForm({ ...next, layout: defaultLayout(next.kind) })
      } else {
        setClarify({ text: r.clarify ?? '没能理解这个问题', options: r.options })
      }
    } catch (e) {
      setClarify({ text: (e as Error).message, options: [] })
    }
    setAsking(false)
  }

  const metricName = (k: string) => catalog.metrics.find((m) => m.key === k)?.name ?? k
  const dimension = (k: string) => catalog.dimensions.find((d) => d.key === k)
  const isData = form.kind !== 'text'
  const source = form.source
  const preserved = form.preserved
  const followToggle =
    form.time === 'auto' ? (
      <p className="muted small">自动范围按组件计算，不跟随看板时间筛选。</p>
    ) : (
      <label className="check">
        <input
          type="checkbox"
          checked={form.followTime}
          onChange={(e) => set({ followTime: e.target.checked })}
        />
        跟随看板时间筛选
      </label>
    )
  const linkToggle = (
    <label className="check">
      <input
        type="checkbox"
        checked={form.linkage}
        onChange={(e) => set({ linkage: e.target.checked })}
      />
      点击联动其他组件
    </label>
  )

  const pivotToggles = form.kind === 'pivot' && (
    <>
      <label className="check">
        <input
          type="checkbox"
          checked={form.pivotTotal}
          onChange={(e) => set({ pivotTotal: e.target.checked })}
        />
        显示小计和合计
      </label>
      <label className="check">
        <input
          type="checkbox"
          checked={form.pivotFlipped}
          onChange={(e) => set({ pivotFlipped: e.target.checked })}
        />
        行列转置
      </label>
    </>
  )

  return (
    <BiDialog
      title={initial ? '编辑组件' : '添加组件'}
      className="bi-dialog-form widget-dialog"
      onClose={onClose}
      action={{
        label: initial ? '保存组件' : '添加',
        form: formId,
        disabled: submitted && !!problem,
        error: submitted || form.metrics.length > 0 || !isData ? problem : null,
      }}
    >
      <div className="widget-dialog-layout">
        <form
          id={formId}
          onSubmit={(e) => {
            e.preventDefault()
            setSubmitted(true)
            if (widget) onSave(widget)
          }}
        >
          {!initial && (
            <div className="field">
              <label htmlFor="wd-question">用一句话描述</label>
              <div className="row">
                <input
                  id="wd-question"
                  placeholder="例如：近8周各渠道的GMV趋势"
                  value={question}
                  onChange={(e) => setQuestion(e.target.value)}
                  onKeyDown={(e) => {
                    if (e.key === 'Enter') {
                      e.preventDefault()
                      void generate(question)
                    }
                  }}
                />
                <button type="button" disabled={asking} onClick={() => void generate(question)}>
                  {asking ? '生成中…' : '生成'}
                </button>
              </div>
              {clarify && (
                <div className="notice" role="status">
                  <p>{clarify.text}</p>
                  {clarify.options.map((o) => (
                    <button
                      type="button"
                      key={o}
                      className="link"
                      onClick={() => {
                        setQuestion(o)
                        void generate(o)
                      }}
                    >
                      {o}
                    </button>
                  ))}
                </div>
              )}
            </div>
          )}
          {source && (
            <fieldset>
              <legend>来自分析的计算字段</legend>
              <ul className="m-0 flex list-none flex-col gap-1.5 p-0 text-sm">
                {source.calculations.map((c) => (
                  <li key={c.label}>
                    <strong>{c.label}</strong>{' '}
                    <span className="text-xs text-muted">
                      {describeCalculation(c, (k) => dimension(k)?.name ?? metricName(k))}
                    </span>
                  </li>
                ))}
              </ul>
              <p className="mt-2 mb-0 text-xs text-muted">
                更换指标、维度、排序、行数或图表类型会让计算字段失效，因此这里只能调整标题、筛选跟随、联动和布局。需要修改时，请在分析台调整后重新添加到看板。
              </p>
            </fieldset>
          )}
          {preserved && (
            <p className="notice" role="status">
              此组件使用{preserved.reason}
              。为保留原有计算条件，只能调整标题和布局。更换口径请另建组件。
            </p>
          )}
          {!source && !preserved && (
            <fieldset>
              <legend>类型</legend>
              <div className="row">
                {KINDS.map((k) => (
                  <label key={k} className="bi-choice">
                    <input
                      type="radio"
                      name="kind"
                      checked={form.kind === k}
                      onChange={() => setKind(k)}
                    />
                    {KIND_LABEL[k]}
                  </label>
                ))}
              </div>
            </fieldset>
          )}
          {isData && !source && !preserved && (
            <>
              <PickList
                label="指标"
                values={form.metrics}
                options={catalog.metrics.map((m) => ({ key: m.key, name: m.name }))}
                onChange={(metrics) => set({ metrics })}
              />
              <PickList
                label="维度"
                values={form.dimensions}
                options={catalog.dimensions.map((d) => ({ key: d.key, name: d.name }))}
                onChange={(dimensions) => set({ dimensions })}
              />
              <div className="row">
                <div className="field">
                  <label htmlFor="wd-time">时间</label>
                  <select
                    id="wd-time"
                    value={form.time}
                    onChange={(e) =>
                      set({
                        time: e.target.value,
                        followTime:
                          e.target.value !== 'auto' && (form.time === 'auto' || form.followTime),
                      })
                    }
                  >
                    <option value="auto">按业务自动</option>
                    {TIME_OPTIONS.map((o) => (
                      <option key={o.key} value={o.key}>
                        {o.label}
                      </option>
                    ))}
                  </select>
                  {form.keep?.days && (
                    <span className="muted small">
                      只统计{DAY_LABEL[form.keep.days] ?? form.keep.days}
                    </span>
                  )}
                </div>
                {(form.kind === 'line' || form.kind === 'table' || form.kind === 'pivot') && (
                  <div className="field">
                    <label htmlFor="wd-grain">粒度</label>
                    <select
                      id="wd-grain"
                      value={form.grain}
                      onChange={(e) => set({ grain: e.target.value })}
                    >
                      {form.kind !== 'line' && <option value="">不按时间拆分</option>}
                      {Object.entries(GRAIN_LABEL).map(([g, l]) => (
                        <option key={g} value={g}>
                          按{l}
                        </option>
                      ))}
                    </select>
                  </div>
                )}
                {form.kind === 'pivot' && (
                  <div className="field">
                    <label htmlFor="wd-column">列维度</label>
                    <select
                      id="wd-column"
                      value={pivotColumnOf(form)}
                      onChange={(e) => set({ pivotColumn: e.target.value })}
                    >
                      {form.dimensions.length === 0 && <option value="">先添加维度</option>}
                      {form.dimensions.map((d) => (
                        <option key={d} value={d}>
                          {dimension(d)?.name ?? d}
                        </option>
                      ))}
                    </select>
                  </div>
                )}
                {form.kind === 'kpi' && (
                  <div className="field">
                    <label htmlFor="wd-compare">对比</label>
                    <select
                      id="wd-compare"
                      value={form.compare}
                      onChange={(e) => set({ compare: e.target.value })}
                    >
                      <option value="">无</option>
                      {Object.entries(COMPARE_LABEL).map(([c, l]) => (
                        <option key={c} value={c}>
                          {l}
                        </option>
                      ))}
                    </select>
                  </div>
                )}
              </div>
              {followToggle}
              <fieldset>
                <legend>条件</legend>
                {form.conditions.map((c, i) => {
                  const dim = dimension(c.dimension)
                  return (
                    <div className="row condition" key={i}>
                      <select
                        aria-label={`条件 ${i + 1} 的维度`}
                        value={c.dimension}
                        onChange={(e) =>
                          set({
                            conditions: form.conditions.map((x, j) =>
                              j === i ? { dimension: e.target.value, values: [] } : x,
                            ),
                          })
                        }
                      >
                        <option value="">选择维度</option>
                        {catalog.dimensions.map((d) => (
                          <option key={d.key} value={d.key}>
                            {d.name}
                          </option>
                        ))}
                      </select>
                      <span>属于</span>
                      <span className="values">
                        {(dim?.values ?? []).map((v) => (
                          <label key={v} className="check">
                            <input
                              type="checkbox"
                              checked={c.values.includes(v)}
                              onChange={(e) =>
                                set({
                                  conditions: form.conditions.map((x, j) =>
                                    j === i
                                      ? {
                                          ...x,
                                          values: e.target.checked
                                            ? [...x.values, v]
                                            : x.values.filter((y) => y !== v),
                                        }
                                      : x,
                                  ),
                                })
                              }
                            />
                            {v}
                          </label>
                        ))}
                      </span>
                      <button
                        type="button"
                        className="link"
                        onClick={() =>
                          set({ conditions: form.conditions.filter((_, j) => j !== i) })
                        }
                      >
                        删除条件
                      </button>
                    </div>
                  )
                })}
                <button
                  type="button"
                  className="link"
                  onClick={() =>
                    set({ conditions: [...form.conditions, { dimension: '', values: [] }] })
                  }
                >
                  + 添加条件
                </button>
              </fieldset>
              {(form.kind === 'bar' || form.kind === 'table') && (
                <div className="row">
                  <div className="field">
                    <label htmlFor="wd-sort">排序</label>
                    <select
                      id="wd-sort"
                      value={form.sortDesc ? 'desc' : 'asc'}
                      onChange={(e) => set({ sortDesc: e.target.value === 'desc' })}
                    >
                      <option value="desc">
                        {metricName(form.metrics[0] ?? '') || '第一个指标'} 降序
                      </option>
                      <option value="asc">
                        {metricName(form.metrics[0] ?? '') || '第一个指标'} 升序
                      </option>
                    </select>
                  </div>
                  <div className="field">
                    <label htmlFor="wd-limit">前 N 条</label>
                    <input
                      id="wd-limit"
                      inputMode="numeric"
                      placeholder={form.kind === 'bar' ? '20' : '200'}
                      value={form.limit}
                      onChange={(e) => set({ limit: e.target.value.trim() })}
                    />
                  </div>
                </div>
              )}
              {pivotToggles}
              {linkToggle}
            </>
          )}
          {source && (
            <div className="my-3 flex flex-wrap gap-x-6 gap-y-2">
              {pivotToggles}
              {followToggle}
              {linkToggle}
            </div>
          )}
          {!isData && (
            <div className="field">
              <label htmlFor="wd-text">内容</label>
              <textarea
                id="wd-text"
                rows={5}
                value={form.text}
                onChange={(e) => set({ text: e.target.value })}
              />
            </div>
          )}
          {isData && !preserved && (
            <JumpField
              form={form}
              dashboardId={dashboardId}
              name={(k) => dimension(k)?.name ?? k}
              onChange={(jump) => set({ jump })}
            />
          )}
          <div className="row">
            <div className="field grow">
              <label htmlFor="wd-title">标题</label>
              <input
                id="wd-title"
                placeholder={isData ? '留空则自动生成' : '说明'}
                value={form.title}
                onChange={(e) => set({ title: e.target.value })}
              />
            </div>
            <div className="field">
              <label htmlFor="wd-width">宽度</label>
              <select
                id="wd-width"
                value={form.layout.w}
                onChange={(e) => set({ layout: { ...form.layout, w: Number(e.target.value) } })}
              >
                {(form.layout.box
                  ? Array.from({ length: 10 }, (_, k) => ({ w: k + 3, label: k + 3 + ' 列' }))
                  : WIDTHS
                ).map((w) => (
                  <option key={w.w} value={w.w}>
                    {w.label}
                  </option>
                ))}
              </select>
            </div>
            <div className="field">
              <label htmlFor="wd-height">高度</label>
              <select
                id="wd-height"
                value={form.layout.h}
                onChange={(e) => set({ layout: { ...form.layout, h: e.target.value as Height } })}
              >
                {HEIGHTS.map((h) => (
                  <option key={h.h} value={h.h}>
                    {h.label}
                  </option>
                ))}
              </select>
            </div>
          </div>
          <div className="field">
            <label htmlFor="wd-page">所在页签</label>
            <input
              id="wd-page"
              maxLength={32}
              value={form.layout.page ?? ''}
              placeholder="默认首页，输入新名称可新建页签"
              onChange={(e) => set({ layout: { ...form.layout, page: e.target.value } })}
            />
          </div>
        </form>
        {isData && (
          <section className="widget-preview" aria-label="预览">
            <h4>预览</h4>
            {!widget && <p className="muted">选好指标和所需维度后显示数据。</p>}
            {previewing && <p role="status">加载中…</p>}
            {previewError && (
              <p className="widget-error" role="alert">
                {previewError}
              </p>
            )}
            {widget && preview && <PreviewBody widget={widget} data={preview} />}
          </section>
        )}
      </div>
    </BiDialog>
  )
}

export function PreviewBody({ widget, data }: { widget: Widget; data: DataView }) {
  if (data.pivot) {
    return (
      <>
        <p className="muted small bi-num">{resultTime(data.result)}</p>
        <PivotTable key={JSON.stringify(widget.pivot)} result={data.result} {...data.pivot} />
        <RowLimit widget={widget} data={data} />
      </>
    )
  }
  const chart = chartView(widget, data.result)
  return (
    <>
      {chart && <Chart spec={chart.spec} result={data.result} detailShown />}
      {chart?.note && (
        <p className="muted small" role="note">
          {chart.note}
        </p>
      )}
      <ResultTable result={data.result} scroll={data.result.rows.length > 20} limitNote={false} />
      <RowLimit widget={widget} data={data} />
    </>
  )
}

/** A list of chosen keys with a select to add more. */
function PickList({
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

/** Which published dashboard the widget leads to, and what will not go along. */
function JumpField({
  form,
  dashboardId,
  name,
  onChange,
}: {
  form: WidgetForm
  dashboardId: string
  name: (dimension: string) => string
  onChange: (dashboard: string) => void
}) {
  const [list, setList] = useState<DashboardSummary[] | null>(null)
  const [opened, setOpened] = useState<DashboardView | null>(null)
  const target = form.jump

  useEffect(() => {
    let live = true
    api.dashboards.list().then(
      (l) => live && setList(l.filter((d) => d.id !== dashboardId && d.status !== 'DRAFT')),
      () => live && setList([]),
    )
    return () => {
      live = false
    }
  }, [dashboardId])

  useEffect(() => {
    if (!target) return
    let live = true
    api.dashboards.get(target).then(
      (v) => live && setOpened(v),
      () => live && setOpened(null),
    )
    return () => {
      live = false
    }
  }, [target])

  if (!list || (list.length === 0 && !target)) return null
  const gone = target !== '' && !list.some((d) => d.id === target)
  const filters = opened?.id === target ? opened.published?.filters : undefined
  const note = gone
    ? '原来的目标看板已删除、未发布或你没有查看权限，请重新选择。'
    : filters &&
      targetNote(
        { dimensions: form.dimensions, hasTime: true },
        {
          time: !!filters.time,
          dimensions: filters.dimensions.map((d) => d.dimension),
          everyone: opened?.visibility === 'TENANT',
        },
        name,
      )
  return (
    <div className="field">
      <label htmlFor="wd-jump">点击后可打开的看板</label>
      <select id="wd-jump" value={target} onChange={(e) => onChange(e.target.value)}>
        <option value="">不跳转</option>
        {gone && <option value={target}>（无法打开的看板）</option>}
        {list.map((d) => (
          <option key={d.id} value={d.id}>
            {d.title}
          </option>
        ))}
      </select>
      <span className="muted small" role={note ? 'note' : undefined}>
        {note ?? '打开时会带上当前的时间、筛选和点击的取值。'}
      </span>
    </div>
  )
}
