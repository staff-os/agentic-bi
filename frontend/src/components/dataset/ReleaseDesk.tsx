import { Button } from '@heroui/react'
import { QueryPilotSettings } from './QueryPilotSettings'
import { useState, useEffect } from 'react'
import { api } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import { ACTIONS, STATES, MODES, type Release, type Validation, type Mode } from '../../lib/release'
import type { Catalog } from '../../lib/ontology'
import type { FrozenSpec } from '../../lib/reconciliation'
import { ConfirmDialog, BiDialog, BiSelect } from '../ui'
import { Field } from '../Field'

const service = api.releases
type Effects = Awaited<ReturnType<typeof service.outcomes>>
const REASON: Record<string, string> = {
  OK: '校验通过',
  INTERVAL_GAP: '历史区间有空档',
  INTERVAL_OVERLAP: '历史区间重叠',
  UNMATCHED_FACT: '事实没有唯一匹配',
  DUPLICATE_KEY: '身份键重复或缺失',
  SOURCE_NOT_FROZEN: '无法确定冻结批次',
  STATE_UNKNOWN: '状态值不在声明范围',
  REGRESSION: '存在编译退化或核对差异',
  CONFLICT: '依赖或批次已变化',
  GRAIN_MISMATCH: '请核对编码体系与日历',
}

export function ReleaseDesk({ catalog, refresh }: { catalog: Catalog; refresh: () => void }) {
  const [open, setOpen] = useState(false)
  return (
    <details
      className="mb-4 border-b border-separator pb-3 text-sm"
      onToggle={(e) => setOpen(e.currentTarget.open)}
    >
      <summary className="cursor-pointer font-medium">发布包与效果跟踪</summary>
      {open && <Desk catalog={catalog} refresh={refresh} />}
    </details>
  )
}

