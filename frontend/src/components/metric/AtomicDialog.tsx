import { PolicyEditor } from './Governance'
import type { MetricPolicy } from '../../lib/metrics'
import { Button, Spinner } from '@heroui/react'
import { Play, Plus, SearchCheck, Trash2 } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  DUPLICATE_MATCH_LABEL,
  DUPLICATE_SUGGESTION_LABEL,
  type DuplicateMatch,
} from '../../lib/workbench'
import {
  ADDITIVITY_LABEL,
  AGG_LABEL,
  FORMAT_LABEL,
  OP_LABEL,
  POLARITY_LABEL,
  atomicProblem,
  blankAtomic,
  inferAtomicAdditivity,
  toNewAtomic,
  type Additivity,
  type AggFunction,
  type AtomicDatasetOption,
  type AtomicForm,
  type EditorField,
  type FilterRow,
  type Polarity,
  type Replay,
} from '../../lib/metrics'
import { BiDialog, BiSelect } from '../ui'
import { ReplayTable } from './ReplayTable'

/** Creates an atomic metric bound to a published dataset; its first version goes straight to review. */
export function AtomicDialog({
  onCreated,
  onClose,
}: {
  onCreated: (key: string) => void
  onClose: () => void
}) {
  const [datasets, setDatasets] = useState<AtomicDatasetOption[] | null>(null)
  const [form, setForm] = useState<AtomicForm>(() => blankAtomic())
  const [additivityTouched, setAdditivityTouched] = useState(false)
  const [policy, setPolicy] = useState<MetricPolicy>()
  const [dimension, setDimension] = useState('')
  const [preview, setPreview] = useState<Replay | null>(null)
  const [duplicates, setDuplicates] = useState<DuplicateMatch[] | null>(null)
  const [dupError, setDupError] = useState<string | null>(null)
  const [dupBusy, setDupBusy] = useState(false)
  const [busy, setBusy] = useState<string | null>(null)
  const [error, setError] = useState<string | null>(null)

  useEffect(() => {
    let active = true
    api.metrics.atomicOptions().then(
      (list) => {
        if (!active) return
        setDatasets(list)
        const first = list[0]
        if (first) {
          setForm((prev) => (prev.dataset ? prev : blankAtomic(first)))
          setDimension(first.dimensions[0]?.key ?? '')
        }
      },
      (e: Error) => {
        if (!active) return
        setDatasets([])
        setError(e.message)
      },
    )
    return () => {
      active = false
    }
  }, [])

  const selected = datasets?.find((d) => d.key === form.dataset) ?? null
  const fields = selected?.fields ?? []
  const dimensions = selected?.dimensions ?? []
  const timeFields = fields.filter((f) => f.semanticType === 'TIME')

  const set = (patch: Partial<AtomicForm>) =>
    setForm((cur) => {
      const next = { ...cur, ...patch }
      return additivityTouched ? next : { ...next, additivity: inferAtomicAdditivity(next) }
    })

  const selectDataset = (datasetKey: string) => {
    const ds = datasets?.find((d) => d.key === datasetKey)
    setForm((cur) => ({
      ...cur,
      dataset: datasetKey,
      field: '',
      numField: '',
      denField: '',
      filters: [],
      timeField: ds?.defaultTimeField ?? '',
    }))
    setDimension(ds?.dimensions[0]?.key ?? '')
    setPreview(null)
    setError(null)
  }

  const updateFilter = (index: number, patch: Partial<FilterRow>) =>
    setForm((cur) => ({
      ...cur,
      filters: cur.filters.map((row, i) => (i === index ? { ...row, ...patch } : row)),
    }))

  const checkDuplicates = async () => {
    setDupBusy(true)
    setDupError(null)
    try {
      const payload = toNewAtomic(form, fields)
      const matches = await api.metrics.checkDuplicates({
        name: payload.name,
        synonyms: payload.synonyms,
        dataset: payload.dataset,
        aggregation: payload.definition.aggregation
          ? {
              fn: payload.definition.aggregation.fn,
              field: payload.definition.aggregation.field,
            }
          : null,
        numerator: payload.definition.numerator
          ? {
              fn: payload.definition.numerator.fn,
              field: payload.definition.numerator.field,
            }
          : null,
        denominator: payload.definition.denominator
          ? {
              fn: payload.definition.denominator.fn,
              field: payload.definition.denominator.field,
            }
          : null,
        filters: payload.definition.filters,
        timeField: payload.definition.timeField,
      })
      setDuplicates(matches)
    } catch (e) {
      setDuplicates(null)
      setDupError(e instanceof Error && e.message ? e.message : '防重检测失败，请稍后重试')
    } finally {
      setDupBusy(false)
    }
  }

  const run = async (submitting: boolean) => {
    const problem = atomicProblem(form, submitting)
    if (problem) {
      setError(problem)
      return
    }
    setBusy(submitting ? 'submit' : 'preview')
    setError(null)
    try {
      const payload = toNewAtomic(form, fields)
      if (submitting) {
        await api.metrics.createAtomic(payload, dimension, policy)
        onCreated(payload.key)
        onClose()
      } else {
        setPreview(await api.metrics.previewAtomic(payload, dimension))
        setBusy(null)
      }
    } catch (e) {
      setError((e as Error).message)
      setBusy(null)
    }
  }

  const ready = datasets !== null && datasets.length > 0

  return (
    <BiDialog
      title="新建原子指标"
      subtitle="基于已有数据集配置聚合或比率口径，试算后提交另一位管理员评审生效。"
      wide
      onClose={onClose}
      busy={busy !== null}
      action={{
        error,
        label: busy === 'submit' ? '提交中…' : '提交评审',
        disabled: !ready,
        form: 'atomic-metric-form',
      }}
    >
      {datasets === null ? (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载可用数据集…</span>
        </p>
      ) : datasets.length === 0 ? (
        <div className="empty">
          当前没有可用的已发布数据集。请先在「数据集」中新建并发布数据集，再创建原子指标。
        </div>
      ) : (
        <form
          id="atomic-metric-form"
          className="flex flex-col gap-4"
          onSubmit={(e) => {
            e.preventDefault()
            void run(true)
          }}
        >
          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="am-dataset" className="text-xs font-medium text-foreground">
              来源数据集
            </label>
            <BiSelect
              id="am-dataset"
              wrapperClassName="w-full"
              value={form.dataset}
              onChange={(e) => selectDataset(e.target.value)}
            >
              {datasets.map((d) => (
                <option key={d.key} value={d.key}>
                  {d.name}（{d.domainName} · {d.baseTable}）
                </option>
              ))}
            </BiSelect>
            {selected && (
              <span className="muted small text-xs text-muted">
                数据集标识：<span className="mono">{selected.key}</span> · 数据源：
                <span className="mono">{selected.dataSource}</span>
              </span>
            )}
          </div>

          <div className="bi-form-grid-2">
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-name" className="text-xs font-medium text-foreground">
                名称
              </label>
              <input
                id="am-name"
                maxLength={50}
                placeholder="例如：有效成交额"
                value={form.name}
                onChange={(e) => set({ name: e.target.value })}
              />
            </div>
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-key" className="text-xs font-medium text-foreground">
                标识
              </label>
              <input
                id="am-key"
                className="mono"
                maxLength={63}
                placeholder="如 net_gmv"
                value={form.key}
                onChange={(e) => set({ key: e.target.value })}
              />
              <span className="muted small text-xs text-muted">小写字母开头，可含数字与下划线</span>
            </div>
          </div>

          <div className="flex flex-col gap-3.5 rounded-xl border border-separator bg-surface-secondary/40 p-4">
            <div className="flex flex-col gap-2">
              <span className="text-xs font-semibold text-foreground">计算方式</span>
              <div className="bi-choice-group" role="radiogroup" aria-label="计算方式">
                <label className="bi-choice">
                  <input
                    type="radio"
                    name="am-mode"
                    checked={form.mode === 'plain'}
                    onChange={() => set({ mode: 'plain' })}
                  />
                  <span>聚合</span>
                </label>
                <label className="bi-choice">
                  <input
                    type="radio"
                    name="am-mode"
                    checked={form.mode === 'ratio'}
                    onChange={() => set({ mode: 'ratio' })}
                  />
                  <span>比率（分子 / 分母）</span>
                </label>
              </div>
            </div>

            {form.mode === 'plain' ? (
              <AtomicAggRow
                id="am-agg"
                label=""
                fn={form.fn}
                field={form.field}
                fields={fields}
                onChange={(fn, field) => set({ fn, field })}
              />
            ) : (
              <div className="flex flex-col gap-3">
                <AtomicAggRow
                  id="am-num"
                  label="分子"
                  fn={form.numFn}
                  field={form.numField}
                  fields={fields}
                  onChange={(numFn, numField) => set({ numFn, numField })}
                />
                <AtomicAggRow
                  id="am-den"
                  label="分母"
                  fn={form.denFn}
                  field={form.denField}
                  fields={fields}
                  onChange={(denFn, denField) => set({ denFn, denField })}
                />
              </div>
            )}

            <div className="flex flex-col gap-2 border-t border-separator/80 pt-3">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-semibold text-foreground">口径过滤条件</span>
                <button
                  type="button"
                  className="bi-link-btn inline-flex items-center gap-1 text-xs"
                  onClick={() =>
                    setForm((cur) => ({
                      ...cur,
                      filters: [...cur.filters, { field: '', op: 'eq', values: '' }],
                    }))
                  }
                >
                  <Plus className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>添加条件</span>
                </button>
              </div>
              {form.filters.length === 0 ? (
                <p className="muted small m-0 text-xs text-muted">
                  不过滤，统计数据集全部行（如剔除测试账号可在此添加固定条件）。
                </p>
              ) : (
                <div className="flex flex-col gap-2">
                  {form.filters.map((row, i) => {
                    const known = fields.find((f) => f.key === row.field)?.values ?? []
                    const listId = `am-filter-values-${i}`
                    return (
                      <div
                        key={i}
                        className="bi-inline-row"
                        role="group"
                        aria-label={`过滤条件 ${i + 1}`}
                      >
                        <BiSelect
                          aria-label={`条件 ${i + 1} 字段`}
                          value={row.field}
                          onChange={(e) => updateFilter(i, { field: e.target.value })}
                        >
                          <option value="">选择字段</option>
                          {fields.map((f) => (
                            <option key={f.key} value={f.key}>
                              {f.name}
                            </option>
                          ))}
                        </BiSelect>
                        <BiSelect
                          aria-label={`条件 ${i + 1} 运算符`}
                          value={row.op}
                          onChange={(e) => updateFilter(i, { op: e.target.value })}
                        >
                          {Object.entries(OP_LABEL).map(([op, label]) => (
                            <option key={op} value={op}>
                              {label}
                            </option>
                          ))}
                        </BiSelect>
                        <input
                          aria-label={`条件 ${i + 1} 取值`}
                          className="bi-input min-w-[160px] flex-1"
                          placeholder="多个取值用逗号分隔"
                          list={known.length > 0 ? listId : undefined}
                          disabled={row.op === 'is_null'}
                          value={row.values}
                          onChange={(e) => updateFilter(i, { values: e.target.value })}
                        />
                        {known.length > 0 && (
                          <datalist id={listId}>
                            {known.map((v) => (
                              <option key={v} value={v} />
                            ))}
                          </datalist>
                        )}
                        <button
                          type="button"
                          className="bi-icon-btn"
                          aria-label={`删除过滤条件 ${i + 1}`}
                          onClick={() =>
                            setForm((cur) => ({
                              ...cur,
                              filters: cur.filters.filter((_, j) => j !== i),
                            }))
                          }
                        >
                          <Trash2 className="h-3.5 w-3.5" aria-hidden="true" />
                        </button>
                      </div>
                    )
                  })}
                </div>
              )}
            </div>

            <div className="bi-form-grid-2 border-t border-separator/80 pt-3">
              <div className="field m-0 flex flex-col gap-1.5">
                <label htmlFor="am-time" className="text-xs font-medium text-foreground">
                  时间字段
                </label>
                <BiSelect
                  id="am-time"
                  wrapperClassName="w-full"
                  value={form.timeField}
                  onChange={(e) => set({ timeField: e.target.value })}
                >
                  <option value="">请选择时间字段</option>
                  {timeFields.map((f) => (
                    <option key={f.key} value={f.key}>
                      {f.name}（{f.key}）
                    </option>
                  ))}
                </BiSelect>
              </div>
              <div className="field m-0 flex flex-col gap-1.5">
                <label htmlFor="am-additivity" className="text-xs font-medium text-foreground">
                  可加性
                </label>
                <BiSelect
                  id="am-additivity"
                  wrapperClassName="w-full"
                  value={form.additivity}
                  onChange={(e) => {
                    setAdditivityTouched(true)
                    setForm((cur) => ({ ...cur, additivity: e.target.value as Additivity }))
                  }}
                >
                  {(Object.keys(ADDITIVITY_LABEL) as Additivity[]).map((a) => (
                    <option key={a} value={a}>
                      {ADDITIVITY_LABEL[a]}
                    </option>
                  ))}
                </BiSelect>
              </div>
            </div>
          </div>

          <div className="bi-form-grid-3">
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-unit" className="text-xs font-medium text-foreground">
                单位
              </label>
              <input
                id="am-unit"
                maxLength={16}
                placeholder="如 元、次、%"
                value={form.unit}
                onChange={(e) => set({ unit: e.target.value })}
              />
            </div>
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-format" className="text-xs font-medium text-foreground">
                格式
              </label>
              <BiSelect
                id="am-format"
                wrapperClassName="w-full"
                value={form.format}
                onChange={(e) => set({ format: e.target.value })}
              >
                {Object.entries(FORMAT_LABEL).map(([k, l]) => (
                  <option key={k} value={k}>
                    {l}
                  </option>
                ))}
              </BiSelect>
            </div>
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-polarity" className="text-xs font-medium text-foreground">
                方向
              </label>
              <BiSelect
                id="am-polarity"
                wrapperClassName="w-full"
                value={form.polarity}
                onChange={(e) => set({ polarity: e.target.value as Polarity })}
              >
                {(Object.keys(POLARITY_LABEL) as Polarity[]).map((p) => (
                  <option key={p} value={p}>
                    {POLARITY_LABEL[p]}
                  </option>
                ))}
              </BiSelect>
            </div>
          </div>

          <div className="bi-form-grid-2">
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-synonyms" className="text-xs font-medium text-foreground">
                同义词
              </label>
              <input
                id="am-synonyms"
                placeholder="多个用逗号分隔，问数时也能识别"
                value={form.synonyms}
                onChange={(e) => set({ synonyms: e.target.value })}
              />
            </div>
            <div className="field m-0 flex flex-col gap-1.5">
              <label htmlFor="am-description" className="text-xs font-medium text-foreground">
                说明
              </label>
              <input
                id="am-description"
                maxLength={500}
                placeholder="描述该原子指标的业务含义"
                value={form.description}
                onChange={(e) => set({ description: e.target.value })}
              />
            </div>
          </div>

          <div className="field m-0 flex flex-col gap-1.5">
            <label htmlFor="am-reason" className="text-xs font-medium text-foreground">
              新建原因（提交时必填）
            </label>
            <input
              id="am-reason"
              maxLength={500}
              placeholder="说明引入该原子指标的业务背景与口径依据"
              value={form.reason}
              onChange={(e) => set({ reason: e.target.value })}
            />
          </div>

          <div className="flex flex-wrap items-end gap-3 rounded-xl border border-separator bg-surface-secondary/35 p-3.5">
            <div className="field m-0 min-w-[200px] flex-1 flex-col gap-1.5">
              <label htmlFor="am-dimension" className="text-xs font-medium text-foreground">
                上周拆分维度
              </label>
              <BiSelect
                id="am-dimension"
                wrapperClassName="w-full"
                value={dimension}
                onChange={(e) => setDimension(e.target.value)}
              >
                <option value="">不拆分</option>
                {dimensions.map((d) => (
                  <option key={d.key} value={d.key}>
                    {d.name}
                  </option>
                ))}
              </BiSelect>
            </div>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              isDisabled={dupBusy || busy !== null}
              onPress={() => void checkDuplicates()}
            >
              <SearchCheck className="h-3.5 w-3.5" aria-hidden="true" />
              <span>{dupBusy ? '检测中…' : '防重检测'}</span>
            </Button>
            <Button
              type="button"
              variant="secondary"
              size="sm"
              className="gap-1.5"
              isDisabled={busy !== null}
              onPress={() => void run(false)}
            >
              <Play className="h-3.5 w-3.5" aria-hidden="true" />
              <span>{busy === 'preview' ? '试算中…' : '试算'}</span>
            </Button>
          </div>

          {dupError && (
            <div
              role="alert"
              className="flex items-center justify-between gap-2 rounded-xl border border-danger/30 bg-danger/5 p-3 text-xs text-danger"
            >
              <span>防重检测未能完成：{dupError}</span>
              <Button
                type="button"
                variant="secondary"
                size="sm"
                isDisabled={dupBusy || busy !== null}
                onPress={() => void checkDuplicates()}
              >
                重试
              </Button>
            </div>
          )}

          {duplicates !== null && (
            <div
              role="status"
              className="rounded-xl border border-border bg-surface-secondary/40 p-3 text-xs"
            >
              {duplicates.length === 0 ? (
                <span className="text-[var(--bi-teal)]">
                  防重检测通过：当前可见目录中未发现重复口径或高度相似指标。
                </span>
              ) : (
                <div className="flex flex-col gap-2">
                  <div className="font-medium text-foreground">
                    发现 {duplicates.length} 个相近或重复指标，建议优先核对复用：
                  </div>
                  {duplicates.map((d) => (
                    <div
                      key={d.metricKey}
                      className="rounded-lg border border-border bg-surface p-2.5"
                    >
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="font-semibold text-foreground">{d.metricName}</span>
                        <span className="mono text-muted">({d.metricKey})</span>
                        <span className="tag">{DUPLICATE_MATCH_LABEL[d.matchType]}</span>
                        <span className="text-[var(--bi-teal)]">
                          {DUPLICATE_SUGGESTION_LABEL[d.suggestion]}
                        </span>
                      </div>
                      <div className="mt-1 text-muted">{d.reason}</div>
                      {d.caliberSummary && (
                        <div className="mt-0.5 text-muted">现有口径：{d.caliberSummary}</div>
                      )}
                    </div>
                  ))}
                </div>
              )}
            </div>
          )}

          {preview && (
            <ReplayTable
              replay={preview}
              format={form.format}
              unit={form.unit}
              beforeLabel=""
              afterLabel={form.name || '新指标'}
              dimensionName={dimensions.find((d) => d.key === preview.dimension)?.name}
            />
          )}

          <PolicyEditor value={policy} change={setPolicy} />
        </form>
      )}
    </BiDialog>
  )
}

