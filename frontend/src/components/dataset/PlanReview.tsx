import { Button } from '@heroui/react'
import { ArrowUpRight, Database, FilePlus2 } from 'lucide-react'
import { useState } from 'react'
import { api } from '../../lib/api'
import type { Options } from '../../lib/dataset'
import { formatTime } from '../../lib/datasource'
import {
  candidateStates,
  creatable,
  planBalances,
  planStates,
  resumable,
  running,
  tableRoles,
  type Candidate,
  type ModelingPlan,
} from '../../lib/modelingPlans'
import { BiDialog, BiSelect, ConfirmDialog } from '../ui'

interface ReviewProps {
  plan: ModelingPlan
  options: Options
  busy: boolean
  onOpen: (key: string) => void
  onReconcile?: () => void
  submit: (job: () => Promise<ModelingPlan>) => void
}

export function PlanReview({ plan, options, busy, onOpen, submit, onReconcile }: ReviewProps) {
  const [confirm, setConfirm] = useState<'cancel' | 'create' | null>(null)
  const [selected, setSelected] = useState<string[]>([])
  const [role, setRole] = useState('')
  const [status, setStatus] = useState('')
  const [search, setSearch] = useState('')
  const source = options.dataSources.find((s) => s.key === plan.dataSource)?.name ?? plan.dataSource
  const domain = options.domains.find((d) => d.key === plan.domain)?.name ?? plan.domain
  const allowed = new Set(creatable(plan).map((c) => c.key))
  const chosen = plan.candidates.filter((c) => allowed.has(c.key) && selected.includes(c.key))
  const results = new Map(plan.results.map((r) => [r.key, r]))
  const ready = plan.candidates.filter((c) => c.status === 'READY')
  const shown = plan.candidates.filter(
    (c) =>
      (!role || c.role === role) &&
      (!status || c.status === status) &&
      [
        c.name,
        c.table,
        c.key,
        ...c.metrics,
        ...c.dimensions,
        ...(c.terms ?? []).map((t) => t.alias),
      ].some((v) => v.toLowerCase().includes(search.toLowerCase().trim())),
  )
  const visible = shown.filter((c) => allowed.has(c.key))
  const others = plan.candidates.filter((c) => !chosen.includes(c))
  const complete = plan.state === 'COMPLETED'
  const working = running(plan.state)
  const review = plan.state === 'READY' || plan.state === 'PARTIAL'
  const created = plan.results.filter((r) => r.status === 'CREATED').length
  const failed = plan.results.filter((r) => r.status === 'FAILED').length
  const roles = new Set(plan.candidates.map((c) => c.role))
  return (
    <div className="bi-plan-main">
      <section className="bi-plan-card" aria-label="分析进度">
        <div className="bi-plan-row">
          <h3>
            <Database size={16} aria-hidden="true" />
            {source} · {domain}
          </h3>
          <span role="status" className="bi-num">
            {planStates[plan.state]}
            {plan.state !== 'STALE' && (
              <>
                {' · '}
                {plan.state === 'APPLYING' ? '已处理' : '已分析'} {plan.completed}/{plan.total}{' '}
                {plan.state === 'APPLYING' ? '份草稿' : '张表'}
              </>
            )}
          </span>
        </div>
        {working && plan.state !== 'APPLYING' && (
          <progress aria-label="已分析表数" value={plan.completed} max={plan.total || 1} />
        )}
        <p className="bi-plan-note bi-num">
          {plan.probe ? '有限验键' : '只读目录'} · 预算 {plan.budgetSeconds} 秒 ·{' '}
          {formatTime(plan.createdAt)}
        </p>
        <details>
          <summary>查看任务范围与目标</summary>
          <p className="bi-plan-note">
            任务 <span className="mono">{plan.id}</span> · 目录版本{' '}
            <span className="mono">{plan.revision}</span>
          </p>
          <p>
            数据源 <span className="mono">{plan.dataSource}</span> · 业务域{' '}
            <span className="mono">{plan.domain}</span>
          </p>
          {plan.state !== 'STALE' && (
            <p>分析范围 {plan.tables.length ? plan.tables.join('、') : '全部已同步表'}</p>
          )}
          {plan.goals.length > 0 && <p>业务目标 {plan.goals.join('；')}</p>}
          {!!plan.references?.length && <p>引用口径 {plan.references.join('、')}</p>}
        </details>
        {plan.message && (
          <p className={plan.state === 'FAILED' ? 'bi-plan-error' : 'bi-plan-note'}>
            {plan.message}
          </p>
        )}
        {working && (
          <div className="bi-plan-row">
            <p className="bi-plan-note">任务在后台运行，离开后可从最近任务继续查看。</p>
            <Button
              variant="outline"
              size="sm"
              isDisabled={busy}
              onPress={() => setConfirm('cancel')}
            >
              取消任务
            </Button>
          </div>
        )}
        {resumable(plan.state) && (
          <div className="bi-plan-row">
            <p className="bi-plan-note">本次未完成。已保存的草稿会保留，恢复后请再核对结果。</p>
            <Button
              variant="outline"
              size="sm"
              isDisabled={busy}
              onPress={() => submit(() => api.modeling.resume(plan.id))}
            >
              恢复任务
            </Button>
          </div>
        )}
        {plan.state === 'STALE' && (
          <p className="bi-plan-note">依据已失效，请新建分析并重新确认。</p>
        )}
      </section>
      {plan.results.length > 0 && (
        <section className="bi-plan-card" aria-label="创建结果">
          <div className="bi-plan-row">
            <h3>创建结果</h3>
            <span className="bi-plan-note bi-num">
              已创建 {created} · 失败 {failed}
            </span>
          </div>
          {plan.results.map((r) => (
            <div key={r.key} className="bi-plan-row bi-plan-result">
              <div>
                <strong>{plan.candidates.find((c) => c.key === r.key)?.name ?? r.key}</strong>{' '}
                <span className="mono">{r.key}</span>
                <p className={r.status === 'FAILED' ? 'bi-plan-error' : 'bi-plan-note'}>
                  {r.status === 'FAILED'
                    ? '创建失败' + (r.message ? ' · ' + r.message : '')
                    : r.message || '已创建草稿'}
                </p>
              </div>
              {r.status === 'CREATED' && (
                <Button size="sm" variant="outline" onPress={() => onOpen(r.key)}>
                  打开草稿 <ArrowUpRight size={14} aria-hidden="true" />
                </Button>
              )}
            </div>
          ))}
          {failed > 0 && review && (
            <p className="bi-plan-note">在下方重新勾选失败项后可再次创建。</p>
          )}
          {!working && created > 0 && onReconcile && (
            <PlanBalances plan={plan} open={onReconcile} />
          )}
        </section>
      )}
      {plan.candidates.length > 0 && (
        <section className="bi-plan-card" aria-label="候选建议">
          <div className="bi-plan-row">
            <h3>候选建议</h3>
            <span className="bi-num bi-plan-note">
              可建模 {ready.length} · 其余 {plan.candidates.length - ready.length}
            </span>
          </div>
          {!review && !complete && (
            <p className="bi-plan-note">仅展示已返回的建议，当前不能据此创建草稿。</p>
          )}
          <div className="bi-inline-row bi-plan-tools">
            <input
              className="bi-input bi-input-sm"
              type="search"
              aria-label="搜索候选表"
              placeholder="搜索表名、指标、维度或别名"
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
            <BiSelect
              size="sm"
              aria-label="表角色"
              value={role}
              onChange={(e) => setRole(e.target.value)}
            >
              <option value="">全部角色</option>
              {[...roles].map((r) => (
                <option value={r} key={r}>
                  {tableRoles[r]}
                </option>
              ))}
            </BiSelect>
            <BiSelect
              size="sm"
              aria-label="候选状态"
              value={status}
              onChange={(e) => setStatus(e.target.value)}
            >
              <option value="">全部建议</option>
              {Object.entries(candidateStates).map(([key, label]) => (
                <option value={key} key={key}>
                  {label}
                </option>
              ))}
            </BiSelect>
          </div>
          {review && (
            <div className="bi-plan-row">
              <div className="bi-choice-group">
                <button
                  type="button"
                  className="link"
                  disabled={!visible.length || busy}
                  onClick={() =>
                    setSelected([...new Set([...selected, ...visible.map((c) => c.key)])])
                  }
                >
                  选择当前可创建项（{visible.length}）
                </button>
                <button
                  type="button"
                  className="link"
                  disabled={!selected.length || busy}
                  onClick={() => setSelected([])}
                >
                  清空选择
                </button>
              </div>
              <span className="bi-plan-note">展开查看依据与待核实项</span>
            </div>
          )}
          {shown.length === 0 && <p className="empty">没有匹配的候选表</p>}
          {shown.map((c) => (
            <article
              className="bi-plan-candidate"
              key={c.table}
              aria-label={c.table}
              data-selected={selected.includes(c.key)}
            >
              <div className="bi-plan-row">
                <div className="bi-choice-group">
                  <label className="bi-choice">
                    <input
                      type="checkbox"
                      aria-label={'选择 ' + c.table}
                      disabled={busy || !allowed.has(c.key)}
                      checked={selected.includes(c.key)}
                      onChange={(e) =>
                        setSelected(
                          e.target.checked
                            ? [...selected, c.key]
                            : selected.filter((k) => k !== c.key),
                        )
                      }
                    />
                    <strong>{c.name || c.table}</strong>
                  </label>
                </div>
                <span className="bi-plan-note">
                  {tableRoles[c.role]} ·{' '}
                  {results.get(c.key)?.status === 'CREATED' ? '已创建' : candidateStates[c.status]}
                </span>
              </div>
              <p className="mono">{c.table}</p>
              <p className="bi-plan-note bi-num">
                {c.grain || '粒度待核实'} · 主时间 {c.timeField || '未确认'} · {c.metrics.length}{' '}
                个指标 · {c.dimensions.length} 个维度
                {!!c.terms?.length && <> · {c.terms.length} 个候选别名</>}
              </p>
              {c.warnings.length > 0 && (
                <p className="bi-plan-watch">
                  {c.warnings[0]}
                  {c.warnings.length > 1 && ' 等 ' + c.warnings.length + ' 项'}
                </p>
              )}
              <details>
                <summary>建议、依据与差异</summary>
                <p>
                  候选标识 <span className="mono">{c.key || '—'}</span>
                </p>
                <CandidateDetails candidate={c} />
              </details>
            </article>
          ))}
          {review && (
            <div className="bi-plan-row bi-plan-actions">
              <span className="bi-plan-note bi-num" role="status">
                已选择 {chosen.length} 项 · 本次不创建 {others.length} 项
              </span>
              <Button
                size="sm"
                variant="primary"
                isDisabled={busy || !chosen.length}
                onPress={() => setConfirm('create')}
              >
                <FilePlus2 size={15} aria-hidden="true" />
                核对并创建草稿
              </Button>
            </div>
          )}
        </section>
      )}
      {!plan.candidates.length && !working && <p className="bi-plan-note">当前没有候选建议。</p>}
      {confirm === 'cancel' && working && (
        <ConfirmDialog
          title="取消任务"
          name={source + ' · ' + plan.tables.length + ' 张表'}
          description="已创建的草稿会保留，之后可从最近任务恢复。"
          busy={busy}
          action="确认取消任务"
          onClose={() => setConfirm(null)}
          onConfirm={() => {
            setConfirm(null)
            submit(() => api.modeling.cancel(plan.id))
          }}
        />
      )}
      {confirm === 'create' && review && (
        <BiDialog
          title="核对创建范围"
          subtitle="创建前会重新核查依据，必要时有限验键。只新增独立草稿，不覆盖或发布。"
          busy={busy}
          onClose={() => setConfirm(null)}
          action={{
            label: '确认创建 ' + chosen.length + ' 份草稿',
            disabled: !chosen.length,
            onPress: () => {
              setConfirm(null)
              submit(() =>
                api.modeling.apply(
                  plan,
                  chosen.map((c) => c.key),
                ),
              )
            },
          }}
        >
          <div className="bi-plan-confirm">
            <h4>
              {source} · {domain} · 将创建 {chosen.length} 份
            </h4>
            {chosen.map((c) => (
              <div key={c.table}>
                <strong>{c.name}</strong>
                <p className="mono">
                  {c.table} → {c.key}
                </p>
                <p>
                  {c.grain || '粒度待核实'} · 主时间 {c.timeField || '未确认'}
                </p>
                <CandidateDetails candidate={c} compact />
              </div>
            ))}
            <h4>本次不创建（{others.length}）</h4>
            {others.map((c) => (
              <p key={c.table}>
                {c.table} ·{' '}
                {results.get(c.key)?.status === 'CREATED'
                  ? '已创建'
                  : c.status === 'READY'
                    ? '未选择'
                    : candidateStates[c.status]}
              </p>
            ))}
          </div>
        </BiDialog>
      )}
    </div>
  )
}

