import { Button } from '@heroui/react'
import { BookOpen, Plus } from 'lucide-react'
import { useRef, useState } from 'react'
import { api } from '../lib/api'
import { formatTime } from '../lib/datasource'
import {
  canApprove,
  availableTopics,
  topics,
  modes,
  type Topic,
  lines,
  problem,
  type Concept,
  type HintReplay,
  type Proposal,
  type Workspace,
  type Release,
  type Book,
} from '../lib/hints'
import { Field } from './Field'
import { RecallSettings } from './RecallSettings'
import { KnowledgeGaps } from './KnowledgeGaps'
import type { BiDialogProps } from './ui/BiDialog'
import { BiDialog, BiSelect } from './ui'

const stateLabels = {
  DRAFT: '待回放',
  BLOCKED: '回放未通过',
  READY: '待审批',
  REJECTED: '已驳回',
  PUBLISHED: '已发布',
}
const modeLabels = {
  ACTIVE: '发布后用于问数',
  SHADOW: '影子模式，仅比较效果，不改变问数结果',
  OFF: '建议已关闭，发布不会改变问数结果',
}
const empty: Concept = {
  id: '',
  name: '',
  metric: '',
  definition: '',
  source: '',
  phrases: [],
  positive: [],
  negative: [],
  enabled: true,
}
type Panel =
  | { kind: 'edit'; concept: Concept; proposal?: Proposal }
  | { kind: 'proposal'; p: Proposal; run?: HintReplay }
  | { kind: 'version'; v: Release }
const metric = (w: Workspace, key: string) => w.metrics.find((m) => m.key === key)?.name ?? key
const requestId = () => Array.from(crypto.getRandomValues(new Uint32Array(4))).join('-')

function Domains({
  w,
  value,
  onChange,
}: {
  w: Workspace
  value: string
  onChange: (value: string) => void
}) {
  const visible = new Map(w.metrics.map((m) => [m.domain, m.domainName]))
  return (
    <BiSelect aria-label="业务域" value={value} onChange={(e) => onChange(e.target.value)}>
      <option value="">全部业务域</option>
      {Array.from(visible, ([key, name]) => (
        <option value={key} key={key}>
          {name}
        </option>
      ))}
    </BiSelect>
  )
}

