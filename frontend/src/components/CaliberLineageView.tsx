import {
  AlertTriangle,
  Calendar,
  Check,
  ChevronDown,
  ChevronRight,
  Code2,
  Copy,
  Database,
  Maximize2,
  GitBranch,
  Layers,
  Shield,
  Table2,
} from 'lucide-react'
import { useMemo, useState } from 'react'
import type { DataFreshness } from '../lib/freshness'
import { DAY_LABEL } from '../lib/holidays'
import {
  additivityLabel,
  caliberSourceLabel,
  caliberSummary,
  compareLabel,
  fieldRoleMeta,
  mergeStepLineages,
  renderPreviewSql,
} from '../lib/lineage'
import type { FieldTrace, MetricTrace, QueryLineage, StepLineage } from '../lib/types'
import { sourceNames } from '../lib/workspace'
import { fieldRule } from '../lib/fieldGraph'
import { FieldGraph } from './FieldGraph'
import { BiDialog } from './ui/BiDialog'
import { FreshnessNote } from './FreshnessNote'

/**
 * Three-layer progressive caliber & field-level lineage view (Monochrome Graphite):
 * 1) Metric caliber definitions & query boundaries (time window, freshness, row policies)
 * 2) 字段血缘图与明细表，物理信息仅在技术模式下显示
 * 3) Slow-path DAG step breakdown & collapsible compiled SQL (parameterized / preview toggle)
 */
