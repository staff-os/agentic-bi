import { Alert, Button } from '@heroui/react'
import { Gauge } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../lib/api'
import {
  CAPABILITY,
  conditionResult,
  evaluationProblem,
  readReport,
  readPractice,
  type PracticeSummary,
  stateHint,
  stateName,
  unmetBefore,
  type AdmissionChange,
  type AdmissionState,
  type AdmissionView,
  type CapabilityView,
  type EvaluationDraft,
  type EvaluationKind,
} from '../lib/automation'
import { choiceSummary, type ChoiceCounts } from '../lib/datasetChoice'
import { formatTime } from '../lib/datasource'
import { modes } from '../lib/hints'
import { Field } from './Field'
import { BiDialog, BiSelect } from './ui'

/** 自动化能力的启用条件和当前状态。达标后仍由管理员确认启用。 */
export function AutomationSettings({
  initial,
  onUpdated,
}: {
  initial?: CapabilityView['capability']
  onUpdated: () => void
}) {
  const [view, setView] = useState<AdmissionView | null>(null)
  const [counts, setCounts] = useState<ChoiceCounts[] | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [recording, setRecording] = useState<CapabilityView | null>(null)
  useEffect(() => {
    api.automation.get().then(setView, (e: Error) => setError(e.message))
    api.datasetChoice.get().then(
      (v) => setCounts(v.counts),
      () => setCounts(null),
    )
  }, [])
  const change = async (c: CapabilityView, body: AdmissionChange) => {
    setError(null)
    try {
      setView(await api.automation.change(c.capability, body))
      onUpdated()
    } catch (e) {
      setError((e as Error).message)
      await api.automation.get().then(setView, () => undefined)
    }
  }
  return (
    <section aria-labelledby="automation" className="flex flex-col gap-3">
      <h3
        id="automation"
        className="m-0 flex items-center gap-2 text-base font-semibold tracking-tight text-foreground"
      >
        <Gauge className="h-4 w-4 text-accent" aria-hidden="true" />
        <span>自动化准入</span>
      </h3>
      <p className="m-0 text-xs text-muted">
        条件全部满足后由租户管理员确认启用。启用后，最近 50 次使用中有 3 次被用户否定会自动退回。
      </p>
      {error && (
        <Alert status="danger" role="alert">
          <Alert.Content>
            <Alert.Description>{error}</Alert.Description>
          </Alert.Content>
        </Alert>
      )}
      {view && <PracticePreview />}
      {view?.capabilities.map((c) => (
        <CapabilityCard
          key={`${c.capability}-${c.revision}-${c.state}`}
          view={c}
          expanded={initial === c.capability}
          canManage={view.canManage}
          counts={c.capability === 'DATASET_CHOICE' ? counts : null}
          onChange={(body) => change(c, body)}
          onRecord={() => setRecording(c)}
        />
      ))}
      {recording && (
        <EvaluationDialog
          capability={recording.capability}
          onClose={() => setRecording(null)}
          onSaved={(v) => {
            setView(v)
            onUpdated()
            setRecording(null)
          }}
        />
      )}
    </section>
  )
}