function Editor({
  w,
  c,
  onSave,
  busy,
}: {
  w: Workspace
  c: Concept
  onSave: (value: Concept) => void
  busy: boolean
}) {
  const [form, set] = useState({
    ...c,
    phrases: c.phrases.join('\n'),
    positive: c.positive.join('\n'),
    negative: c.negative.join('\n'),
  })
  const [domain, setDomain] = useState(w.metrics.find((m) => m.key === c.metric)?.domain ?? '')
  const selected = w.metrics.find((m) => m.key === form.metric)
  const [message, invalid] = useState('')
  const field = (
    label: string,
    key: 'definition' | 'name' | 'source' | 'phrases' | 'positive' | 'negative',
    placeholder: string,
    maxLength: number,
    multi = false,
  ) => (
    <Field label={label}>
      {(id) => {
        const input = {
          id,
          placeholder,
          maxLength,
          value: form[key],
          className: 'bi-input w-full',
          onChange: (e: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
            set({ ...form, [key]: e.target.value })
            invalid('')
          },
        }
        return multi ? <textarea {...input} rows={3} /> : <input {...input} />
      }}
    </Field>
  )
  return (
    <form
      id="bi-hint-editor"
      className="flex flex-col gap-4"
      onSubmit={(event) => {
        event.preventDefault()
        const value: Concept = {
          id: c.id,
          name: form.name.trim(),
          source: form.source.trim(),
          definition: form.definition.trim(),
          metric: form.metric,
          topic: form.topic ?? null,
          enabled: form.enabled,
          phrases: lines(form.phrases),
          positive: lines(form.positive),
          negative: lines(form.negative),
        }
        const error = problem(value)
        if (error) {
          invalid(error)
          return
        }
        if (!busy) onSave(value)
      }}
    >
      <div className="bi-form-grid-2">
        {field('概念名称', 'name', '例如 仓储结余', 40)}
        <div className="flex min-w-0 flex-col gap-1">
          <span className="text-sm">业务域</span>
          <Domains
            w={w}
            value={domain}
            onChange={(value) => {
              setDomain(value)
              if (value && selected?.domain !== value) set({ ...form, metric: '', topic: null })
              invalid('')
            }}
          />
        </div>
        <Field label="目标指标">
          {(id) => (
            <BiSelect
              id={id}
              value={form.metric}
              onChange={(e) => {
                set({ ...form, metric: e.target.value, topic: null })
                invalid('')
              }}
            >
              <option value="">选择可查询指标</option>
              {w.metrics
                .filter((m) => !domain || m.domain === domain)
                .map((m) => (
                  <option key={m.key} value={m.key}>
                    {m.name} · {m.unit} · {m.caliber}
                  </option>
                ))}
            </BiSelect>
          )}
        </Field>
        <Field
          label="组合主题"
          hint={selected ? '归属业务域为' + selected.domainName : '先选择目标指标'}
        >
          {(id, desc) => (
            <BiSelect
              id={id}
              aria-describedby={desc}
              disabled={!selected}
              value={form.topic ?? ''}
              onChange={(e) => set({ ...form, topic: (e.target.value as Topic) || null })}
            >
              <option value="">仅匹配触发短语</option>
              {availableTopics(selected?.unit).map((k) => (
                <option key={k} value={k}>
                  {topics[k]}
                </option>
              ))}
            </BiSelect>
          )}
        </Field>
      </div>
      {form.topic && (
        <p className="m-0 text-xs text-muted">
          组合主题还会匹配词表外的问法。请在正反例中加入未收录的说法，核对推荐范围。
        </p>
      )}
      {field('业务定义', 'definition', '将展示给问数用户，请说明统计范围和计量单位', 80)}
      {field('口径依据', 'source', '例如 仓储部月末盘点规范', 80)}
      {field('触发短语（每行一个）', 'phrases', '压仓量\n尾仓量', 660, true)}
      <fieldset className="m-0 min-w-0 rounded-xl border border-border px-4 py-3">
        <legend className="px-1 text-sm font-medium">回放题集</legend>
        <p className="mt-0 mb-3 text-xs leading-relaxed text-muted">
          每行一个脱敏问法，正反例各 1–6
          条。正例需覆盖所有短语。例题只供评测，不会自动变成短语或发送给模型。
        </p>
        <div className="bi-form-grid-2">
          {field('正例 · 应能查到目标指标', 'positive', '上周各大区压仓量', 730, true)}
          {field('反例 · 不应推荐目标指标', 'negative', '上周压仓量金额', 730, true)}
        </div>
      </fieldset>
      {c.id && w.active.concepts.some((x) => x.id === c.id) && (
        <div className="bi-choice-group">
          <label className="bi-choice">
            <input
              type="checkbox"
              checked={form.enabled}
              onChange={(e) => set({ ...form, enabled: e.target.checked })}
            />
            启用此概念
          </label>
        </div>
      )}
      {message && (
        <p className="m-0 text-sm text-danger" role="alert">
          {message}
        </p>
      )}
    </form>
  )
}

function Concepts({ book, w }: { book: Book; w: Workspace }) {
  if (!book.concepts.length)
    return <p className="m-0 text-sm text-muted">仅使用部署词表，没有租户自定义概念。</p>
  return (
    <div className="flex flex-col gap-2">
      {book.concepts.map((c) => (
        <div
          key={c.id}
          className="rounded-xl bg-surface-secondary p-3 text-sm leading-relaxed break-words"
        >
          <strong>
            {c.name} · {metric(w, c.metric)}
          </strong>{' '}
          <span className="text-xs text-muted">
            {w.metrics.find((m) => m.key === c.metric)?.domainName} ·{' '}
            {c.topic ? topics[c.topic] : '仅短语'} · {c.caliber} {c.enabled ? '' : ' · 已停用'}
          </span>
          <p className="my-1">{c.definition}</p>
          <div>短语 · {c.phrases.join('、')}</div>
          <div>依据 · {c.source}</div>
          <div className="text-xs text-muted">正例 · {c.positive.join(' / ')}</div>
          <div className="text-xs text-muted">反例 · {c.negative.join(' / ')}</div>
        </div>
      ))}
    </div>
  )
}