function Desk({ catalog, refresh }: { catalog: Catalog; refresh: () => void }) {
  const [items, show] = useState<Release[]>([])
  const [selected, select] = useState<string[]>([])
  const [rebind, setRebind] = useState(false)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const [revision, bump] = useState(0)
  const [info, setInfo] = useState<Validation>()
  const [result, effects] = useState<Effects>()
  const [check, start] = useState<Release>()
  const [specs, setSpecs] = useState<FrozenSpec[]>([])
  const [admin, setAdmin] = useState(false)
  const [mode, setMode] = useState<Awaited<ReturnType<typeof service.mode>>>()
  const [restore, setRestore] = useState('')
  const [restoreRev, setRestoreRev] = useState<number>()
  const [action, setAction] = useState<{ r: Release; k: keyof typeof ACTIONS }>()
  const [message, tell] = useState('')
  const [review, setReview] = useState(false)
  useEffect(() => {
    let active = true
    const update = () =>
      Promise.all([service.list(), service.mode(), api.me()]).then(
        ([list, setting, me]) => {
          if (!active) return
          show(list)
          setMode(setting)
          setAdmin(me.roles.includes('admin'))
          if (list.some((r) => r.state === 'VALIDATING'))
            timer = window.setTimeout(() => void update(), 1250)
        },
        (e: Error) => {
          if (active) setError(e.message)
        },
      )
    let timer = 0
    void update()
    return () => {
      active = false
      window.clearTimeout(timer)
    }
  }, [revision, catalog])
  async function run(fn: () => Promise<unknown>, msg = '', reload = false) {
    if (busy) return
    setBusy(true)
    setError('')
    tell('')
    try {
      await fn()
      tell(msg)
      setAction(undefined)
      setReview(false)
      if (reload) refresh()
    } catch (e) {
      setError(e instanceof Error ? e.message : '操作失败，请刷新')
    } finally {
      bump((n) => n + 1)
      setBusy(false)
    }
  }
  const available = catalog.drafts.filter((d) => !['SUBMITTED', 'APPROVED'].includes(d.state))
  const active = available.filter((d) => selected.includes(d.id))
  const chosen = available.find((d) => d.id === restore)
  const label = (id: string) =>
    catalog.drafts.find((d) => d.id === id)?.definition.label ?? '不可见定义'
  const releaseName = (r: Release) =>
    r.manifest.members.map((m) => label(m.id) + ' v' + m.expectedRev).join('、') +
    ' · 目录版本 ' +
    r.baseVersion
  const issue = error && (
    <p role="alert" className="notice bad">
      {error}
    </p>
  )
  const button = (r: Release, k: keyof typeof ACTIONS) => (
    <Button
      size="sm"
      variant="outline"
      isDisabled={busy}
      onPress={() => {
        setError('')
        setAction({ r, k })
      }}
    >
      {ACTIONS[k]}
    </Button>
  )
  return (
    <div className="mt-4 flex min-w-0 flex-col gap-4">
      {admin && <QueryPilotSettings />}
      {mode && (
        <div className="bi-inline-row">
          <span>自然语言定义解释</span>
          <BiSelect
            aria-label="自然语言定义解释"
            value={mode.mode}
            disabled={!admin || busy}
            onChange={(e) => {
              const next = e.target.value as Mode
              void run(() => service.switch(next, mode.revision), '已保存本租户的解析方式')
            }}
          >
            {Object.entries(MODES).map(([v, t]) => (
              <option key={v} value={v}>
                {t}
              </option>
            ))}
          </BiSelect>
          <span className="text-xs text-muted">观察时保持原有回复。显式对象查询仍须确认。</span>
          {admin && (
            <Button size="sm" variant="outline" onPress={() => setReview(true)}>
              登记独立复核
            </Button>
          )}
        </div>
      )}
      <fieldset disabled={busy}>
        <legend className="mb-2 font-semibold">选择本次发布的修订</legend>
        <div className="bi-choice-group">
          {available.map((d) => (
            <label className="bi-choice" key={d.id}>
              <input
                type="checkbox"
                checked={selected.includes(d.id)}
                onChange={(e) =>
                  select(
                    e.target.checked ? [...selected, d.id] : selected.filter((k) => k !== d.id),
                  )
                }
              />
              {d.definition.label} · v{d.definition.revision}
            </label>
          ))}
        </div>
        <div className="bi-inline-row mt-3">
          <label className="bi-choice">
            <input type="checkbox" checked={rebind} onChange={(e) => setRebind(e.target.checked)} />
            更新包内引用并生成新修订
          </label>
          <Button
            size="sm"
            isDisabled={!active.length || busy}
            onPress={() =>
              void run(async () => {
                await service.create(active, rebind)
                select([])
                setRebind(false)
              }, '发布包已建立，请先试编译。')
            }
          >
            建立发布包
          </Button>
          <BiSelect
            aria-label="恢复历史定义"
            value={restore}
            onChange={(e) => setRestore(e.target.value)}
          >
            <option value="">恢复历史定义</option>
            {available
              .filter((d) => d.definition.revision > 1)
              .map((d) => (
                <option value={d.id} key={d.id}>
                  {d.definition.label}
                </option>
              ))}
          </BiSelect>
        </div>
        {chosen && (
          <form
            className="bi-inline-row mt-3"
            onSubmit={(e) => {
              e.preventDefault()
              setError('')
              setRestoreRev(Number(new FormData(e.currentTarget).get('rev')))
            }}
          >
            <input
              type="number"
              aria-label="原内容版本"
              required
              min={1}
              max={chosen.definition.revision - 1}
              name="rev"
            />
            <Button type="submit" size="sm" variant="outline">
              恢复为草稿
            </Button>
          </form>
        )}
      </fieldset>
      {message && <p role="status">{message}</p>}
      {chosen && restoreRev !== undefined && (
        <ConfirmDialog
          title="恢复历史定义"
          name={`${chosen.definition.label} · v${restoreRev}`}
          description="此版本将写入新草稿。当前生效的定义不变，重新发布前仍需校验和审批。"
          action="恢复为草稿"
          busy={busy}
          onClose={() => {
            setRestoreRev(undefined)
            setError('')
          }}
          onConfirm={() =>
            void run(
              async () => {
                await service.restore(chosen, restoreRev)
                setRestoreRev(undefined)
                setRestore('')
              },
              '已生成新草稿，当前生效版本不变。',
              true,
            )
          }
        >
          {issue}
        </ConfirmDialog>
      )}
      {!action && !check && !review && restoreRev === undefined && issue}
      {items.map((r) => (
        <section key={r.id} className="border-t border-separator py-3">
          <div className="flex flex-wrap justify-between gap-2">
            <strong>{r.manifest.members.map((p) => label(p.id)).join('、')}</strong>
            <span>{STATES[r.state]}</span>
          </div>
          <p className="mb-2 text-xs text-muted">
            {r.author} · 目录 v{r.baseVersion} · 包修订 {r.rev}{' '}
            {r.manifest.refreshReferences ? '· 更新引用' : ''}
            {r.publishedAt ? ' · ' + formatTime(r.publishedAt) : ''}
          </p>
          <div className="bi-inline-row">
            {['DRAFT', 'FAILED', 'CANCELLED', 'REVIEWABLE'].includes(r.state) && (
              <>
                <Button
                  size="sm"
                  variant="outline"
                  isDisabled={busy}
                  onPress={() => void run(() => service.check(r, false), '已提交只读试编译。')}
                >
                  试编译
                </Button>
                {admin && (
                  <Button
                    size="sm"
                    variant="outline"
                    isDisabled={busy}
                    onPress={() =>
                      void run(async () => {
                        const w = await api.reconciliation.workspace()
                        setSpecs(
                          w.definitions.specs.filter((d) => d.current && d.state === 'FROZEN'),
                        )
                        start(r)
                      })
                    }
                  >
                    数据校验
                  </Button>
                )}
              </>
            )}
            {r.validation && (
              <Button
                size="sm"
                variant="outline"
                isDisabled={busy}
                onPress={() =>
                  void run(async () => setInfo(await service.validation(r.validation ?? '')))
                }
              >
                校验结果
              </Button>
            )}
            {r.state === 'VALIDATING' && r.validation && (
              <Button
                size="sm"
                variant="outline"
                onPress={() => void run(() => service.cancel(r.validation ?? ''))}
              >
                取消校验
              </Button>
            )}
            {r.state === 'REVIEWABLE' && button(r, 'SUBMIT')}
            {r.state === 'SUBMITTED' && r.canReview && (
              <>
                {button(r, 'APPROVE')}
                {button(r, 'REJECT')}
              </>
            )}
            {r.state === 'APPROVED' && button(r, 'PUBLISH')}
            {r.state === 'PUBLISHED' && (
              <Button
                size="sm"
                variant="outline"
                onPress={() => void run(async () => effects(await service.outcomes(r.id)))}
              >
                查看效果
              </Button>
            )}
          </div>
        </section>
      ))}
      {check && (
        <ConfirmDialog
          title="数据校验"
          name={releaseName(check)}
          description="将扫描授权的冻结批次，校验身份唯一性、时间覆盖和关联基数。不会发布或通知。"
          busy={busy}
          onClose={() => start(undefined)}
          action="确认执行全量校验"
          form="release-validate"
        >
          <form
            id="release-validate"
            className="flex flex-col gap-3"
            onSubmit={(e) => {
              e.preventDefault()
              const form = new FormData(e.currentTarget)
              const s = specs[Number(form.get('ledger'))]
              void run(async () => {
                await service.check(
                  check,
                  true,
                  String(form.get('at') ?? '').trim() || undefined,
                  s?.id,
                  s?.rev,
                )
                start(undefined)
              }, '已启动数据校验。')
            }}
          >
            <Field label="观察时点（按指定时点归属时必填）">
              {(id) => <input id={id} name="at" placeholder="2026-03-15 或 2026-03-15T12:00" />}
            </Field>
            <Field label="独立报表对账">
              {(id) => (
                <BiSelect id={id} name="ledger">
                  <option value="-1">仅核对数据结构和完整性</option>
                  {specs.map((s, i) => (
                    <option value={i} key={s.id + s.rev}>
                      {s.definition.batch} · {s.definition.metric} · v{s.rev}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            {issue}
          </form>
        </ConfirmDialog>
      )}
      {action && (
        <ConfirmDialog
          title={ACTIONS[action.k]}
          name={releaseName(action.r)}
          description="请核对所选修订、依赖和校验结果。发布后要恢复旧定义，须重新提交草稿。"
          action="确认操作"
          danger={action.k === 'REJECT'}
          busy={busy}
          onClose={() => setAction(undefined)}
          onConfirm={() => void run(() => service.decide(action.r, action.k), '状态已更新。', true)}
        >
          {issue}
        </ConfirmDialog>
      )}
      {review && (
        <BiDialog
          title="登记独立复核"
          onClose={() => setReview(false)}
          busy={busy}
          action={{ label: '确认登记', form: 'review-sample' }}
        >
          <form
            id="review-sample"
            className="flex flex-col gap-3"
            onSubmit={(e) => {
              e.preventDefault()
              const f = new FormData(e.currentTarget)
              void run(
                () =>
                  service.review(
                    String(f.get('session')),
                    Number(f.get('seq')),
                    f.get('verdict') === 'correct',
                  ),
                '已登记复核结果。',
              )
            }}
          >
            <Field label="会话编号">{(id) => <input required name="session" id={id} />}</Field>
            <Field label="答案序号">
              {(id) => <input required type="number" min={1} name="seq" id={id} />}
            </Field>
            <Field label="核对结果">
              {(id) => (
                <BiSelect required name="verdict" id={id}>
                  <option value="">请先独立复核</option>
                  <option value="correct">正确</option>
                  <option value="wrong">错误执行</option>
                </BiSelect>
              )}
            </Field>
            {issue}
          </form>
        </BiDialog>
      )}
      {info && (
        <BiDialog title="校验结果" onClose={() => setInfo(undefined)}>
          <p>
            {info.mode === 'COMPILE' ? '试编译 · 未取数' : '数据校验'} · 有效期至{' '}
            {formatTime(info.validUntil)}
          </p>
          {info.summary ? (
            <>
              <p>{REASON[info.summary.reason] ?? info.summary.reason}</p>
              <p className="bi-num">
                定义 {info.summary.assets} · 影响资产 {info.summary.affected} · 已验证问句{' '}
                {info.summary.verified} · 编译 {info.summary.compiled} · 退化{' '}
                {info.summary.regressions} · 需复核 {info.summary.review}
              </p>
              <p>
                财务核对{' '}
                {info.summary.comparison === 'NOT_REQUESTED'
                  ? '未执行'
                  : info.summary.comparison === 'MATCHED'
                    ? '两版均一致'
                    : info.summary.comparison}
              </p>
              <ul>
                {info.summary.changes.map((s, i) => (
                  <li key={i}>{s}</li>
                ))}
              </ul>
            </>
          ) : (
            <p>尚无结果，请稍后刷新。</p>
          )}
        </BiDialog>
      )}
      {result && (
        <BiDialog wide title="发布效果" onClose={() => effects(undefined)}>
          <p>
            按发布前后各 14 个完整业务日统计，发布当日排除。每组少于 5
            个样本时隐藏，未评价不计作正确。
          </p>
          <p>
            发布日 {result.published} · 统计至 {result.through} ·{' '}
            {result.complete ? '已满观察期' : '观察中'}
          </p>
          {!result.windows.length ? (
            <p>暂无足够样本</p>
          ) : (
            <div className="bi-table-wrap">
              <table className="bi-table" aria-label="效果对照">
                <thead>
                  <tr>
                    {[
                      '时间',
                      '分组',
                      '任务',
                      '解决',
                      '澄清',
                      '纠正',
                      '独立复核',
                      '错误',
                      '未复核',
                    ].map((t) => (
                      <th key={t}>{t}</th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {result.windows.map((w) => (
                    <tr key={w.period + w.cohort + w.mode}>
                      <td>{w.period === 'BEFORE' ? '发布前' : '发布后'}</td>
                      <td>
                        {w.mode} · {w.cohort}
                      </td>
                      {[
                        w.tasks,
                        w.resolved,
                        w.clarified,
                        w.corrected,
                        w.reviewed,
                        w.wrong,
                        w.unresolved,
                      ].map((n, i) => (
                        <td className="bi-num" key={i}>
                          {n}
                        </td>
                      ))}
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
        </BiDialog>
      )}
    </div>
  )
}