function CapabilityCard({
  expanded,
  view,
  canManage,
  counts,
  onChange,
  onRecord,
}: {
  expanded: boolean
  view: CapabilityView
  canManage: boolean
  counts: ChoiceCounts[] | null
  onChange: (body: AdmissionChange) => Promise<void>
  onRecord: () => void
}) {
  const { capability: key, state, revision, recent } = view
  const [next, setNext] = useState<AdmissionState>(state)
  const [aware, setAware] = useState(false)
  const [resetting, setResetting] = useState(false)
  const [busy, setBusy] = useState(false)
  const unmet = unmetBefore(view, next)
  const send = async (body: AdmissionChange) => {
    setBusy(true)
    await onChange(body)
    setBusy(false)
    setResetting(false)
    setAware(false)
  }
  return (
    <section
      aria-label={CAPABILITY[key].name}
      className="flex flex-col gap-3 rounded-xl border border-separator bg-surface px-4 py-3 text-sm"
    >
      <div className="flex flex-wrap items-baseline justify-between gap-2">
        <h4 className="m-0 text-sm font-semibold text-foreground">{CAPABILITY[key].name}</h4>
        <p className="m-0 text-xs text-muted">
          当前：{stateName(key, state)}。
          {view.returned
            ? `系统于 ${formatTime(view.changedAt ?? '')} 自动退回`
            : view.actor && view.changedAt
              ? `${view.actor} 于 ${formatTime(view.changedAt)} 更新`
              : '沿用默认设置'}
        </p>
      </div>
      {canManage ? (
        <div className="flex flex-col gap-3">
          <div className="flex flex-wrap items-start gap-3">
            <div className="w-full sm:max-w-sm">
              <Field label={CAPABILITY[key].field} hint={stateHint(key, next)}>
                {(id, desc) => (
                  <BiSelect
                    id={id}
                    aria-describedby={desc}
                    value={next}
                    disabled={busy}
                    onChange={(e) => {
                      setNext(e.target.value as AdmissionState)
                      setAware(false)
                    }}
                  >
                    {(Object.keys(CAPABILITY[key].states) as AdmissionState[]).map((s) => (
                      <option key={s} value={s}>
                        {stateName(key, s)}
                      </option>
                    ))}
                  </BiSelect>
                )}
              </Field>
            </div>
            <Button
              className="mt-5"
              variant="primary"
              size="sm"
              isDisabled={busy || next === state || (unmet > 0 && !aware)}
              onPress={() =>
                void send({ revision, state: next, revalidate: false, acknowledged: aware })
              }
            >
              应用
            </Button>
          </div>
          {unmet > 0 && (
            <div className="bi-choice-group">
              <label className="bi-choice">
                <input
                  type="checkbox"
                  checked={aware}
                  onChange={(e) => setAware(e.target.checked)}
                />
                <span>已了解还有 {unmet} 项条件未满足，仍要启用</span>
              </label>
            </div>
          )}
        </div>
      ) : (
        <p className="m-0 text-muted">{stateHint(key, state)} 模式由租户管理员调整。</p>
      )}
      <details open={expanded} className="min-w-0">
        <summary className="cursor-pointer py-1 text-sm font-medium">
          启用条件{' '}
          <span className="bi-num ml-2 text-xs text-muted">
            已满足 {view.conditions.filter((c) => c.met).length} / {view.conditions.length} 项
          </span>
        </summary>
        <div className="bi-table-wrap mt-2">
          <table className="bi-table" aria-label={`${CAPABILITY[key].name}的启用条件`}>
            <thead>
              <tr>
                <th scope="col">条件</th>
                <th scope="col">要求</th>
                <th scope="col">当前</th>
                <th scope="col">结果</th>
              </tr>
            </thead>
            <tbody>
              {view.conditions.map((c) => (
                <tr key={c.key}>
                  <td className="text-xs">{c.name}</td>
                  <td className="text-xs text-muted">{c.required}</td>
                  <td className="bi-num text-xs">{c.current}</td>
                  <td
                    className={`bi-num text-xs ${c.met ? 'text-muted' : 'font-medium text-foreground'}`}
                  >
                    {conditionResult(c)}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {recent && (
          <p className="bi-num m-0 text-xs text-muted">
            启用后最近 {recent.checked} 次使用中，{recent.failed} 次被用户否定（达到 {recent.limit}{' '}
            次自动退回）。
          </p>
        )}
        {counts && counts.length > 0 && (
          <ul className="bi-num m-0 list-none p-0 text-xs text-muted">
            {counts.map((c) => (
              <li key={c.mode}>
                近 30 天{modes[c.mode]}：{choiceSummary(c)}
              </li>
            ))}
          </ul>
        )}
      </details>
      {canManage && (
        <div className="flex flex-wrap items-center gap-2 border-t border-separator pt-3">
          <Button variant="secondary" size="sm" isDisabled={busy} onPress={onRecord}>
            登记验证成绩
          </Button>
          {resetting ? (
            <>
              <span className="text-xs text-foreground">
                之前的成绩和观察记录不再计入{state === 'ENABLED' ? '，并回到观察状态' : ''}。
              </span>
              <Button
                variant="danger-soft"
                size="sm"
                isDisabled={busy}
                onPress={() => void send({ revision, revalidate: true, acknowledged: false })}
              >
                确认重新验证
              </Button>
              <Button variant="secondary" size="sm" onPress={() => setResetting(false)}>
                取消
              </Button>
            </>
          ) : (
            <Button
              variant="secondary"
              size="sm"
              isDisabled={busy}
              onPress={() => setResetting(true)}
            >
              标记需要重新验证
            </Button>
          )}
        </div>
      )}
    </section>
  )
}

function EvaluationDialog({
  capability,
  onClose,
  onSaved,
}: {
  capability: CapabilityView['capability']
  onClose: () => void
  onSaved: (v: AdmissionView) => void
}) {
  const blind = capability === 'DATASET_CHOICE'
  const [report, setReport] = useState<EvaluationDraft | null>(null)
  const [kind, setKind] = useState<EvaluationKind>('ATTRIBUTION_CASES')
  const [reference, setReference] = useState('')
  const [total, setTotal] = useState('')
  const [failed, setFailed] = useState('0')
  const [error, setError] = useState<string | null>(null)
  const [busy, setBusy] = useState(false)
  const read = async (file: File | undefined) => {
    setReport(null)
    setError(null)
    if (!file) return
    try {
      setReport(readReport(await file.text()))
    } catch (e) {
      setError((e as Error).message)
    }
  }
  const save = async () => {
    const problem = blind
      ? report
        ? null
        : '请选择盲测报告。'
      : evaluationProblem(reference, total, failed)
    setError(problem)
    if (problem) return
    setBusy(true)
    try {
      onSaved(
        await api.automation.record(
          report ?? { kind, reference, total: Number(total), failed: Number(failed), wrong: 0 },
        ),
      )
    } catch (e) {
      setError((e as Error).message)
      setBusy(false)
    }
  }
  return (
    <BiDialog
      onClose={onClose}
      title="登记验证成绩"
      footer={
        <>
          <Button type="button" variant="secondary" onPress={onClose}>
            取消
          </Button>
          <Button type="submit" form="bi-evaluation" variant="primary" isDisabled={busy}>
            {busy ? '正在登记' : '登记'}
          </Button>
        </>
      }
    >
      <form
        id="bi-evaluation"
        className="flex flex-col gap-4"
        onSubmit={(e) => {
          e.preventDefault()
          void save()
        }}
      >
        {error && (
          <Alert status="danger" role="alert">
            <Alert.Content>
              <Alert.Description>{error}</Alert.Description>
            </Alert.Content>
          </Alert>
        )}
        {blind ? (
          <>
            <Field
              label="盲测报告"
              hint="选择盲测脚本生成的 report.json。只上传汇总数字，题目编号和答案留在本机。同一套题只接受首次成绩。"
            >
              {(id, desc) => (
                <input
                  id={id}
                  aria-describedby={desc}
                  type="file"
                  accept=".json"
                  onChange={(e) => void read(e.target.files?.[0])}
                />
              )}
            </Field>
            {report && (
              <p className="bi-num m-0 text-xs text-foreground">
                自动选用 {report.total} 题，没有判为正确 {report.failed} 题，其中错误执行{' '}
                {report.wrong} 题。待复核的题按不正确计。
              </p>
            )}
          </>
        ) : (
          <>
            <Field label="成绩种类">
              {(id) => (
                <BiSelect
                  id={id}
                  value={kind}
                  onChange={(e) => setKind(e.target.value as EvaluationKind)}
                >
                  <option value="ATTRIBUTION_CASES">已知原因的归因样例</option>
                  <option value="ALERT_REPLAY">真实业务数据回放</option>
                </BiSelect>
              )}
            </Field>
            <Field label="材料编号" hint="样例集或回放记录的编号。同一套材料只接受首次成绩。">
              {(id, desc) => (
                <input
                  id={id}
                  aria-describedby={desc}
                  className="bi-input w-full"
                  maxLength={80}
                  value={reference}
                  onChange={(e) => setReference(e.target.value.trim())}
                />
              )}
            </Field>
            <div className="bi-form-grid-2">
              <Field label={kind === 'ALERT_REPLAY' ? '触发次数' : '样例数'}>
                {(id) => (
                  <input
                    id={id}
                    className="bi-input bi-num w-full"
                    inputMode="numeric"
                    value={total}
                    onChange={(e) => setTotal(e.target.value)}
                  />
                )}
              </Field>
              <Field label={kind === 'ALERT_REPLAY' ? '误报次数' : '错误归因数'}>
                {(id) => (
                  <input
                    id={id}
                    className="bi-input bi-num w-full"
                    inputMode="numeric"
                    value={failed}
                    onChange={(e) => setFailed(e.target.value)}
                  />
                )}
              </Field>
            </div>
          </>
        )}
      </form>
    </BiDialog>
  )
}

function PracticePreview() {
  const [rows, setRows] = useState<PracticeSummary[]>([])
  const [error, setError] = useState('')
  return (
    <details className="border-t border-separator py-2 text-sm">
      <summary className="cursor-pointer font-medium">本机查看练习对照</summary>
      <p className="mt-2 text-xs text-muted">
        读取
        smoke-report.json。仅在当前页面查看，文件不上传，不写入启用依据。反问次数与答对题数可重叠。
      </p>
      <Field label="练习报告">
        {(id) => (
          <input
            id={id}
            type="file"
            accept=".json"
            onChange={async (e) => {
              const file = e.target.files?.[0]
              setRows([])
              setError('')
              if (!file) return
              try {
                if (file.size > 8 * 1024 * 1024) throw new Error('练习报告请限制在 8 MB 内。')
                setRows(readPractice(await file.text()))
              } catch (ex) {
                setError(ex instanceof Error ? ex.message : '读取失败')
              }
            }}
          />
        )}
      </Field>
      {error && <p role="alert">{error}</p>}
      {!!rows.length && (
        <div className="bi-table-wrap">
          <table className="bi-table" aria-label="练习结果对照">
            <thead>
              <tr>
                {['自动选数', '正确 / 全部', '错误执行', '待核实', '反问', '选用覆盖率'].map(
                  (k) => (
                    <th key={k}>{k}</th>
                  ),
                )}
              </tr>
            </thead>
            <tbody>
              {rows.map((r, i) => (
                <tr key={i} className="bi-num">
                  <th scope="row">{i ? '开启' : '关闭'}</th>
                  <td>
                    {r.correct} / {r.total}
                  </td>
                  <td>{r.wrong}</td>
                  <td>{r.unresolved}</td>
                  <td>{r.clarified ?? '未记录'}</td>
                  <td>{((100 * r.picked) / r.total).toFixed(1)}%</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </details>
  )
}