function Results({ run, w }: { run: HintReplay; w: Workspace }) {
  return (
    <section aria-label="回放结果" className="flex flex-col gap-2">
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <strong>{run.passed ? '回放通过' : '回放未通过'}</strong>
        <span className="bi-num">
          通过 {run.before}/{run.samples.length} → {run.after}/{run.samples.length} · 退化{' '}
          {run.regressions}
        </span>
      </div>
      <p className="m-0 text-xs text-muted">
        按 {run.by} 的权限比较澄清、点选和试编译，不读取业务数据。目录修订 {run.revision} ·{' '}
        {formatTime(run.at)}
      </p>
      <div className="overflow-x-auto">
        <table className="bi-table" aria-label="正反例回放">
          <thead>
            <tr>
              <th>例题与目标</th>
              <th>当前版本</th>
              <th>候选版本</th>
            </tr>
          </thead>
          <tbody>
            {run.samples.map((r, i) => (
              <tr key={i}>
                <td>
                  <div className="text-xs text-muted">
                    {r.positive ? '正例' : '反例'} · {metric(w, r.metric)}
                    {r.required ? '' : ' · 旧题'}
                  </div>
                  {r.question}
                </td>
                {[r.before, r.after].map((result, j) => (
                  <td key={j} className={result.pass ? '' : 'text-danger'}>
                    {result.pass ? '通过' : '未通过'} · {result.reason}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  )
}

type Review = Extract<Panel, { kind: 'proposal' }>

function InlineReview({ title, subtitle, footer, children }: BiDialogProps) {
  return (
    <article className="flex min-w-0 flex-col gap-4" aria-label={title}>
      <div>
        <h3 className="m-0 text-base font-semibold">{title}</h3>
        <p className="m-0 text-xs text-muted">{subtitle}</p>
      </div>
      {children}
      <div className="flex flex-wrap justify-end gap-2 border-t border-separator pt-4">
        {footer}
      </div>
    </article>
  )
}

export function HintGovernance({
  w,
  refresh,
  startNew,
  inline,
  onDone,
  onOpenMetric,
  onOpenDataset,
}: {
  w: Workspace
  refresh: () => Promise<void>
  startNew?: boolean
  inline?: Review
  onDone?: (message: string) => void
  onOpenMetric?: (key: string) => void
  onOpenDataset?: (key: string) => void
}) {
  const Frame = inline ? InlineReview : BiDialog
  const [panel, show] = useState<Panel | undefined>(
    inline ?? (startNew ? { kind: 'edit', concept: empty } : undefined),
  )
  const [tab, select] = useState('概念目录')
  const [busy, working] = useState(false)
  const [error, fail] = useState('')
  const [notice, notify] = useState('')
  const [comment, note] = useState('')
  const [ack, confirmLoss] = useState(false)
  const [domain, setDomain] = useState('')
  const [search, filter] = useState('')
  const key = useRef(startNew ? requestId() : '')
  const action = async (fn: () => Promise<void>) => {
    if (busy) return
    working(true)
    fail('')
    notify('')
    try {
      await fn()
    } catch (e) {
      fail((e as Error).message)
    } finally {
      working(false)
    }
  }
  const open = (value?: Panel) => {
    if (inline && !value) {
      onDone?.('')
      return
    }
    fail('')
    note('')
    confirmLoss(false)
    key.current = requestId()
    show(value)
  }
  const inspect = async (p: Proposal, run?: HintReplay) => {
    const latest = await api.hints.detail(p.id)
    const report =
      run?.id === latest.runId ? run : latest.runId ? await api.hints.run(latest.runId) : undefined
    open({ kind: 'proposal', p: latest, run: report })
  }
  const finish = async (text: string) => {
    if (inline) {
      onDone?.(text)
      await refresh()
      return
    }
    open()
    notify(text)
    await refresh()
  }
  const alert = error && (
    <p role="alert" className="m-0 text-sm text-danger">
      {error}
    </p>
  )
  const proposals = w.proposals
  const concepts = w.active.concepts.filter(
    (c) =>
      (!domain || c.domain === domain) &&
      [c.name, metric(w, c.metric), ...c.phrases].some((x) =>
        x.toLowerCase().includes(search.trim().toLowerCase()),
      ),
  )
  const configured = w.runtime.configured.filter(
    (item) => !domain || w.metrics.some((m) => m.key === item.metric && m.domain === domain),
  )
  const review = panel?.kind === 'proposal' ? panel : undefined
  const p = review?.p
  const mine = p?.author === w.user
  const outdated = p && p.state !== 'PUBLISHED' && p.base !== w.version
  const change = p?.candidate.concepts.find((c) => c.id === p.change)
  const loss = p && (p.restoreFrom != null || (review?.run?.regressions ?? 0) > 0)
  const approved = p && canApprove(p, w, review?.run)
  const viewVersion = (version: number) =>
    void action(async () => open({ kind: 'version', v: await api.hints.version(version) }))
  return (
    <section className="flex min-w-0 flex-col gap-3" aria-label="业务概念">
      {!inline && (
        <>
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <h3 className="m-0 flex items-center gap-2 text-base font-semibold">
                <BookOpen aria-hidden="true" className="h-4 w-4" />
                业务概念 <span className="mono text-xs font-normal text-muted">v{w.version}</span>
              </h3>
              <p className="mt-1 mb-0 text-xs text-muted">
                {modeLabels[w.mode]} · 草稿须通过回放并由另一位管理员审批
              </p>
            </div>
            <div className="bi-inline-row">
              <Button
                size="sm"
                variant="ghost"
                isDisabled={busy}
                onPress={() => void action(refresh)}
              >
                刷新概念
              </Button>
              <Button
                size="sm"
                variant="primary"
                isDisabled={busy}
                onPress={() => open({ kind: 'edit', concept: empty })}
              >
                <Plus className="h-4 w-4" aria-hidden="true" />
                新增概念
              </Button>
            </div>
          </div>
          <div className="flex flex-wrap gap-1 border-b border-separator pb-2">
            {['概念目录', '知识缺口', '提案审批', '版本历史', '召回设置与效果'].map((label) => (
              <Button
                type="button"
                key={label}
                variant={tab === label ? 'secondary' : 'ghost'}
                size="sm"
                aria-pressed={tab === label}
                onPress={() => select(label)}
              >
                {label}
                {label === '提案审批' &&
                proposals.some((x) => x.state === 'READY' && x.base === w.version)
                  ? ' · ' +
                    proposals.filter((x) => x.state === 'READY' && x.base === w.version).length
                  : ''}
              </Button>
            ))}
          </div>
          {!panel && alert}
          {notice && (
            <p role="status" className="m-0 text-sm">
              {notice}
            </p>
          )}
          {tab === '召回设置与效果' && (
            <RecallSettings
              key={w.runtime.setting.revision}
              w={w}
              busy={busy}
              apply={(mode) =>
                void action(async () => {
                  const revision = w.runtime.setting.revision
                  const result = mode
                    ? await api.hints.changeMode(revision, mode)
                    : await api.hints.rollback(revision)
                  await finish(
                    '租户 ' +
                      w.runtime.tenant +
                      ' 的召回模式已更新为「' +
                      modes[result.mode] +
                      '」',
                  )
                })
              }
            />
          )}
          {tab === '知识缺口' && (
            <KnowledgeGaps
              onOpen={async (row) => {
                await refresh()
                await inspect(row)
                select('提案审批')
              }}
              onOpenMetric={onOpenMetric}
              onOpenDataset={onOpenDataset}
              onOpenConcepts={() => select('概念目录')}
            />
          )}
          {tab === '概念目录' && (
            <>
              <div className="bi-inline-row">
                <Domains w={w} value={domain} onChange={setDomain} />
                {w.active.concepts.length > 0 && (
                  <input
                    type="search"
                    aria-label="筛选业务概念"
                    placeholder="搜索名称、短语或指标"
                    className="bi-input w-full max-w-sm"
                    value={search}
                    onChange={(e) => filter(e.target.value)}
                  />
                )}
              </div>
              {configured.length > 0 && (
                <details className="text-sm">
                  <summary className="cursor-pointer text-muted">
                    部署词表 · {configured.length} 条映射
                  </summary>
                  {configured.map((mapping, index) => {
                    const target = w.metrics.find((m) => m.key === mapping.metric)
                    if (!target) return null
                    return (
                      <div key={index} className="border-b border-separator py-2 break-words">
                        {target.domainName} · {target.name} ·{' '}
                        {mapping.topic ? topics[mapping.topic] : '仅短语'}
                        <p className="my-1 text-xs text-muted">{mapping.phrases.join('、')}</p>
                      </div>
                    )
                  })}
                </details>
              )}
              {!concepts.length && (
                <p className="m-0 rounded-xl bg-surface-secondary px-4 py-3 text-sm text-muted">
                  {w.active.concepts.length
                    ? '未找到匹配的概念。'
                    : '还没有自定义概念。将业务短语关联到指标，并用容易混淆的问法检查推荐是否准确。'}
                </p>
              )}
              {concepts.map((c) => (
                <article
                  key={c.id}
                  aria-label={c.name}
                  className="flex flex-wrap items-center justify-between gap-2 border-b border-separator pb-3 text-sm"
                >
                  <div className="min-w-0 flex-1 break-words">
                    <strong>{c.name}</strong> · {metric(w, c.metric)}
                    {' · '}
                    {w.metrics.find((m) => m.key === c.metric)?.domainName} ·{' '}
                    {c.topic ? topics[c.topic] : '仅短语'}
                    {!c.enabled && ' · 已停用'}
                    <p className="my-1">{c.definition}</p>
                    <span className="text-xs text-muted">
                      {c.phrases.join('、')} · 正例 {c.positive.length} / 反例 {c.negative.length}
                    </span>
                  </div>
                  <Button
                    size="sm"
                    variant="secondary"
                    onPress={() => open({ kind: 'edit', concept: c })}
                  >
                    编辑概念
                  </Button>
                </article>
              ))}
            </>
          )}
          {tab === '提案审批' && (
            <>
              {!proposals.length && <p className="m-0 text-sm text-muted">暂无提案。</p>}
              {proposals.map((row) => (
                <article
                  key={row.id}
                  aria-label={row.title}
                  className="flex flex-wrap items-center justify-between gap-2 border-b border-separator pb-3 text-sm"
                >
                  <div className="min-w-0 break-words">
                    <strong>{row.title}</strong> ·{' '}
                    {row.base !== w.version ? '版本已过期' : stateLabels[row.state]}
                    <p className="mt-1 mb-0 text-xs text-muted">
                      {row.author} · 基于 v{row.base} · {formatTime(row.updatedAt)}
                    </p>
                  </div>
                  <Button
                    size="sm"
                    variant="secondary"
                    isDisabled={busy}
                    onPress={() => void action(() => inspect(row))}
                  >
                    查看提案
                  </Button>
                </article>
              ))}
            </>
          )}
          {tab === '版本历史' && (
            <>
              {w.history.map((v) => (
                <article
                  key={v.version}
                  aria-label={'版本 v' + v.version}
                  className="flex flex-wrap items-center justify-between gap-2 border-b border-separator pb-3 text-sm"
                >
                  <div>
                    <strong>
                      v{v.version} · {v.title}
                    </strong>
                    {v.version === w.version && ' · 当前版本'}
                    <p className="mt-1 mb-0 text-xs text-muted">
                      {v.author} 提交 · {v.reviewer} 审批 · {formatTime(v.createdAt)}
                    </p>
                  </div>
                  <Button size="sm" variant="secondary" onPress={() => viewVersion(v.version)}>
                    查看版本
                  </Button>
                </article>
              ))}
              <div className="flex flex-wrap items-center justify-between gap-2 text-sm">
                v0 · 初始版本（仅部署词表）
                <Button size="sm" variant="secondary" onPress={() => viewVersion(0)}>
                  查看初始版本
                </Button>
              </div>
            </>
          )}
        </>
      )}
      {panel?.kind === 'edit' && (
        <BiDialog
          wide
          title={
            panel.proposal ? '修改概念草稿' : panel.concept.id ? '编辑业务概念' : '新增业务概念'
          }
          subtitle={'基于 v' + w.version + ' · 保存后先对照新旧效果，不会立即影响问数。'}
          onClose={() => open()}
          footer={
            <>
              <Button size="sm" variant="ghost" onPress={() => open()}>
                取消
              </Button>
              <Button
                type="submit"
                form="bi-hint-editor"
                size="sm"
                variant="primary"
                isDisabled={busy}
              >
                保存草稿
              </Button>
            </>
          }
        >
          <Editor
            w={w}
            c={panel.concept}
            busy={busy}
            onSave={(value) =>
              void action(async () => {
                const saved = await api.hints.save(w.version, value, key.current, panel.proposal)
                select('提案审批')
                open({ kind: 'proposal', p: saved })
                await refresh()
              })
            }
          />
          {alert}
        </BiDialog>
      )}
      {panel?.kind === 'version' && (
        <BiDialog
          wide
          title={'词义版本 v' + panel.v.version}
          subtitle={panel.v.title}
          onClose={() => open()}
          footer={
            <>
              {panel.v.proposal && (
                <Button
                  size="sm"
                  variant="ghost"
                  isDisabled={busy}
                  onPress={() =>
                    void action(async () => inspect(await api.hints.detail(panel.v.proposal)))
                  }
                >
                  查看发布回放
                </Button>
              )}
              {panel.v.version < w.version && (
                <Button
                  size="sm"
                  variant="primary"
                  isDisabled={busy}
                  onPress={() =>
                    void action(async () => {
                      const draft = await api.hints.restore(panel.v.version, w.version, key.current)
                      select('提案审批')
                      open({ kind: 'proposal', p: draft })
                      await refresh()
                    })
                  }
                >
                  创建回滚提案
                </Button>
              )}
            </>
          }
        >
          <Concepts book={panel.v.book} w={w} />
          {panel.v.version < w.version && (
            <p className="mb-0 text-sm text-muted">
              恢复整份概念目录将替换 v{w.version}。回放、审批后生成新版本，不会覆盖历史记录。
            </p>
          )}
          {alert}
        </BiDialog>
      )}
      {review && p && (
        <Frame
          wide
          title={p.title}
          subtitle={stateLabels[p.state] + ' · ' + p.author + ' 提交 · 基于 v' + p.base}
          onClose={() => open()}
          footer={
            <>
              {mine && !outdated && p.state !== 'REJECTED' && p.state !== 'PUBLISHED' && (
                <>
                  {change && (
                    <Button
                      size="sm"
                      variant="ghost"
                      isDisabled={busy}
                      onPress={() => open({ kind: 'edit', concept: change, proposal: p })}
                    >
                      修改草稿
                    </Button>
                  )}
                  <Button
                    size="sm"
                    variant="primary"
                    isDisabled={busy}
                    onPress={() =>
                      void action(async () => {
                        const result = await api.hints.evaluate(p)
                        await inspect(p, result)
                        await refresh()
                      })
                    }
                  >
                    {p.runId ? '重新回放' : '回放并送审'}
                  </Button>
                </>
              )}
              {approved && (
                <>
                  <Button
                    size="sm"
                    variant="ghost"
                    isDisabled={busy || !comment.trim()}
                    onPress={() =>
                      void action(async () => {
                        await api.hints.review(p, false, comment, false)
                        await finish('已驳回提案，当前版本未改变。')
                      })
                    }
                  >
                    驳回提案
                  </Button>
                  <Button
                    size="sm"
                    variant="primary"
                    isDisabled={busy || Boolean(loss && !ack)}
                    onPress={() =>
                      void action(async () => {
                        await api.hints.review(p, true, comment, ack)
                        select('概念目录')
                        filter('')
                        setDomain('')
                        await finish('已发布版本 v' + (p.base + 1))
                      })
                    }
                  >
                    批准并发布
                  </Button>
                </>
              )}
              {!approved &&
                (!mine || outdated || p.state === 'PUBLISHED' || p.state === 'REJECTED') && (
                  <Button size="sm" variant="secondary" onPress={() => open()}>
                    关闭
                  </Button>
                )}
            </>
          }
        >
          <div className="flex flex-col gap-4 text-sm">
            {outdated && (
              <p role="alert" className="m-0 text-danger">
                当前已是 v{w.version}，请根据最新版本重新创建提案。
              </p>
            )}
            {change &&
              p.base === w.version &&
              w.active.concepts.some((c) => c.id === change.id) && (
                <details>
                  <summary>查看修改前的定义和例题</summary>
                  <Concepts
                    w={w}
                    book={{ concepts: w.active.concepts.filter((c) => c.id === change.id) }}
                  />
                </details>
              )}
            <Concepts book={change ? { concepts: [change] } : p.candidate} w={w} />
            {review.run && <Results run={review.run} w={w} />}
            {p.state === 'BLOCKED' && (
              <p className="m-0 text-danger">
                无法送审，请检查失败或退化的问法。来自知识缺口的提案还必须增加通过数。
              </p>
            )}
            {mine && p.state === 'READY' && (
              <p className="m-0 text-muted">已送审，等待另一位管理员审批。</p>
            )}
            {p.reviewer && (
              <p className="m-0 text-muted">
                {p.reviewer} · {p.comment || stateLabels[p.state]}
              </p>
            )}
            {approved && (
              <>
                {loss && (
                  <div className="bi-choice-group">
                    <label className="bi-choice">
                      <input
                        type="checkbox"
                        checked={ack}
                        onChange={(e) => confirmLoss(e.target.checked)}
                      />
                      我已核对回滚或停用对旧问法的影响
                    </label>
                  </div>
                )}
                <Field label="审批意见（驳回必填）">
                  {(id) => (
                    <input
                      id={id}
                      className="bi-input w-full"
                      maxLength={160}
                      value={comment}
                      onChange={(e) => note(e.target.value)}
                    />
                  )}
                </Field>
              </>
            )}
            {alert}
          </div>
        </Frame>
      )}
    </section>
  )
}
