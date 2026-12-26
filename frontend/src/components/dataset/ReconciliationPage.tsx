import { Button } from '@heroui/react'
import { useEffect, useState, useRef } from 'react'
import { api, ApiError } from '../../lib/api'
import { formatTime } from '../../lib/datasource'
import {
  STATES,
  REASONS,
  pending,
  requestKey,
  reconcileSummary,
  type ReconciliationWorkspace,
  type FrozenSpec,
  type ReconciliationRun,
  type Reconciliation,
  type SourceMetric,
} from '../../lib/reconciliation'
import { Field } from '../Field'
import { BiSelect, BiDialog, PageHeader } from '../ui'

const book = api.reconciliation
const rounding = { HALF_UP: '四舍五入', HALF_EVEN: '四舍六入五成双', DOWN: '向零截断' }
type Panel =
  | { action: 'create'; previous?: FrozenSpec }
  | { action: 'freeze'; spec: FrozenSpec }
  | { action: 'run'; run: ReconciliationRun }
function problem(e: unknown) {
  if (e instanceof ApiError && e.details?.reason)
    return REASONS[String(e.details.reason)] ?? e.message
  return e instanceof Error ? e.message : '对账请求失败，请重试。'
}

export default function ReconciliationPage({ user, back }: { user: string; back: () => void }) {
  const [data, setData] = useState<ReconciliationWorkspace>()
  const [panel, show] = useState<Panel | null>(null)
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [message, setMessage] = useState('')
  const lock = useRef(false)
  const keys = useRef(new Map<string, string>())
  const generation = useRef(0)
  const close = () => {
    show(null)
    setError('')
  }
  const reload = async () => {
    const version = ++generation.current
    try {
      const current = await book.workspace()
      if (version === generation.current) setData(current)
    } catch (e) {
      if (version === generation.current) {
        setError(problem(e))
        setData(undefined)
      }
    }
  }
  useEffect(() => {
    let active = true
    const v = generation.current
    book.workspace().then(
      (next) => {
        if (active && generation.current === v) setData(next)
      },
      (e: unknown) => {
        if (active && generation.current === v) setError(problem(e))
      },
    )
    return () => {
      active = false
    }
  }, [])
  useEffect(() => {
    if (panel?.action !== 'run' || !pending(panel.run) || busy) return
    let active = true
    const timer = setTimeout(() => {
      book.read(panel.run.id).then(
        (r) => {
          if (!active) return
          show({ action: 'run', run: r })
          if (!pending(r)) void reload()
        },
        (e: unknown) => {
          if (active) {
            show(null)
            setError(problem(e))
            void reload()
          }
        },
      )
    }, 1100)
    return () => {
      active = false
      clearTimeout(timer)
    }
  }, [panel, busy])

  async function act(work: () => Promise<ReconciliationRun | null>, success = '') {
    if (lock.current) return
    lock.current = true
    setBusy(true)
    setError('')
    setMessage('')
    try {
      const r = await work()
      show(r ? { action: 'run', run: r } : null)
      setMessage(success)
      await reload()
    } catch (e) {
      setError(problem(e))
    } finally {
      lock.current = false
      setBusy(false)
    }
  }
  const start = (s: FrozenSpec) =>
    void act(async () => {
      const id = s.id + '-' + s.rev
      const key = keys.current.get(id) ?? requestKey()
      keys.current.set(id, key)
      const r = await book.start(s, key)
      keys.current.delete(id)
      return r
    })
  const metrics = data?.definitions.metrics ?? []
  const name = (key: string) => metrics.find((m) => m.key === key)?.name ?? key
  const specs = data?.definitions.specs ?? []
  const current = specs.filter((s) => !specs.some((x) => x.id === s.id && x.rev > s.rev))
  const notice = error && (
    <p className="notice bad" role="alert">
      {error}
    </p>
  )
  return (
    <>
      <PageHeader
        title="财务对账"
        backLabel="数据集"
        onBack={back}
        subtitle="用独立冻结报表核对一个月的金额。总计和各组分别比较，每次执行都按发起人的当前权限取数。"
        actions={
          <>
            <Button
              size="sm"
              variant="outline"
              isDisabled={busy}
              onPress={() => {
                setError('')
                void reload()
              }}
            >
              刷新
            </Button>
            <Button size="sm" isDisabled={!data || busy} onPress={() => show({ action: 'create' })}>
              新建对账
            </Button>
          </>
        }
      />
      {!panel && notice}
      {message && <p role="status">{message}</p>}
      {data && (
        <>
          <h3 className="mt-5 mb-3 text-[15px] font-semibold">核对口径</h3>
          {!current.length ? (
            <p className="text-sm text-muted">
              还没有可用口径。请先在数据源中分别导入实际数据和独立控制表，并为两侧发布可求和的金额指标。
            </p>
          ) : (
            <div className="bi-table-wrap">
              <table className="bi-table" aria-label="核对口径">
                <thead>
                  <tr>
                    {[
                      '核对月份',
                      '实际与控制指标',
                      '批次 / 版本',
                      '授权范围',
                      '复核状态',
                      '操作',
                    ].map((t) => (
                      <th scope="col" key={t}>
                        {t}
                      </th>
                    ))}
                  </tr>
                </thead>
                <tbody>
                  {current.map((s) => (
                    <tr key={s.id}>
                      <td>{s.definition.period}</td>
                      <td>
                        {name(s.definition.metric)}
                        <div className="text-xs text-muted">
                          对照 {name(s.definition.controlMetric)}
                        </div>
                      </td>
                      <td>
                        {s.definition.batch} · v{s.rev}
                      </td>
                      <td>{s.definition.scopeRef === 'ALL' ? '完整范围' : '单一组织'}</td>
                      <td>
                        {!s.current
                          ? '批次已变化'
                          : s.state === 'FROZEN'
                            ? '已冻结 · ' + s.frozenBy
                            : '待另一人复核'}
                      </td>
                      <td>
                        <div className="flex flex-wrap gap-3">
                          {s.state === 'FROZEN' && s.current && (
                            <button
                              className="bi-link-btn"
                              type="button"
                              disabled={busy}
                              onClick={() => start(s)}
                            >
                              执行对账
                            </button>
                          )}
                          {s.canFreeze && (
                            <button
                              className="bi-link-btn"
                              type="button"
                              onClick={() => show({ action: 'freeze', spec: s })}
                            >
                              核验并冻结
                            </button>
                          )}
                          {user === s.owner && (
                            <button
                              className="bi-link-btn"
                              type="button"
                              onClick={() => show({ action: 'create', previous: s })}
                            >
                              新建修订
                            </button>
                          )}
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          <h3 className="mt-7 mb-3 text-[15px] font-semibold">我的核对记录</h3>
          <p className="text-xs text-muted">
            保留近 90 天的汇总，显示最近 30 次。差额为实际减控制数，分组明细仅在执行节点短期保留。
          </p>
          {data.runs.map((r) => {
            const s = specs.find((x) => x.id === r.specId && x.rev === r.rev)
            return (
              <div
                key={r.id}
                className="flex flex-wrap items-center justify-between gap-3 border-b border-separator py-3"
              >
                <div className="min-w-0 text-sm">
                  <span className="font-medium">
                    {s ? name(s.definition.metric) + ' · ' + s.definition.period : '核对记录'} ·{' '}
                    {STATES[r.state]}
                  </span>
                  <div className="bi-num mt-1 text-xs text-muted">
                    {formatTime(r.createdAt)} · v{r.rev} · {reconcileSummary(r)}
                  </div>
                </div>
                <button
                  type="button"
                  className="bi-link-btn"
                  disabled={busy}
                  onClick={() => void act(() => book.read(r.id))}
                >
                  查看核对结果
                </button>
              </div>
            )
          })}
          {panel?.action === 'create' && (
            <SpecEditor
              previous={panel.previous}
              metrics={metrics}
              busy={busy}
              close={close}
              error={error}
              save={(d) =>
                void act(async () => {
                  await book.save(d, panel.previous)
                  return null
                }, '口径已保存，请另一位财务复核人确认。')
              }
            />
          )}
          {panel?.action === 'freeze' && (
            <BiDialog
              title="核验并冻结"
              onClose={close}
              footer={
                <Button type="submit" form="freeze-ledger" size="sm" isDisabled={busy}>
                  确认冻结
                </Button>
              }
            >
              <form
                id="freeze-ledger"
                className="flex flex-col gap-4"
                onSubmit={(e) => {
                  e.preventDefault()
                  const ref = String(new FormData(e.currentTarget).get('attestation'))
                  void act(async () => {
                    await book.freeze(panel.spec, ref)
                    return null
                  }, '已冻结，核对人可以执行。')
                }}
              >
                <p>
                  {panel.spec.definition.period} · {name(panel.spec.definition.metric)} 对照{' '}
                  {name(panel.spec.definition.controlMetric)} · {panel.spec.definition.batch}
                </p>
                <p>
                  分组 {panel.spec.definition.groupKey ?? '仅总计'} /{' '}
                  {panel.spec.definition.controlKey ?? '仅总计'} · {panel.spec.definition.unit} ·{' '}
                  {rounding[panel.spec.definition.rounding]}保留 {panel.spec.definition.scale} 位
                </p>
                <Field label="独立报表复核凭据编号" hint="仅填编号，不填写业务数据或凭据内容。">
                  {(id, hint) => (
                    <input
                      id={id}
                      aria-describedby={hint}
                      name="attestation"
                      pattern="[A-Za-z0-9_.\-]{3,80}"
                      required
                    />
                  )}
                </Field>
                <label className="bi-choice">
                  <input type="checkbox" required />
                  已核实独立来源、组织范围、时间口径、单位与分组编码一致
                </label>
                {notice}
              </form>
            </BiDialog>
          )}
          {panel?.action === 'run' && (
            <BiDialog
              title="核对结果"
              onClose={close}
              wide
              footer={
                <>
                  <Button variant="outline" size="sm" onPress={close}>
                    关闭
                  </Button>
                  {pending(panel.run) && (
                    <Button
                      size="sm"
                      isDisabled={busy}
                      onPress={() => void act(() => book.cancel(panel.run))}
                    >
                      取消执行
                    </Button>
                  )}
                </>
              }
            >
              <p role="status" className="bi-num">
                {STATES[panel.run.state]} · {reconcileSummary(panel.run)}
              </p>
              {notice}
              {panel.run.counts && !panel.run.details.length && (
                <p>当前节点没有可用明细，请重新执行核对。</p>
              )}
              {!!panel.run.details.length && (
                <div className="bi-table-wrap bi-table-scroll">
                  <table className="bi-table" aria-label="分组核对结果">
                    <thead>
                      <tr>
                        {['编码', '实际', '控制', '差额', '核对结果'].map((t) => (
                          <th key={t}>{t}</th>
                        ))}
                      </tr>
                    </thead>
                    <tbody>
                      {panel.run.details.map((d) => (
                        <tr key={d.code}>
                          <td>{d.code === '__TOTAL__' ? '总计' : d.code}</td>
                          {[d.actual, d.expected, d.delta].map((x, i) => (
                            <td className="bi-num" key={i}>
                              {x ?? '—'}
                            </td>
                          ))}
                          <td>{REASONS[d.reason] ?? d.reason}</td>
                        </tr>
                      ))}
                    </tbody>
                  </table>
                </div>
              )}
            </BiDialog>
          )}
        </>
      )}
    </>
  )
}

function SpecEditor({
  previous,
  metrics,
  busy,
  error,
  close,
  save,
}: {
  previous?: FrozenSpec
  metrics: SourceMetric[]
  busy: boolean
  error: string
  close: () => void
  save: (d: Reconciliation) => void
}) {
  const old = previous?.definition
  const [metric, choose] = useState(old?.metric ?? '')
  const [control, controlMetric] = useState(old?.controlMetric ?? '')
  const [group, setGroup] = useState(old?.groupKey ?? '')
  const a = metrics.find((m) => m.key === metric)
  const candidates = metrics.filter(
    (m) => m.kind === 'FILE' && m.dataset !== a?.dataset && a?.unit === m.unit,
  )
  const b = candidates.find((m) => m.key === control)
  const options = (items: SourceMetric[]) =>
    items.map((m) => (
      <option value={m.key} key={m.key}>
        {m.name} · {m.datasetName} · {m.unit} · v{m.revision}
      </option>
    ))
  const submit = (form: HTMLFormElement) => {
    if (!a || !b) return
    const values = new FormData(form)
    const read = (key: string) => String(values.get(key) ?? '').trim()
    save({
      metric: a.key,
      controlDataset: b.dataset,
      controlMetric: b.key,
      groupKey: group || null,
      controlKey: group ? read('controlKey') : null,
      period: read('period'),
      unit: a.unit,
      batch: read('batch'),
      scale: Number(read('scale')),
      rounding: read('rounding') as Reconciliation['rounding'],
      scopeRef: read('scope') as Reconciliation['scopeRef'],
    })
  }
  return (
    <BiDialog
      title={previous ? '新建对账修订' : '新建对账'}
      wide
      onClose={close}
      subtitle="控制数必须来自独立报表。两侧均按当前权限读取，无法核实范围时停止对账。"
      footer={
        <>
          <Button size="sm" variant="outline" onPress={close}>
            取消
          </Button>
          <Button size="sm" type="submit" form="new-ledger" isDisabled={!a || !b || busy}>
            保存口径
          </Button>
        </>
      }
    >
      <form
        id="new-ledger"
        className="flex flex-col gap-5"
        onSubmit={(e) => {
          e.preventDefault()
          submit(e.currentTarget)
        }}
      >
        <fieldset>
          <legend className="mb-2 font-semibold">数据来源</legend>
          <div className="bi-form-grid-2">
            <Field label="实际指标" hint="支持版本可固定、可按月求和的金额。">
              {(id, h) => (
                <BiSelect
                  id={id}
                  aria-describedby={h}
                  required
                  value={metric}
                  onChange={(e) => {
                    choose(e.target.value)
                    controlMetric('')
                    setGroup('')
                  }}
                >
                  <option value="">选择实际指标</option>
                  {options(metrics)}
                </BiSelect>
              )}
            </Field>
            <Field label="独立控制指标" hint="只列同单位、来自另一份上传文件的指标。">
              {(id, h) => (
                <BiSelect
                  id={id}
                  aria-describedby={h}
                  required
                  value={control}
                  onChange={(e) => controlMetric(e.target.value)}
                >
                  <option value="">选择控制指标</option>
                  {options(candidates)}
                </BiSelect>
              )}
            </Field>
            <Field label="实际分组编码">
              {(id) => (
                <BiSelect id={id} value={group} onChange={(e) => setGroup(e.target.value)}>
                  <option value="">仅核对总计</option>
                  {a?.groups.map((k) => (
                    <option key={k}>{k}</option>
                  ))}
                </BiSelect>
              )}
            </Field>
            {group && (
              <Field label="控制分组编码" hint="每组一行，另用 __TOTAL__ 表示独立总计。">
                {(id, h) => (
                  <BiSelect
                    id={id}
                    aria-describedby={h}
                    key={control}
                    required
                    name="controlKey"
                    defaultValue={old?.controlKey ?? ''}
                  >
                    <option value="">选择原始文本编码</option>
                    {b?.groups.map((k) => (
                      <option key={k}>{k}</option>
                    ))}
                  </BiSelect>
                )}
              </Field>
            )}
          </div>
          {a && !candidates.length && (
            <p className="text-muted text-xs" role="note">
              请先单独导入并发布 {a.unit} 控制表。仅总计时，一个月应只有一行。
            </p>
          )}
        </fieldset>
        <fieldset>
          <legend className="mb-2 font-semibold">对账标准</legend>
          <div className="bi-form-grid-2">
            <Field label="核对月份">
              {(id) => (
                <input id={id} name="period" type="month" required defaultValue={old?.period} />
              )}
            </Field>
            <Field label="批次编号" hint="使用字母、数字、点、短横线或下划线。">
              {(id, h) => (
                <input
                  id={id}
                  name="batch"
                  aria-describedby={h}
                  required
                  pattern="[A-Za-z0-9_.\-]{1,80}"
                  defaultValue={old?.batch}
                />
              )}
            </Field>
            <Field label="小数位数">
              {(id) => (
                <input
                  type="number"
                  min={0}
                  max={8}
                  step={1}
                  id={id}
                  name="scale"
                  required
                  defaultValue={old?.scale ?? 2}
                />
              )}
            </Field>
            <Field label="舍入方式">
              {(id) => (
                <BiSelect name="rounding" id={id} defaultValue={old?.rounding ?? 'HALF_UP'}>
                  {Object.entries(rounding).map(([key, label]) => (
                    <option key={key} value={key}>
                      {label}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            <Field label="核对范围" hint="两侧必须均可读全表，或均限定为同一个组织。">
              {(id, h) => (
                <BiSelect
                  name="scope"
                  id={id}
                  aria-describedby={h}
                  defaultValue={old?.scopeRef ?? 'ALL'}
                >
                  <option value="ALL">完整范围</option>
                  <option value="PARTITION">单一授权组织</option>
                </BiSelect>
              )}
            </Field>
          </div>
        </fieldset>
        {error && (
          <p className="notice bad" role="alert">
            {error}
          </p>
        )}
      </form>
    </BiDialog>
  )
}