export function CaliberLineageView({
  lineage,
  sql,
  freshness,
  stepLineages = [],
  datasetNames,
  cached,
  compact = false,
  hasSql = !!sql,
}: {
  lineage: QueryLineage | null
  sql?: string | null
  freshness?: DataFreshness[]
  stepLineages?: StepLineage[]
  datasetNames: ReadonlyMap<string, string>
  cached?: boolean
  compact?: boolean
  hasSql?: boolean
}) {
  const [technical, setTechnical] = useState(false)
  const canInspect = lineage ? hasSql : stepLineages.length > 0 && stepLineages.every((s) => s.sql)
  const showPhysical = technical && canInspect
  const [sqlOpen, setSqlOpen] = useState(false)
  const [sqlMode, setSqlMode] = useState<'preview' | 'raw'>('preview')
  const [copiedSql, setCopiedSql] = useState(false)
  const [openStepIds, setOpenStepIds] = useState<Record<string, boolean>>({})

  const effectiveLineage = useMemo(
    () => lineage ?? mergeStepLineages(stepLineages),
    [lineage, stepLineages],
  )

  const effectiveFreshness = useMemo(() => {
    if (freshness && freshness.length > 0) return freshness
    const seen = new Map<string, DataFreshness>()
    for (const s of stepLineages) {
      for (const f of s.freshness ?? []) {
        if (!seen.has(f.dataset)) seen.set(f.dataset, f)
      }
    }
    return [...seen.values()]
  }, [freshness, stepLineages])

  if (!effectiveLineage && !sql) {
    return null
  }

  const metrics = effectiveLineage?.metrics ?? []
  const primaryMetrics = metrics.filter((m) => m.role === 'PRIMARY')
  const componentMetrics = new Map<string, MetricTrace>()
  for (const m of metrics) {
    if (m.role !== 'DERIVED') componentMetrics.set(m.key, m)
  }
  const fields = effectiveLineage?.fields ?? []
  const rowFilters = effectiveLineage?.rowFilters ?? []
  const maskedFields = effectiveLineage?.maskedFields ?? []
  const datasets = effectiveLineage?.datasets ?? []
  const { file, text: caliber } = caliberSummary(effectiveLineage)
  const resolvedTime = effectiveLineage?.resolvedTime ?? null
  const datasetSummary = datasets.length > 0 ? sourceNames(datasets, datasetNames) : null
  const hasParams = (effectiveLineage?.sqlParams?.length ?? 0) > 0
  const displayedSql =
    sql && sqlMode === 'preview' && hasParams
      ? renderPreviewSql(sql, effectiveLineage?.sqlParams)
      : (sql ?? '')

  const copySql = async (text: string) => {
    try {
      await navigator.clipboard.writeText(text)
      setCopiedSql(true)
      setTimeout(() => setCopiedSql(false), 1800)
    } catch {
      // Clipboard may be unavailable in restricted contexts
    }
  }

  const toggleStep = (id: string) => {
    setOpenStepIds((prev) => ({ ...prev, [id]: !prev[id] }))
  }

  return (
    <div className={`flex flex-col ${compact ? 'gap-3.5' : 'gap-4'}`}>
      {effectiveLineage?.unverified && (
        <div className="bi-callout-stripe bi-callout-danger text-xs">
          <div className="mb-0.5 flex items-center gap-1.5 font-semibold text-danger">
            <AlertTriangle className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
            <span>探索式 SQL（未经语义层口径校验）</span>
          </div>
          <p className="m-0 text-muted">
            当前结果直接经由受控 SQL 网关查询物理表，未绑定已发布的指标口径版本。
          </p>
        </div>
      )}

      {/* Layer 1: Metric Caliber Definitions & Query Boundaries */}
      {primaryMetrics.length > 0 ? (
        <section className="flex flex-col gap-2" aria-label="指标口径定义">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
              <Layers className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              <span>指标口径定义</span>
            </div>
            <span className="bi-num text-[11px] text-muted">共 {primaryMetrics.length} 项</span>
          </div>

          <div className="flex flex-col gap-2">
            {primaryMetrics.map((m) => {
              const components = (m.inputs ?? [])
                .map((k) => componentMetrics.get(k))
                .filter((x): x is MetricTrace => x !== undefined)
              return (
                <div
                  key={`${m.key}-${m.caliberId}`}
                  className="rounded-xl border border-separator bg-background p-3.5 text-xs"
                >
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="text-[13px] font-semibold text-foreground">{m.name}</span>
                      <span className="bi-teal-chip mono">v{m.version}</span>
                      <span className="rounded bg-surface-secondary px-1.5 py-0.5 text-[11px] font-medium text-muted">
                        {caliberSourceLabel(m.source)}
                      </span>
                      <span className="rounded bg-surface-secondary px-1.5 py-0.5 text-[11px] text-muted">
                        {additivityLabel(m.additivity)}
                      </span>
                    </div>
                    {m.approver && (
                      <span className="text-[11px] text-muted">核准：{m.approver}</span>
                    )}
                  </div>

                  <p className="mt-2 mb-0 leading-relaxed text-foreground">{m.summary}</p>

                  <div className="mt-2 flex flex-wrap items-center gap-x-3 gap-y-1 border-t border-separator pt-2 text-[11.5px] text-muted">
                    {m.datasetName && (
                      <span className="inline-flex items-center gap-1">
                        <Database className="h-3 w-3 shrink-0" aria-hidden="true" />
                        <span>{m.datasetName}</span>
                        {showPhysical && m.table && (
                          <span className="mono text-foreground/80">({m.table})</span>
                        )}
                      </span>
                    )}
                    {showPhysical && m.formula && (
                      <span className="mono rounded bg-surface-secondary px-1.5 py-0.5 text-[11px] text-foreground">
                        {m.formula}
                      </span>
                    )}
                    {m.timeField && <span>时间口径：{m.timeField}</span>}
                  </div>

                  {components.length > 0 && (
                    <div className="mt-2.5 flex flex-col gap-1.5 border-t border-separator pt-2.5">
                      <div className="text-[11px] font-medium text-muted">底层原子指标拆解</div>
                      {components.map((sub) => (
                        <div
                          key={`${sub.key}-${sub.caliberId}`}
                          className="flex flex-wrap items-center justify-between gap-2 rounded-lg bg-surface-secondary/60 px-2.5 py-1.5 text-[11.5px]"
                        >
                          <span className="font-medium text-foreground">
                            {sub.name}{' '}
                            {!file && <span className="mono text-muted">({sub.caliberId})</span>}
                          </span>
                          <span className="mono text-muted">
                            {sub.datasetName}
                            {showPhysical && sub.table ? ` · ${sub.table}` : ''}
                            {showPhysical && sub.formula ? ` · ${sub.formula}` : ''}
                          </span>
                        </div>
                      ))}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        </section>
      ) : (
        (datasetSummary || caliber) && (
          <div className="flex flex-col gap-2 rounded-xl border border-separator bg-background p-3.5 text-xs">
            <div className="flex items-center gap-1.5 font-semibold text-foreground">
              <Database className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              <span>语义血缘与口径边界</span>
            </div>
            {datasetSummary && (
              <div className="flex items-center justify-between gap-2 text-muted">
                <span>命中数据集</span>
                <span className="font-medium text-foreground">{datasetSummary}</span>
              </div>
            )}
            {caliber && (
              <div className="flex items-center justify-between gap-2 text-muted">
                <span>采用指标口径</span>
                <span className="mono font-medium wrap-anywhere text-foreground">{caliber}</span>
              </div>
            )}
          </div>
        )
      )}

      {/* Query Boundary Strip: Resolved Time, Freshness, Row-level Policies & Masking */}
      {(resolvedTime ||
        effectiveFreshness.length > 0 ||
        rowFilters.length > 0 ||
        maskedFields.length > 0) && (
        <section
          className="flex flex-col gap-2 rounded-xl border border-separator bg-background p-3.5 text-xs"
          aria-label="查询边界与权限约束"
        >
          {resolvedTime && (
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <span className="inline-flex items-center gap-1.5 text-muted">
                <Calendar className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                <span>实际取数时间窗</span>
              </span>
              <span className="mono font-medium text-foreground">
                {resolvedTime.start} ~ {resolvedTime.end}
                {resolvedTime.only &&
                  `（仅${DAY_LABEL[resolvedTime.only.kind] ?? resolvedTime.only.kind}，共 ${resolvedTime.only.dates.length} 天）`}
              </span>
            </div>
          )}

          {resolvedTime?.compare &&
            Object.entries(resolvedTime.compare).map(([k, p]) => (
              <div key={k} className="flex flex-wrap items-baseline justify-between gap-2">
                <span className="pl-5 text-muted">对比期（{compareLabel(k)}）</span>
                <span className="mono text-muted">
                  {p.start} ~ {p.end}
                </span>
              </div>
            ))}

          {effectiveFreshness.length > 0 && (
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="text-muted">数据新鲜度</span>
              <span className="text-foreground">
                <FreshnessNote list={effectiveFreshness} />
              </span>
            </div>
          )}

          {rowFilters.length > 0 && (
            <div className="flex flex-wrap items-baseline justify-between gap-2 border-t border-separator pt-2">
              <span className="inline-flex items-center gap-1.5 font-medium text-foreground">
                <Shield className="h-3.5 w-3.5 shrink-0 text-muted" aria-hidden="true" />
                <span>行级权限注入</span>
              </span>
              <span className="mono text-right font-medium text-foreground">
                {rowFilters.join('；')}
              </span>
            </div>
          )}

          {maskedFields.length > 0 && (
            <div className="flex flex-wrap items-baseline justify-between gap-2">
              <span className="pl-5 text-muted">字段脱敏生效</span>
              <span className="font-medium text-foreground">{maskedFields.join('、')}</span>
            </div>
          )}
        </section>
      )}

      {fields.length > 0 && (
        <TraceExplorer
          fields={fields}
          metrics={metrics}
          steps={lineage ? [] : stepLineages}
          canInspect={canInspect}
          technical={technical}
          setTechnical={setTechnical}
        />
      )}

      {/* Layer 3A: Slow-path per-step breakdown */}
      {stepLineages.length > 0 && (
        <section className="flex flex-col gap-2" aria-label="分步取数链路">
          <div className="flex items-center justify-between gap-2">
            <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
              <GitBranch className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              <span>分步取数链路</span>
            </div>
            <span className="bi-num text-[11px] text-muted">{stepLineages.length} 步</span>
          </div>

          <div className="flex flex-col gap-1.5">
            {stepLineages.map((step, i) => {
              const isOpen = !!openStepIds[step.nodeId]
              const stepFields = step.lineage.fields ?? []
              const stepSql = step.sql
              return (
                <div
                  key={step.nodeId}
                  className="overflow-hidden rounded-xl border border-separator bg-background"
                >
                  <button
                    type="button"
                    aria-expanded={isOpen}
                    onClick={() => toggleStep(step.nodeId)}
                    className="flex w-full cursor-pointer items-center justify-between gap-2 border-0 bg-transparent px-3.5 py-2.5 text-left text-xs transition-colors hover:bg-surface-secondary/50"
                  >
                    <span className="flex min-w-0 items-center gap-2">
                      {isOpen ? (
                        <ChevronDown
                          className="h-3.5 w-3.5 shrink-0 text-muted"
                          aria-hidden="true"
                        />
                      ) : (
                        <ChevronRight
                          className="h-3.5 w-3.5 shrink-0 text-muted"
                          aria-hidden="true"
                        />
                      )}
                      <span className="mono shrink-0 text-[11px] text-muted">0{i + 1}</span>
                      <span className="truncate font-medium text-foreground">{step.title}</span>
                    </span>
                    <span className="mono shrink-0 text-[11px] text-muted">
                      {stepFields.length > 0 ? `${stepFields.length} 字段` : step.tool}
                    </span>
                  </button>

                  {isOpen && (
                    <div className="flex flex-col gap-3 border-t border-separator px-3.5 py-3">
                      {stepFields.length > 0 && (
                        <TraceExplorer
                          fields={stepFields}
                          metrics={step.lineage.metrics ?? []}
                          steps={[]}
                          canInspect={!!stepSql}
                          technical={!!stepSql && technical}
                          setTechnical={setTechnical}
                        />
                      )}
                      {stepSql && (
                        <div className="flex flex-col gap-1.5">
                          <div className="flex items-center justify-between text-[11px] text-muted">
                            <span>步骤执行 SQL</span>
                            <button
                              type="button"
                              onClick={() =>
                                copySql(renderPreviewSql(stepSql, step.lineage.sqlParams))
                              }
                              className="inline-flex cursor-pointer items-center gap-1 border-0 bg-transparent p-0 text-[11px] text-muted hover:text-foreground"
                            >
                              <Copy className="h-3 w-3" aria-hidden="true" />
                              <span>复制</span>
                            </button>
                          </div>
                          <pre className="bi-code-block">
                            {renderPreviewSql(stepSql, step.lineage.sqlParams)}
                          </pre>
                        </div>
                      )}
                    </div>
                  )}
                </div>
              )
            })}
          </div>
        </section>
      )}

      {/* Layer 3B: Collapsible Compiled SQL (Fast Path / Single Query) */}
      {sql && (
        <section
          className="overflow-hidden rounded-xl border border-separator bg-background"
          aria-label="编译 SQL"
        >
          <button
            type="button"
            aria-expanded={sqlOpen}
            onClick={() => setSqlOpen((o) => !o)}
            className="flex w-full cursor-pointer items-center justify-between gap-2 border-0 bg-transparent px-3.5 py-2.5 text-left text-xs transition-colors hover:bg-surface-secondary/50"
          >
            <span className="flex items-center gap-1.5 font-semibold text-foreground">
              {sqlOpen ? (
                <ChevronDown className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              ) : (
                <ChevronRight className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              )}
              <Code2 className="h-3.5 w-3.5 text-muted" aria-hidden="true" />
              <span>编译 SQL（已注入行列级权限）</span>
            </span>
            <span className="text-[11px] text-muted">{sqlOpen ? '收起' : '展开核查'}</span>
          </button>

          {sqlOpen && (
            <div className="flex flex-col gap-2 border-t border-separator p-3.5">
              <div className="flex flex-wrap items-center justify-between gap-2">
                {hasParams ? (
                  <div className="inline-flex items-center gap-0.5 rounded-md bg-surface-secondary p-0.5 text-[11px]">
                    <button
                      type="button"
                      onClick={() => setSqlMode('preview')}
                      className={`cursor-pointer rounded border-0 px-2 py-0.5 transition-colors ${
                        sqlMode === 'preview'
                          ? 'bg-surface font-semibold text-foreground shadow-2xs'
                          : 'bg-transparent text-muted hover:text-foreground'
                      }`}
                    >
                      带值预览
                    </button>
                    <button
                      type="button"
                      onClick={() => setSqlMode('raw')}
                      className={`cursor-pointer rounded border-0 px-2 py-0.5 transition-colors ${
                        sqlMode === 'raw'
                          ? 'bg-surface font-semibold text-foreground shadow-2xs'
                          : 'bg-transparent text-muted hover:text-foreground'
                      }`}
                    >
                      参数化 SQL
                    </button>
                  </div>
                ) : (
                  <span className="text-[11px] text-muted">只读查询语句</span>
                )}
                <button
                  type="button"
                  onClick={() => copySql(displayedSql)}
                  className="inline-flex cursor-pointer items-center gap-1 rounded-md border-0 bg-surface-secondary px-2 py-1 text-[11px] font-medium text-foreground transition-colors hover:bg-surface-tertiary"
                >
                  {copiedSql ? (
                    <>
                      <Check className="h-3 w-3" aria-hidden="true" />
                      <span>已复制</span>
                    </>
                  ) : (
                    <>
                      <Copy className="h-3 w-3" aria-hidden="true" />
                      <span>复制 SQL</span>
                    </>
                  )}
                </button>
              </div>
              <pre className="bi-code-block">{displayedSql}</pre>
            </div>
          )}
        </section>
      )}

      {/* Footer provenance fingerprint hairline */}
      {(effectiveLineage?.modelVersion !== undefined ||
        effectiveLineage?.queryFingerprint ||
        effectiveLineage?.dataAsOf ||
        cached !== undefined) && (
        <div className="mono flex flex-wrap items-center gap-x-3 gap-y-1 text-[11px] text-muted">
          {effectiveLineage?.modelVersion !== undefined && effectiveLineage.modelVersion > 0 && (
            <span>模型 v{effectiveLineage.modelVersion}</span>
          )}
          {effectiveLineage?.queryFingerprint && (
            <span>指纹 {effectiveLineage.queryFingerprint.slice(0, 10)}</span>
          )}
          {effectiveLineage?.dataAsOf && <span>数据版本 {effectiveLineage.dataAsOf}</span>}
          {cached !== undefined && <span>{cached ? '命中缓存' : '实时计算'}</span>}
        </div>
      )}
    </div>
  )
}

function TraceExplorer({
  fields,
  metrics,
  steps,
  canInspect,
  technical,
  setTechnical,
}: {
  fields: FieldTrace[]
  metrics: MetricTrace[]
  steps: StepLineage[]
  canInspect: boolean
  technical: boolean
  setTechnical: (value: boolean) => void
}) {
  const [choice, setChoice] = useState({ scope: '', id: '' })
  const [table, setTable] = useState(false)
  const [full, setFull] = useState(false)
  const [stepId, setStepId] = useState('')
  const choices = steps.filter((s) => s.lineage.fields?.length)
  const step = choices.find((s) => s.nodeId === stepId) ?? choices[0]
  const activeFields = step?.lineage.fields ?? fields
  const activeMetrics = step?.lineage.metrics ?? metrics
  const scope =
    step?.nodeId ?? JSON.stringify(activeFields.map((f) => [f.dataset, f.fieldKey, f.rule]))
  const allowed = step ? !!step.sql : canInspect
  const physical = allowed && technical
  const toggle = (label: string, pressed: boolean, action: () => void) => (
    <button
      type="button"
      aria-pressed={pressed}
      onClick={action}
      className={`cursor-pointer rounded-md px-2 py-1 ${pressed ? 'bg-surface font-semibold text-foreground shadow-xs' : 'text-muted hover:text-foreground'}`}
    >
      {label}
    </button>
  )
  const body = (
    <section className="flex min-w-0 flex-col gap-2 text-xs" aria-label="取数字段溯源">
      <div className="flex flex-wrap items-center gap-2">
        <span className="mr-auto inline-flex items-center gap-1.5 font-semibold text-foreground">
          <Table2 size={14} aria-hidden="true" />
          取数字段溯源<span className="bi-num font-normal text-muted">({activeFields.length})</span>
        </span>
        <div className="rounded-lg bg-surface-secondary p-0.5">
          {toggle('血缘图', !table, () => setTable(false))}
          {toggle('明细表', table, () => setTable(true))}
        </div>
        {allowed && (
          <div className="rounded-lg bg-surface-secondary p-0.5">
            {toggle('业务模式', !physical, () => setTechnical(false))}
            {toggle('技术模式', physical, () => setTechnical(true))}
          </div>
        )}
        {!full && (
          <button
            type="button"
            className="inline-flex cursor-pointer items-center gap-1 p-1 text-muted hover:text-foreground"
            onClick={() => setFull(true)}
          >
            <Maximize2 size={13} aria-hidden="true" />
            全屏
          </button>
        )}
      </div>
      {choices.length > 1 && (
        <div className="flex flex-wrap gap-1">
          {choices.map((s, i) => (
            <span key={s.nodeId}>
              {toggle(i + 1 + ' · ' + s.title, step === s, () => setStepId(s.nodeId))}
            </span>
          ))}
        </div>
      )}
      {table ? (
        <FieldTraceTable fields={activeFields} showPhysical={physical} />
      ) : (
        <FieldGraph
          selected={choice.scope === scope ? choice.id : ''}
          select={(id) => setChoice({ scope, id })}
          fields={activeFields}
          metrics={activeMetrics}
          technical={physical}
          fullscreen={full}
        />
      )}
    </section>
  )
  return full ? (
    <BiDialog fullscreen title="字段溯源" onClose={() => setFull(false)}>
      {body}
    </BiDialog>
  ) : (
    body
  )
}

function FieldTraceTable({
  fields,
  showPhysical,
}: {
  fields: FieldTrace[]
  showPhysical: boolean
}) {
  return (
    <div className="overflow-x-auto rounded-xl border border-separator bg-background">
      <table className="w-full border-collapse text-xs" aria-label="取数字段明细">
        <thead>
          <tr className="border-b border-border text-left text-[11px] text-muted">
            <th scope="col" className="px-3 py-2 font-semibold whitespace-nowrap">
              角色
            </th>
            <th scope="col" className="px-3 py-2 font-semibold whitespace-nowrap">
              业务字段
            </th>
            {showPhysical && (
              <th scope="col" className="px-3 py-2 font-semibold whitespace-nowrap">
                来源表 · 列
              </th>
            )}
            <th scope="col" className="px-3 py-2 font-semibold">
              取数规则 / 条件
            </th>
          </tr>
        </thead>
        <tbody>
          {fields.map((f, idx) => {
            const meta = fieldRoleMeta(f.role)
            const roleClass =
              meta.tone === 'teal'
                ? 'bi-teal-chip text-[11px]'
                : meta.tone === 'policy'
                  ? 'inline-flex items-center rounded-md bg-warning-soft px-1.5 py-0.5 text-[11px] font-medium text-warning-soft-foreground'
                  : 'inline-flex items-center rounded-md bg-surface-secondary px-1.5 py-0.5 text-[11px] font-medium text-muted'
            return (
              <tr
                key={`${f.role}-${f.dataset}-${f.fieldKey}-${idx}`}
                className="border-b border-separator align-top last:border-b-0"
              >
                <td className="px-3 py-2 whitespace-nowrap">
                  <span className={roleClass}>{meta.label}</span>
                </td>
                <td className="px-3 py-2">
                  <div className="font-medium text-foreground">{f.fieldName}</div>
                  {f.datasetName && (
                    <div className="mt-0.5 text-[11px] text-muted">{f.datasetName}</div>
                  )}
                </td>
                {showPhysical && (
                  <td className="px-3 py-2">
                    <div className="mono text-[11.5px] text-foreground">
                      {f.calculated ? f.column : f.table ? `${f.table}.${f.column}` : f.column}
                    </div>
                    {f.calculated && (
                      <div className="mt-0.5 text-[10.5px] text-muted">计算字段表达式</div>
                    )}
                    {f.joinInfo && (
                      <div className="mono mt-0.5 text-[10.5px] text-muted">{f.joinInfo}</div>
                    )}
                  </td>
                )}
                <td className="px-3 py-2 leading-relaxed text-muted">
                  {fieldRule(f, showPhysical)}
                </td>
              </tr>
            )
          })}
        </tbody>
      </table>
    </div>
  )
}