function PlanBalances({ plan, open }: { plan: ModelingPlan; open: () => void }) {
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const [balances, setBalances] = useState<ReturnType<typeof planBalances>>([])
  async function read() {
    setBusy(true)
    setBalances([])
    setMessage('')
    try {
      const data = await api.reconciliation.workspace()
      const items = planBalances(
        data,
        plan.results.filter((r) => r.status === 'CREATED').map((r) => r.key),
      )
      setBalances(items)
      if (!items.length)
        setMessage(
          '没有匹配的已冻结对账记录。草稿未发布、无可用控制表或来源不支持时，不能认定核对一致。',
        )
    } catch {
      setMessage('对账记录暂不可用，请核实当前权限。')
    } finally {
      setBusy(false)
    }
  }
  return (
    <div className="bi-plan-main bi-plan-actions">
      <p className="bi-plan-note">
        创建草稿不代表金额已核对。发布后可用独立冻结报表对账，下面只读取本批数据集已记录的结果。
      </p>
      <div className="bi-choice-group">
        <Button size="sm" variant="outline" isDisabled={busy} onPress={() => void read()}>
          查看本批对账记录
        </Button>
        <Button size="sm" variant="ghost" onPress={open}>
          前往财务对账
        </Button>
      </div>
      {message && (
        <p className="bi-plan-note" role="status">
          {message}
        </p>
      )}
      {balances.map((b) => (
        <p key={b.id}>
          {b.label} · {b.state} · {formatTime(b.at)}
        </p>
      ))}
    </div>
  )
}

function CandidateDetails({
  candidate: c,
  compact = false,
}: {
  candidate: Candidate
  compact?: boolean
}) {
  const rows: [string, string[]][] = [
    ['业务目标', c.goals],
    ['指标', c.metrics],
    ['维度', c.dimensions],
    [
      '业务词义',
      (c.terms ?? []).map(
        (t) => t.kind + '「' + t.name + '」可称为「' + t.alias + '」 · ' + t.basis,
      ),
    ],
    ['关联', c.relations],
    ['判断依据', c.evidence],
    ['差异与待核实项', c.warnings],
  ]
  return (
    <dl className="bi-plan-evidence">
      {rows
        .filter(([name, items]) => items.length > 0 && (!compact || name !== '维度'))
        .map(([name, items]) => (
          <div key={name}>
            <dt>{name}</dt>
            <dd>
              <ul>
                {items.map((item, i) => (
                  <li key={i}>{item}</li>
                ))}
              </ul>
            </dd>
          </div>
        ))}
    </dl>
  )
}
