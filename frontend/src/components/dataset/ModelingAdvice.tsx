import { Button } from '@heroui/react'
import { DatabaseZap, FileCode2, WandSparkles } from 'lucide-react'
import { useRef, useState } from 'react'
import { api } from '../../lib/api'
import { ROLE_LABEL, type DatasetSpec } from '../../lib/dataset'
import { formatTime } from '../../lib/datasource'
import {
  countExtractedRules,
  formatDriftSummary,
  formatFallbackSummary,
  formatNullRate,
  relationEvidence,
  suggestedChoices,
  type Advice,
  type FieldValueProfile,
  type RuleDriftReport,
  type RuleSuggestionResponse,
} from '../../lib/modelAdvice'
import { Field } from '../Field'
import { BiDialog } from '../ui'
import type { EditorContext } from './DatasetEditor'

const statuses = { READY: '可采用', REVIEW: '待核实', BLOCKED: '已阻止' }
type Review = { draft: DatasetSpec; version: number; plan: Advice }

export function ModelingAdvice({
  ctx,
  clearChecks,
}: {
  ctx: EditorContext
  clearChecks: () => void
}) {
  const { draft, setDraft, datasetKey, view } = ctx
  const [review, show] = useState<Review>()
  const [picked, choose] = useState<string[]>([])
  const [undo, remember] = useState<{ before: DatasetSpec; after: DatasetSpec }>()
  const [message, fail] = useState('')
  const [busy, working] = useState(false)
  const [profiles, setProfiles] = useState<FieldValueProfile[]>([])
  const [profileBusy, setProfileBusy] = useState(false)
  const [profileError, setProfileError] = useState('')
  const [referenceSql, setReferenceSql] = useState('')
  const [ruleResult, setRuleResult] = useState<RuleSuggestionResponse>()
  const [selectedRuleAliases, setSelectedRuleAliases] = useState<string[]>([])
  const [driftReport, setDriftReport] = useState<RuleDriftReport>()
  const [ruleStatus, setRuleStatus] = useState('')
  const [ruleBusy, setRuleBusy] = useState(false)
  const [ruleError, setRuleError] = useState('')
  const epoch = useRef(0)
  const close = () => {
    epoch.current++
    show(undefined)
    working(false)
    fail('')
    setProfileError('')
    setRuleError('')
    setRuleStatus('')
  }
  const inspect = async () => {
    const id = ++epoch.current
    working(true)
    fail('')
    try {
      const plan = await api.datasets.discover(datasetKey, view.version, draft)
      if (epoch.current !== id) return
      show({ draft, version: view.version, plan })
      choose(suggestedChoices(plan, draft))
      setProfiles([])
      setRuleResult(undefined)
      setSelectedRuleAliases([])
      setDriftReport(undefined)
      setRuleStatus('')
      setProfileError('')
      setRuleError('')
      void api.datasets
        .listValueProfiles(datasetKey)
        .then((list) => {
          if (epoch.current === id) setProfiles(list)
        })
        .catch(() => undefined)
      void api.datasets
        .checkRuleDrift(datasetKey)
        .then((report) => {
          if (epoch.current === id) setDriftReport(report)
        })
        .catch(() => undefined)
    } catch (e) {
      if (epoch.current === id) fail((e as Error).message)
    } finally {
      if (epoch.current === id) working(false)
    }
  }
  const refreshProfiles = async () => {
    const id = epoch.current
    setProfileBusy(true)
    setProfileError('')
    try {
      const next = await api.datasets.refreshValueProfiles(datasetKey)
      if (epoch.current === id) setProfiles(next)
    } catch (e) {
      if (epoch.current === id) setProfileError((e as Error).message)
    } finally {
      if (epoch.current === id) setProfileBusy(false)
    }
  }
  const extractRules = async () => {
    if (!referenceSql.trim()) {
      setRuleError('请输入只读参考 SQL')
      return
    }
    const id = epoch.current
    setRuleBusy(true)
    setRuleError('')
    setRuleStatus('')
    try {
      const trimmed = referenceSql.trim()
      const res = await api.datasets.extractRules(datasetKey, trimmed, 'reference_sql')
      if (epoch.current !== id) return
      setRuleResult(res)
      setSelectedRuleAliases(res.rules.caseGroups.map((g) => g.targetAlias))
      void api.datasets
        .checkRuleDrift(datasetKey, trimmed)
        .then((report) => {
          if (epoch.current === id) setDriftReport(report)
        })
        .catch(() => undefined)
    } catch (e) {
      if (epoch.current === id) setRuleError((e as Error).message)
    } finally {
      if (epoch.current === id) setRuleBusy(false)
    }
  }
  const adoptSelectedRules = async () => {
    if (!ruleResult || !selectedRuleAliases.length || ruleBusy || busy) return
    const id = epoch.current
    setRuleBusy(true)
    setRuleError('')
    setRuleStatus('')
    try {
      const res = await api.datasets.adoptRules(
        datasetKey,
        draft,
        referenceSql.trim(),
        ruleResult.sourceReference,
        selectedRuleAliases,
      )
      if (epoch.current !== id) return
      clearChecks()
      setDraft(res.draft)
      remember({ before: draft, after: res.draft })
      setRuleStatus(
        `已采纳 ${res.adoptedFields.length} 条计算字段（${res.adoptedFields.join('、')}）至当前草稿并登记溯源指纹 ${res.sourceSqlHash}，尚未保存。`,
      )
      void api.datasets
        .checkRuleDrift(datasetKey, referenceSql.trim())
        .then((report) => {
          if (epoch.current === id) setDriftReport(report)
        })
        .catch(() => undefined)
    } catch (e) {
      if (epoch.current === id) setRuleError((e as Error).message)
    } finally {
      if (epoch.current === id) setRuleBusy(false)
    }
  }
  const stale = review && (draft !== review.draft || view.version !== review.version)
  const apply = async () => {
    if (!review || stale || busy || !picked.length) return
    const id = ++epoch.current
    working(true)
    fail('')
    try {
      const next = await api.datasets.adopt(
        datasetKey,
        review.version,
        draft,
        review.plan.signature,
        picked,
      )
      if (epoch.current !== id) return
      clearChecks()
      setDraft(next)
      remember({ before: draft, after: next })
      close()
    } catch (e) {
      if (epoch.current === id) fail((e as Error).message)
    } finally {
      if (epoch.current === id) working(false)
    }
  }
  const option = (id: string, label: string, disabled = false) => (
    <label className="bi-choice min-w-0 break-words">
      <input
        type="checkbox"
        disabled={disabled || busy}
        checked={picked.includes(id)}
        onChange={(e) =>
          choose(e.target.checked ? [...picked, id] : picked.filter((x) => x !== id))
        }
      />
      {label}
    </label>
  )
  const plan = review?.plan
  const error = message && (
    <p role="alert" className="m-0 text-sm text-danger">
      {message}
    </p>
  )
  return (
    <section className="mb-4 flex min-w-0 flex-col gap-3" aria-label="自动建模">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <strong className="text-sm">建模建议</strong>
          <p className="mt-1 mb-0 text-xs text-muted">
            根据主表结构提取业务含义，检查同源表的关联键。采用后仍需保存、检查和发布。
          </p>
        </div>
        <Button size="sm" variant="secondary" isDisabled={busy} onPress={() => void inspect()}>
          <WandSparkles className="h-4 w-4" aria-hidden="true" />
          {busy ? '分析中…' : '自动分析'}
        </Button>
      </div>
      {undo && undo.after === draft && (
        <div
          className="flex flex-wrap items-center justify-between gap-2 rounded-lg bg-surface-secondary px-3 py-2 text-sm"
          role="status"
        >
          已加入当前草稿，尚未保存。
          <Button
            size="sm"
            variant="ghost"
            onPress={() => {
              setDraft(undo.before)
              remember(undefined)
              clearChecks()
            }}
          >
            撤销本次采用
          </Button>
        </div>
      )}
      <Field label="行粒度" hint="描述主表每一行代表什么，例如“省份 × 渠道 × 日”。">
        {(id) => (
          <input
            id={id}
            className="bi-input w-full"
            value={draft.grain}
            maxLength={256}
            onChange={(e) => setDraft({ ...draft, grain: e.target.value })}
          />
        )}
      </Field>
      {!review && error}
      {plan && (
        <BiDialog
          wide
          title="自动建模建议"
          subtitle={
            draft.base.table +
            ' · ' +
            plan.kind +
            (plan.syncedAt ? ' · 元数据同步于 ' + formatTime(plan.syncedAt) : '')
          }
          onClose={close}
          footer={
            <>
              <span className="mr-auto text-xs text-muted">
                已选 <span className="bi-num">{picked.length}</span> 项
              </span>
              <Button variant="ghost" size="sm" onPress={close}>
                取消
              </Button>
              <Button
                variant="primary"
                size="sm"
                isDisabled={busy || !picked.length || Boolean(stale)}
                onPress={() => void apply()}
              >
                {busy ? '正在复核…' : '采用到草稿'}
              </Button>
            </>
          }
        >
          <div className="flex min-w-0 flex-col gap-4 text-sm">
            {stale && (
              <p role="alert" className="text-danger">
                草稿已变化，请关闭并重新分析。
              </p>
            )}
            {error}
            {plan.warnings.map((w) => (
              <p className="m-0 text-xs text-muted" key={w}>
                {w}
              </p>
            ))}
            <div className="rounded-xl bg-surface-secondary px-4 py-3">
              <div className="bi-choice-group">
                {plan.grain && !draft.grain.trim() ? (
                  option('grain', '行粒度 · ' + plan.grain)
                ) : (
                  <span>行粒度 · {draft.grain || '暂无可靠依据'}</span>
                )}
              </div>
              <div className="mt-1 text-xs text-muted">{plan.grainBasis}</div>
              {plan.timeField && !draft.timeField ? (
                <div className="bi-choice-group mt-2">
                  {option('time', '主时间字段 · ' + plan.timeField)}
                </div>
              ) : (
                <div className="mt-2 text-xs">主时间字段 · {draft.timeField || '待确认'}</div>
              )}
            </div>
            <section aria-label="指标建议">
              <h4 className="mt-0 mb-2 text-sm font-semibold">指标建议</h4>
              {!plan.metrics.length && (
                <p className="m-0 text-xs text-muted">
                  暂无可新增的确定性聚合，请在指标页核对业务口径。
                </p>
              )}
              {plan.metrics.map((m) => (
                <div key={m.key} className="mb-2">
                  <div className="bi-choice-group">
                    {option(
                      'metric:' + m.key,
                      m.name +
                        ' · SUM(' +
                        m.aggregation?.field +
                        ')' +
                        (m.unit ? ' · ' + m.unit : ''),
                    )}
                  </div>
                  <p className="my-1 pl-6 text-xs text-muted">
                    {m.description} · {m.key}
                  </p>
                </div>
              ))}
            </section>
            <section aria-label="关联建议">
              <h4 className="mt-0 mb-2 text-sm font-semibold">关联建议</h4>
              {!plan.relations.length && (
                <p className="m-0 text-xs text-muted">
                  没有发现可核对的同源候选。仍可手工添加关联。
                </p>
              )}
              {plan.relations.map((r) => (
                <article key={r.id} aria-label={r.table} className="border-t border-separator py-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <div className="bi-choice-group">
                      {option('join:' + r.id, r.table + ' · ' + r.role, r.status !== 'READY')}
                    </div>
                    <span className={r.status === 'BLOCKED' ? 'text-danger' : 'text-muted'}>
                      {statuses[r.status]}
                    </span>
                  </div>
                  <div className="mt-1 pl-6 text-xs leading-relaxed break-words">
                    <div className="mono">
                      {r.keys
                        .map(
                          (k) =>
                            draft.base.table +
                            '.' +
                            k.baseColumn +
                            ' = ' +
                            r.table +
                            '.' +
                            k.lookupColumn,
                        )
                        .join(' 且 ')}
                    </div>
                    <div>
                      {r.basis} · {relationEvidence(r)} · {r.elapsedMs} ms
                    </div>
                    <div className="text-muted">{r.reason}</div>
                  </div>
                </article>
              ))}
            </section>
            <details>
              <summary className="cursor-pointer text-sm font-semibold">
                字段与业务概念 · {plan.fields.length} 列
              </summary>
              <div className="mt-2 overflow-x-auto">
                <table aria-label="字段概念" className="bi-table">
                  <thead>
                    <tr>
                      <th>字段</th>
                      <th>结构</th>
                      <th>业务名称</th>
                      <th>角色</th>
                      <th>依据</th>
                    </tr>
                  </thead>
                  <tbody>
                    {plan.fields.map((f) => (
                      <tr key={f.key}>
                        <td className="mono">{f.key}</td>
                        <td>
                          <span className="mono">{f.dataType}</span>
                          <div className="text-xs text-muted">
                            {f.primaryPosition
                              ? '主键第 ' + f.primaryPosition + ' 列'
                              : f.nullable
                                ? '可空'
                                : '非空'}
                          </div>
                        </td>
                        <td>
                          {f.rename ? (
                            <div className="bi-choice-group">
                              {option('field:' + f.key, f.name)}
                            </div>
                          ) : (
                            f.name
                          )}
                        </td>
                        <td>{ROLE_LABEL[f.role]}</td>
                        <td>
                          {f.reason}
                          {f.dimension ? ' · ' + f.dimension : ''}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            </details>
            <details className="border-t border-separator pt-3">
              <summary className="cursor-pointer text-sm font-semibold">
                值域画像与兜底值检测 · {profiles.length} 列
              </summary>
              <div className="mt-3 flex flex-col gap-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <p className="m-0 text-xs text-muted">
                    按租户隔离采集脱敏统计量（敏感列仅统计行数与空值率，不采样任何原值），自动检出
                    -1 / UNKNOWN 等兜底编码。
                  </p>
                  <Button
                    size="sm"
                    variant="secondary"
                    isDisabled={profileBusy || busy}
                    onPress={() => void refreshProfiles()}
                  >
                    <DatabaseZap className="h-3.5 w-3.5" aria-hidden="true" />
                    {profileBusy ? '采集中…' : '刷新值域画像'}
                  </Button>
                </div>
                {profileError && (
                  <p role="alert" className="m-0 text-xs text-danger">
                    {profileError}
                  </p>
                )}
                {profiles.length > 0 ? (
                  <div className="overflow-x-auto">
                    <table aria-label="值域画像" className="bi-table">
                      <thead>
                        <tr>
                          <th>字段</th>
                          <th>样本 / 空值率</th>
                          <th>去重基数</th>
                          <th>兜底值与分布说明</th>
                        </tr>
                      </thead>
                      <tbody>
                        {profiles.map((p) => {
                          const summary = formatFallbackSummary(p)
                          const topPreview =
                            !p.protectedColumn && p.topValues.length > 0
                              ? p.topValues
                                  .slice(0, 4)
                                  .map((v) => v.value)
                                  .join('、')
                              : ''
                          return (
                            <tr key={p.columnName}>
                              <td className="mono">{p.columnName}</td>
                              <td className="bi-num">
                                {p.sampledRows} / {formatNullRate(p)}
                              </td>
                              <td className="bi-num">{p.distinctCount}</td>
                              <td className="text-xs">
                                {summary && (
                                  <div className={p.protectedColumn ? 'text-muted' : 'font-medium'}>
                                    {summary}
                                  </div>
                                )}
                                {topPreview && (
                                  <div className="text-muted">常见值：{topPreview}</div>
                                )}
                                {!summary && !topPreview && (
                                  <span className="text-muted">高基数或暂无分布摘要</span>
                                )}
                              </td>
                            </tr>
                          )
                        })}
                      </tbody>
                    </table>
                  </div>
                ) : (
                  <p className="m-0 text-xs text-muted">
                    尚未生成值域画像，可点击「刷新值域画像」按需采集。
                  </p>
                )}
              </div>
            </details>
            <details className="border-t border-separator pt-3">
              <summary className="cursor-pointer text-sm font-semibold">
                从生产 SQL 抽取业务规则
                {ruleResult ? ` · 已校验 ${countExtractedRules(ruleResult.rules)} 条` : ''}
              </summary>
              <div className="mt-3 flex flex-col gap-3">
                <Field
                  label="参考只读 SQL"
                  hint="仅基于 Apache Calcite 静态解析 AST 并执行三道关防幻觉校验，绝不执行 SQL。"
                >
                  {(id) => (
                    <textarea
                      id={id}
                      className="bi-input mono w-full"
                      rows={4}
                      placeholder="粘贴线上只读 SELECT 语句（支持 CASE WHEN、WHERE 过滤、JOIN 与指标聚合）"
                      value={referenceSql}
                      onChange={(e) => setReferenceSql(e.target.value)}
                    />
                  )}
                </Field>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="text-xs text-muted">
                    {ruleResult
                      ? `源码指纹 ${ruleResult.rules.sourceSqlHash} · 通过 ${countExtractedRules(ruleResult.rules)} 条 · 拦截 ${ruleResult.rejected.length} 条`
                      : '仅允许引用当前数据源已同步的物理表'}
                  </span>
                  <Button
                    size="sm"
                    variant="secondary"
                    isDisabled={ruleBusy || busy}
                    onPress={() => void extractRules()}
                  >
                    <FileCode2 className="h-3.5 w-3.5" aria-hidden="true" />
                    {ruleBusy ? '解析校验中…' : '静态抽取并校验'}
                  </Button>
                </div>
                {ruleError && (
                  <p role="alert" className="m-0 text-xs text-danger">
                    {ruleError}
                  </p>
                )}
                {driftReport && driftReport.hasDrift && (
                  <p
                    role="status"
                    className="m-0 border-l-3 border-danger bg-surface-secondary px-3 py-2 text-xs text-foreground"
                  >
                    {formatDriftSummary(driftReport)}
                  </p>
                )}
                {ruleStatus && (
                  <p
                    role="status"
                    className="m-0 rounded-lg bg-surface-secondary px-3 py-2 text-xs text-foreground"
                  >
                    {ruleStatus}
                  </p>
                )}
                {ruleResult && (
                  <div className="flex flex-col gap-2 rounded-xl bg-surface-secondary px-4 py-3 text-xs">
                    {ruleResult.rules.caseGroups.length > 0 && (
                      <div>
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <strong>CASE WHEN 规则组（{ruleResult.rules.caseGroups.length}）</strong>
                          <Button
                            size="sm"
                            variant="primary"
                            isDisabled={ruleBusy || busy || selectedRuleAliases.length === 0}
                            onPress={() => void adoptSelectedRules()}
                          >
                            采纳选中规则到草稿（{selectedRuleAliases.length}）
                          </Button>
                        </div>
                        {ruleResult.rules.caseGroups.map((g) => (
                          <div key={g.nodeFingerprint} className="mt-2 pl-1">
                            <div className="bi-choice-group">
                              <label className="bi-choice min-w-0 break-words">
                                <input
                                  type="checkbox"
                                  disabled={ruleBusy || busy}
                                  checked={selectedRuleAliases.includes(g.targetAlias)}
                                  onChange={(e) =>
                                    setSelectedRuleAliases((prev) =>
                                      e.target.checked
                                        ? [...prev, g.targetAlias]
                                        : prev.filter((x) => x !== g.targetAlias),
                                    )
                                  }
                                />
                                <span className="mono">{g.targetAlias}</span>
                                <span className="text-muted">
                                  · {g.branches.length} 个分支
                                  {g.elseActionSql ? ` · ELSE ${g.elseActionSql}` : ''}
                                </span>
                              </label>
                            </div>
                            {g.branches.map((b) => (
                              <div key={b.branchFingerprint} className="mono pl-6 text-muted">
                                #{b.branchOrder} WHEN {b.conditionSql} THEN {b.actionSql}
                              </div>
                            ))}
                          </div>
                        ))}
                      </div>
                    )}
                    {ruleResult.rules.filters.length > 0 && (
                      <div>
                        <strong>静态业务过滤（{ruleResult.rules.filters.length}）</strong>
                        {ruleResult.rules.filters.map((f) => (
                          <div key={f.nodeFingerprint} className="mono mt-1 pl-2 text-muted">
                            {f.columnName} {f.operator} {f.values.join(', ')}
                          </div>
                        ))}
                      </div>
                    )}
                    {ruleResult.rules.joins.length > 0 && (
                      <div>
                        <strong>等值关联依据（{ruleResult.rules.joins.length}）</strong>
                        {ruleResult.rules.joins.map((j) => (
                          <div key={j.nodeFingerprint} className="mono mt-1 pl-2 text-muted">
                            {j.joinType} {j.leftTable}({j.leftColumns.join(', ')}) = {j.rightTable}(
                            {j.rightColumns.join(', ')})
                          </div>
                        ))}
                      </div>
                    )}
                    {ruleResult.rules.metricFormulas.length > 0 && (
                      <div>
                        <strong>
                          指标聚合 / 比率公式（{ruleResult.rules.metricFormulas.length}）
                        </strong>
                        {ruleResult.rules.metricFormulas.map((m) => (
                          <div key={m.nodeFingerprint} className="mono mt-1 pl-2 text-muted">
                            {m.targetAlias}: {m.aggregation}({m.expressionSql}
                            {m.denominatorSql ? ` / ${m.denominatorSql}` : ''})
                          </div>
                        ))}
                      </div>
                    )}
                    {ruleResult.rules.skippedReasons.length > 0 && (
                      <div className="text-muted">
                        跳过说明：{ruleResult.rules.skippedReasons.join('；')}
                      </div>
                    )}
                  </div>
                )}
              </div>
            </details>
          </div>
        </BiDialog>
      )}
    </section>
  )
}
