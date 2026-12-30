import { Button, Spinner } from '@heroui/react'
import { ArrowRight, BookOpen, Code2, Layers, ShieldCheck, Sparkles, Table2 } from 'lucide-react'
import { useCallback, useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  DUPLICATE_MATCH_LABEL,
  DUPLICATE_SUGGESTION_LABEL,
  type AiDraftResponse,
  type WorkbenchView,
} from '../../lib/workbench'
import { PageShell } from '../ui'
import { LogicalViewsPanel } from './LogicalViewsPanel'
import { YamlBundlePanel } from './YamlBundlePanel'

const TEMPLATES: { label: string; prompt: string }[] = [
  {
    label: '交易经营分析',
    prompt: '基于交易订单相关数据集，梳理核心成交指标、客单价、退款率及默认有效行过滤条件。',
  },
  {
    label: '库存与履约分析',
    prompt: '基于库存与履约数据集，梳理最新库存量、动销与履约时效指标，并核对重复口径。',
  },
  {
    label: '渠道流量转化',
    prompt: '基于流量与渠道数据集，梳理访客数、跳出率及渠道转化指标，避免与已有指标重复。',
  },
]

export function SemanticWorkbench({
  isSteward,
  onOpenDatasets,
  onOpenMetrics,
  onOpenSteward,
  onOpenDataset,
  onOpenMetric,
}: {
  isSteward: boolean
  onOpenDatasets: () => void
  onOpenMetrics: () => void
  onOpenSteward: () => void
  onOpenDataset: (key: string) => void
  onOpenMetric: (key: string) => void
}) {
  const [view, setView] = useState<WorkbenchView | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [activePanel, setActivePanel] = useState<'none' | 'draft' | 'views' | 'yaml'>('none')
  const [prompt, setPrompt] = useState('')
  const [draftBusy, setDraftBusy] = useState(false)
  const [draftError, setDraftError] = useState<string | null>(null)
  const [draft, setDraft] = useState<AiDraftResponse | null>(null)

  const reloadWorkbench = useCallback(() => {
    api.semanticWorkbench().then(
      (data) => setView(data),
      (e: Error) => setError(e.message),
    )
  }, [])

  useEffect(() => {
    reloadWorkbench()
  }, [reloadWorkbench])

  const generateDraft = async () => {
    setDraftBusy(true)
    setDraftError(null)
    try {
      const res = await api.semanticAiDraft({ prompt })
      setDraft(res)
    } catch (e) {
      setDraftError(e instanceof Error ? e.message : String(e))
    } finally {
      setDraftBusy(false)
    }
  }

  return (
    <PageShell>
      <div className="page-head">
        <div>
          <h2>语义工作台</h2>
          <p className="muted">
            统一查看当前权限内的语义资产概览、按业务域管理模型与指标，并通过 AI
            建模草案与防重检测进入受控评审流程。
          </p>
        </div>
      </div>

      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}

      {!view && !error ? (
        <p role="status" className="flex items-center gap-2 py-8 text-sm text-muted">
          <Spinner size="sm" />
          <span>加载语义资产概览…</span>
        </p>
      ) : view ? (
        <div className="flex flex-col gap-6">
          <section
            aria-label="语义资产概览"
            className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-7"
          >
            {[
              { label: '业务域', value: view.summary.domainCount },
              { label: '数据集', value: view.summary.datasetCount },
              { label: '逻辑视图', value: view.summary.logicalViewCount },
              { label: '指标', value: view.summary.metricCount },
              { label: '维度', value: view.summary.dimensionCount },
              { label: '业务对象', value: view.summary.ontologyObjectCount },
              { label: '待评审口径', value: view.summary.pendingReviewCount },
            ].map((item) => (
              <div key={item.label} className="rounded-xl border border-border bg-surface p-3.5">
                <div className="text-xs text-muted">{item.label}</div>
                <div className="bi-num mt-1 text-2xl font-semibold text-foreground">
                  {item.value}
                </div>
              </div>
            ))}
          </section>

          <section aria-label="快速开始" className="grid grid-cols-1 gap-3 md:grid-cols-3">
            <div className="flex flex-col justify-between gap-3 rounded-xl border border-border bg-surface p-4">
              <div>
                <div className="flex items-center gap-2 text-sm font-medium text-foreground">
                  <Sparkles className="h-4 w-4 text-[var(--bi-teal)]" aria-hidden="true" />
                  <span>AI 建模草案与防重</span>
                </div>
                <p className="mt-1.5 text-xs leading-relaxed text-muted">
                  描述业务场景，自动匹配可见数据集、建议默认表过滤与候选指标，并在创建前检测重复口径。
                </p>
              </div>
              <div className="flex flex-wrap gap-2">
                <Button
                  type="button"
                  size="sm"
                  variant="primary"
                  isDisabled={!isSteward}
                  onPress={() => setActivePanel((p) => (p === 'draft' ? 'none' : 'draft'))}
                >
                  {isSteward
                    ? activePanel === 'draft'
                      ? '收起草案面板'
                      : 'AI 建模草案'
                    : '仅数据管理员可用'}
                </Button>
                <Button
                  type="button"
                  size="sm"
                  variant="secondary"
                  onPress={() => setActivePanel((p) => (p === 'yaml' ? 'none' : 'yaml'))}
                >
                  <Code2 className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{activePanel === 'yaml' ? '收起 YAML' : 'YAML 双向同步'}</span>
                </Button>
              </div>
            </div>

            <div className="flex flex-col justify-between gap-3 rounded-xl border border-border bg-surface p-4">
              <div>
                <div className="flex items-center gap-2 text-sm font-medium text-foreground">
                  <Layers className="h-4 w-4 text-muted" aria-hidden="true" />
                  <span>数据集与独立逻辑视图</span>
                </div>
                <p className="mt-1.5 text-xs leading-relaxed text-muted">
                  接入物理表或可复用逻辑视图、配置主表与维表默认过滤下推、从生产 SQL
                  抽取规则并试编译发布。
                </p>
              </div>
              <div className="flex flex-wrap gap-2">
                <Button type="button" size="sm" variant="secondary" onPress={onOpenDatasets}>
                  <span>进入数据集</span>
                  <ArrowRight className="h-3.5 w-3.5" aria-hidden="true" />
                </Button>
                <Button
                  type="button"
                  size="sm"
                  variant="ghost"
                  onPress={() => setActivePanel((p) => (p === 'views' ? 'none' : 'views'))}
                >
                  <Table2 className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>{activePanel === 'views' ? '收起逻辑视图' : '逻辑视图'}</span>
                </Button>
              </div>
            </div>

            <div className="flex flex-col justify-between gap-3 rounded-xl border border-border bg-surface p-4">
              <div>
                <div className="flex items-center gap-2 text-sm font-medium text-foreground">
                  <BookOpen className="h-4 w-4 text-muted" aria-hidden="true" />
                  <span>指标目录与口径治理</span>
                </div>
                <p className="mt-1.5 text-xs leading-relaxed text-muted">
                  浏览已发布指标口径、新建原子/复合指标（带防重检测）、执行近 8
                  周试算对比与分级会签。
                </p>
              </div>
              <div className="flex flex-wrap gap-2">
                <Button type="button" size="sm" variant="secondary" onPress={onOpenMetrics}>
                  <span>指标目录</span>
                </Button>
                <Button type="button" size="sm" variant="ghost" onPress={onOpenSteward}>
                  <ShieldCheck className="h-3.5 w-3.5" aria-hidden="true" />
                  <span>口径治理</span>
                </Button>
              </div>
            </div>
          </section>

          {activePanel === 'views' && (
            <LogicalViewsPanel
              isSteward={isSteward}
              domains={view.domains}
              onChanged={reloadWorkbench}
            />
          )}

          {activePanel === 'yaml' && (
            <YamlBundlePanel isSteward={isSteward} onImported={reloadWorkbench} />
          )}

          {activePanel === 'draft' && isSteward && (
            <section
              aria-label="AI 建模草案面板"
              className="flex flex-col gap-3 rounded-xl border border-border bg-surface p-4"
            >
              <div className="flex flex-wrap items-center justify-between gap-2">
                <h3 className="text-sm font-medium text-foreground">
                  AI 建模草案（只读建议，不自动发布）
                </h3>
                <div className="flex flex-wrap gap-1.5">
                  {TEMPLATES.map((t) => (
                    <button
                      key={t.label}
                      type="button"
                      className="rounded-md border border-border bg-surface-secondary/50 px-2.5 py-1 text-xs text-foreground hover:bg-surface-secondary"
                      onClick={() => setPrompt(t.prompt)}
                    >
                      {t.label}
                    </button>
                  ))}
                </div>
              </div>
              <div className="field m-0 flex flex-col gap-1.5">
                <label htmlFor="wb-ai-prompt" className="text-xs font-medium text-foreground">
                  描述业务分析场景与所需指标
                </label>
                <textarea
                  id="wb-ai-prompt"
                  rows={3}
                  value={prompt}
                  placeholder="例如：梳理交易订单数据集的核心成交额、退款指标以及无效订单默认过滤条件…"
                  onChange={(e) => setPrompt(e.target.value)}
                />
              </div>
              <div className="flex items-center gap-2">
                <Button
                  type="button"
                  size="sm"
                  variant="primary"
                  isDisabled={draftBusy}
                  onPress={() => void generateDraft()}
                >
                  {draftBusy ? '分析元数据中…' : '生成建模草案'}
                </Button>
                {draftError && (
                  <span role="alert" className="text-xs text-[var(--danger)]">
                    {draftError}
                  </span>
                )}
              </div>

              {draft && (
                <div className="mt-2 flex flex-col gap-4 border-t border-separator pt-3">
                  {draft.notices.map((n, idx) => (
                    <p key={idx} className="m-0 text-xs text-muted">
                      {n}
                    </p>
                  ))}

                  {draft.matchedDatasets.length > 0 && (
                    <div>
                      <h4 className="mb-2 text-xs font-semibold text-foreground">
                        匹配数据集（{draft.matchedDatasets.length}）
                      </h4>
                      <div className="flex flex-wrap gap-2">
                        {draft.matchedDatasets.map((ds) => (
                          <button
                            key={ds.key}
                            type="button"
                            className="rounded-lg border border-border bg-surface-secondary/40 px-3 py-1.5 text-left text-xs hover:bg-surface-secondary"
                            onClick={() => onOpenDataset(ds.key)}
                          >
                            <span className="font-medium text-foreground">{ds.name}</span>{' '}
                            <span className="mono text-muted">({ds.key})</span> ·{' '}
                            <span className="bi-num text-muted">{ds.fieldCount} 字段</span>
                            {ds.baseFilterCount > 0 && (
                              <span className="ml-1.5 text-[var(--bi-teal)]">
                                已设 {ds.baseFilterCount} 条默认过滤
                              </span>
                            )}
                          </button>
                        ))}
                      </div>
                    </div>
                  )}

                  {draft.suggestedBaseFilters.length > 0 && (
                    <div>
                      <h4 className="mb-2 text-xs font-semibold text-foreground">
                        建议数据集默认过滤（下推至 JOIN 前）
                      </h4>
                      <ul className="m-0 flex list-none flex-col gap-1.5 p-0 text-xs">
                        {draft.suggestedBaseFilters.map((f, i) => (
                          <li
                            key={`${f.datasetKey}-${f.fieldKey}-${i}`}
                            className="rounded-lg border border-border bg-surface-secondary/30 px-3 py-2"
                          >
                            <span className="font-medium text-foreground">{f.datasetName}</span> ·{' '}
                            <span className="mono">{f.fieldKey}</span>（{f.fieldName}）：
                            <span className="text-muted">{f.rationale}</span>
                          </li>
                        ))}
                      </ul>
                    </div>
                  )}

                  {draft.suggestedMetrics.length > 0 && (
                    <div>
                      <h4 className="mb-2 text-xs font-semibold text-foreground">
                        候选指标与防重检测（{draft.suggestedMetrics.length}）
                      </h4>
                      <table className="bi-table w-full text-xs">
                        <thead>
                          <tr>
                            <th scope="col">候选指标</th>
                            <th scope="col">来源数据集 / 字段</th>
                            <th scope="col">防重检测结果</th>
                          </tr>
                        </thead>
                        <tbody>
                          {draft.suggestedMetrics.map((m) => (
                            <tr key={m.suggestedKey}>
                              <td>
                                <div className="font-medium text-foreground">{m.suggestedName}</div>
                                <div className="mono text-muted">{m.suggestedKey}</div>
                              </td>
                              <td>
                                <div>{m.datasetName}</div>
                                <div className="mono text-muted">
                                  {m.function}({m.fieldKey})
                                </div>
                              </td>
                              <td>
                                {m.duplicates.length === 0 ? (
                                  <span className="text-[var(--bi-teal)]">
                                    未发现重复指标，可新建
                                  </span>
                                ) : (
                                  <div className="flex flex-col gap-1">
                                    {m.duplicates.map((d) => (
                                      <div
                                        key={d.metricKey}
                                        className="flex flex-wrap items-center gap-1.5"
                                      >
                                        <span className="font-medium text-foreground">
                                          {DUPLICATE_MATCH_LABEL[d.matchType]}
                                        </span>
                                        <button
                                          type="button"
                                          className="bi-link-btn"
                                          onClick={() => onOpenMetric(d.metricKey)}
                                        >
                                          {d.metricName} ({d.metricKey})
                                        </button>
                                        <span className="text-muted">
                                          · {DUPLICATE_SUGGESTION_LABEL[d.suggestion]}
                                        </span>
                                      </div>
                                    ))}
                                  </div>
                                )}
                              </td>
                            </tr>
                          ))}
                        </tbody>
                      </table>
                    </div>
                  )}
                </div>
              )}
            </section>
          )}

          <section aria-label="业务域">
            <div className="mb-3 flex items-center justify-between">
              <h3 className="m-0 text-sm font-semibold text-foreground">
                业务域（<span className="bi-num">{view.domains.length}</span>）
              </h3>
              <span className="text-xs text-muted">语义快照版本 v{view.version}</span>
            </div>
            {view.domains.length === 0 ? (
              <p className="empty">当前权限内暂无可见业务域。</p>
            ) : (
              <div className="grid grid-cols-1 gap-3 md:grid-cols-2 lg:grid-cols-3">
                {view.domains.map((d) => (
                  <div
                    key={d.key}
                    className="flex flex-col justify-between gap-3 rounded-xl border border-border bg-surface p-4"
                  >
                    <div>
                      <div className="flex items-baseline justify-between gap-2">
                        <span className="text-sm font-semibold text-foreground">{d.name}</span>
                        <span className="mono text-xs text-muted">{d.key}</span>
                      </div>
                      <dl className="props mt-3 grid grid-cols-2 gap-x-4 gap-y-1.5 text-xs">
                        <div>
                          <dt className="text-muted">数据集</dt>
                          <dd className="bi-num font-medium text-foreground">{d.datasetCount}</dd>
                        </div>
                        <div>
                          <dt className="text-muted">指标</dt>
                          <dd className="bi-num font-medium text-foreground">{d.metricCount}</dd>
                        </div>
                        <div>
                          <dt className="text-muted">维度</dt>
                          <dd className="bi-num font-medium text-foreground">{d.dimensionCount}</dd>
                        </div>
                        <div>
                          <dt className="text-muted">对象 / 关系</dt>
                          <dd className="bi-num font-medium text-foreground">
                            {d.ontologyObjectCount} / {d.ontologyRelationCount}
                          </dd>
                        </div>
                      </dl>
                      {d.sampleMetrics.length > 0 && (
                        <div className="mt-2.5 flex flex-wrap gap-1">
                          {d.sampleMetrics.map((name) => (
                            <span key={name} className="tag">
                              {name}
                            </span>
                          ))}
                        </div>
                      )}
                    </div>
                    <div className="flex items-center gap-3 border-t border-separator pt-2.5 text-xs">
                      <button type="button" className="bi-link-btn" onClick={onOpenDatasets}>
                        查看数据集
                      </button>
                      <button type="button" className="bi-link-btn" onClick={onOpenMetrics}>
                        查看指标
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </section>
        </div>
      ) : null}
    </PageShell>
  )
}