function AtomicAggRow({
  id,
  label,
  fn,
  field,
  fields,
  onChange,
}: {
  id: string
  label: string
  fn: AggFunction
  field: string
  fields: EditorField[]
  onChange: (fn: AggFunction, field: string) => void
}) {
  const counting = fn === 'COUNT' || fn === 'COUNT_DISTINCT'
  const usable = fields.filter((f) =>
    counting
      ? f.semanticType === 'MEASURE' || f.semanticType === 'IDENTIFIER'
      : f.semanticType === 'MEASURE',
  )
  return (
    <div className="bi-form-grid-2">
      <div className="field m-0 flex flex-col gap-1.5">
        <label htmlFor={`${id}-fn`} className="text-xs font-medium text-foreground">
          {label}聚合方式
        </label>
        <BiSelect
          id={`${id}-fn`}
          wrapperClassName="w-full"
          value={fn}
          onChange={(e) => {
            const nextFn = e.target.value as AggFunction
            const nextCounting = nextFn === 'COUNT' || nextFn === 'COUNT_DISTINCT'
            const stillValid = fields.some(
              (f) =>
                f.key === field &&
                (nextCounting
                  ? f.semanticType === 'MEASURE' || f.semanticType === 'IDENTIFIER'
                  : f.semanticType === 'MEASURE'),
            )
            onChange(nextFn, stillValid ? field : '')
          }}
        >
          {(Object.keys(AGG_LABEL) as AggFunction[]).map((a) => (
            <option key={a} value={a}>
              {AGG_LABEL[a]}
            </option>
          ))}
        </BiSelect>
      </div>
      <div className="field m-0 flex flex-col gap-1.5">
        <label htmlFor={`${id}-field`} className="text-xs font-medium text-foreground">
          {label}统计字段
        </label>
        <BiSelect
          id={`${id}-field`}
          wrapperClassName="w-full"
          value={field}
          onChange={(e) => onChange(fn, e.target.value)}
        >
          <option value="">选择字段</option>
          {usable.map((f) => (
            <option key={f.key} value={f.key}>
              {f.name}（{f.key}）
            </option>
          ))}
        </BiSelect>
      </div>
    </div>
  )
}
