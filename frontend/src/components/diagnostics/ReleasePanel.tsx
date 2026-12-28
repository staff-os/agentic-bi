import { useEffect, useRef, useState } from 'react'
import { api } from '../../lib/api'
import { CAPABILITY, stateName, type AdmissionView } from '../../lib/automation'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import {
  assessment,
  buildName,
  loadReleases,
  parseReleaseCheck,
  sameBuild,
  type ReleaseReport,
  type ReleaseCheck,
  type ReleaseSlice,
} from '../../lib/releaseComparison'
import { percent } from '../../lib/operationDesk'
import { BiSelect } from '../ui'

const panel = 'min-w-0 rounded-xl border border-separator bg-surface p-4'
const hint = 'm-0 text-xs leading-5 text-muted'
const title = 'm-0 text-sm font-semibold'
const table =
  'bi-num w-full text-left text-xs whitespace-nowrap [&_td]:py-3 [&_td]:pr-5 [&_th]:pr-5 [&_th]:py-3 [&_th]:font-medium [&_tr]:border-b [&_tr]:border-separator'
const when = (s: string) => new Date(s).toLocaleString('zh-CN', { hour12: false })
const dimensions = { overall: '全部操作', standard: '普通问数与对话', analysis: '分析与计划' }
type Path = keyof typeof dimensions

function VersionPicker({
  name,
  rows,
  index,
  select,
}: {
  name: string
  rows: ReleaseSlice[]
  index: number
  select: (i: number) => void
}) {
  return (
    <label className="flex min-w-0 flex-col gap-1.5 text-xs text-muted">
      {name}
      <BiSelect
        size="sm"
        aria-label={name}
        value={index}
        onChange={(event) => select(Number(event.target.value))}
      >
        {rows.map((x, i) => (
          <option key={i} value={i}>
            {buildName(x.build)}
          </option>
        ))}
      </BiSelect>
    </label>
  )
}

function Live({ report }: { report: ReleaseReport }) {
  const { current, releases, unattributed, invalid, limited, versions } = report
  const [left, a] = useState(releases.length > 1 ? 1 : 0)
  const [right, b] = useState(0)
  const [path, selectPath] = useState<Path>('overall')
  const pair = releases.length > 1 && left !== right
  const selected = (pair ? [releases[left], releases[right]] : [releases[right]]).filter(
    (row): row is ReleaseSlice => row !== undefined,
  )
  const noData = !releases.length
  return (
    <section className={panel} aria-label="线上版本表现">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h3 className={title}>线上版本表现</h3>
          <p className={hint}>
            当前实例 · {current ? buildName(current) : '未标记'} · {when(report.from)} 至{' '}
            {when(report.until)}
          </p>
        </div>
        <BiSelect
          size="sm"
          aria-label="对照路径"
          value={path}
          onChange={(e) => selectPath(e.target.value as Path)}
        >
          {Object.entries(dimensions).map(([value, label]) => (
            <option key={value} value={value}>
              {label}
            </option>
          ))}
        </BiSelect>
      </div>
      {(limited || invalid > 0 || unattributed > 0 || versions > 50) && (
        <p className="mt-3 rounded-lg bg-surface-secondary p-3 text-xs">
          已识别 {versions} 组，最多列出 50 组。未标记 {unattributed} 次，损坏记录 {invalid} 条。
          {limited ? '受保留期或读取上限影响，样本不完整。' : ''}
        </p>
      )}
      {noData ? (
        <p className="my-6 text-center text-sm text-muted">所选时段没有可按发布版本归组的操作</p>
      ) : (
        <>
          {releases.length > 1 && (
            <div className="bi-form-grid-2 mt-4">
              <VersionPicker name="基线版本" rows={releases} index={left} select={a} />
              <VersionPicker name="对照版本" rows={releases} index={right} select={b} />
            </div>
          )}
          {!pair && (
            <p className="my-3 text-xs text-muted">
              {releases.length > 1
                ? '请选两个不同的发布批次。'
                : '只有一个发布批次，暂不判断变化。'}
            </p>
          )}
          <div className="my-2 overflow-x-auto">
            <table className={table} aria-label="发布批次对照">
              <thead>
                <tr>
                  {[
                    '版本与批次',
                    '接收 / 提交',
                    '按时 / 到期',
                    '服务端 P95',
                    '展示 / 终态',
                    '展示 P95',
                    '回退',
                    '错查 / 已核实',
                    '观测缺口',
                  ].map((x) => (
                    <th key={x}>{x}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {selected.map((row, i) => {
                  const slice = row[path],
                    c = slice.counts
                  return (
                    <tr key={i}>
                      <th scope="row">
                        <div>
                          {pair ? (i ? '对照 · ' : '基线 · ') : ''}
                          {buildName(row.build)}
                          {sameBuild(row.build, current) ? ' · 本实例' : ''}
                        </div>
                        <div className="mt-1 text-xs text-muted">
                          {when(row.first)} — {when(row.last)}
                        </div>
                      </th>
                      <td>
                        {c.accepted} / {c.total}
                      </td>
                      <td>
                        {c.onTime} / {c.due}{' '}
                        <span className="text-muted">{percent(c.onTime, c.due)}</span>
                      </td>
                      <td>
                        {slice.serverP95ms == null ? '—' : slice.serverP95ms + ' ms'}（
                        {slice.completedSamples}）
                      </td>
                      <td>
                        {c.rendered} / {c.saved}
                      </td>
                      <td>
                        {c.p95Ms == null ? '—' : c.p95Ms + ' ms'}（{c.timed}）
                      </td>
                      <td>{c.fallback}</td>
                      <td>
                        {c.wrong} / {c.reviewed}
                      </td>
                      <td>{slice.missingSignals}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
          {pair && selected.some((x) => x[path].counts.due < 20) && (
            <p className={hint}>至少一组到期样本不足 20 次，仅供排查。</p>
          )}
          <p className={hint}>
            时间为该批次在窗口内首末操作的接收时间。服务端延迟仅计已有完成终态的样本，展示延迟仅计有回执计时的样本。流量和问题构成可能不同，不能仅凭线上比例决定扩大范围。
          </p>
        </>
      )}
    </section>
  )
}

function Frozen({ report }: { report: ReleaseReport }) {
  const [data, set] = useState<ReleaseCheck>()
  const [error, fail] = useState('')
  const revision = useRef(0)
  const read = async (file?: File) => {
    const request = ++revision.current
    set(undefined)
    fail('')
    if (!file) return
    try {
      if (file.size > 32768) throw new Error()
      const parsed = parseReleaseCheck(await file.text())
      if (request === revision.current) set(parsed)
    } catch {
      if (request === revision.current)
        fail('无法核验本地摘要。请使用配套脚本生成不超过 32 KB 的 ReleaseCheck/v1 文件。')
    }
  }
  return (
    <section className={panel} aria-label="冻结任务对照">
      <h3 className={title}>冻结任务对照</h3>
      <p className={hint}>在本机读取离线配对摘要。不会上传文件、登记正式成绩或更改自动化设置。</p>
      <label className="mt-3 inline-flex cursor-pointer items-center gap-2 rounded-lg bg-surface-secondary px-3 py-2 text-xs font-medium hover:bg-surface-tertiary focus-within:outline-2 focus-within:outline-accent">
        {data ? '重新选择对照摘要' : '选择发布对照摘要'}
        <input
          className="sr-only"
          aria-label="选择发布对照摘要"
          type="file"
          accept=".json,application/json"
          onChange={(e) => {
            void read(e.target.files?.[0])
            e.target.value = ''
          }}
        />
      </label>
      {error && (
        <p role="alert" className="text-sm text-danger">
          {error}
        </p>
      )}
      {data && (
        <div className="mt-4 flex flex-col gap-2">
          <strong>{assessment(data)}</strong>
          <div className="bi-num text-xs text-muted">
            工程演练 · {data.mode} · 冻结材料 {data.pack.slice(0, 12)} · 环境{' '}
            {data.snapshot.slice(0, 12)} · {data.total} 个检查点
          </div>
          <p className={hint}>
            {report.current?.digest === data.candidate.build
              ? '当前实例与对照制品摘要匹配'
              : report.current?.digest === data.baseline.build
                ? '当前实例与基线制品摘要匹配'
                : '当前实例与演练制品未匹配，不能套用结论。'}
          </p>
          <div className="overflow-x-auto">
            <table className={table} aria-label="冻结检查点结果">
              <thead>
                <tr>
                  {[
                    '制品',
                    '通过 / 全部',
                    '数值错误',
                    '访问异常',
                    '待复核',
                    '动作覆盖缺口',
                    '原通过项回退',
                    '新增数值错误',
                    '证据变化',
                  ].map((label) => (
                    <th key={label}>{label}</th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {[data.baseline, data.candidate, data.rollback].map((x, i) => {
                  if (!x) return null
                  const diff = [undefined, data.change, data.restore][i]
                  return (
                    <tr key={i}>
                      <th>
                        {['基线', '对照', '回滚'][i]} · {x.build.slice(0, 12)}
                      </th>
                      <td>
                        {x.passed} / {data.total}
                      </td>
                      <td>{x.wrong}</td>
                      <td>{x.access}</td>
                      <td>{x.review}</td>
                      <td>{x.gaps}</td>
                      <td>{diff?.regressions ?? '—'}</td>
                      <td>{diff?.newWrong ?? '—'}</td>
                      <td>{diff?.drift ?? '—'}</td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
          <p className={hint}>
            数字均与基线配对；各类风险可能重叠。摘要由本地材料提供，需独立核对来源与运行记录。
          </p>
        </div>
      )}
    </section>
  )
}

function Gates({ value }: { value?: AdmissionView }) {
  return (
    <section className={panel} aria-label="自动化准入状态">
      <h3 className={title}>自动化准入状态</h3>
      <p className={hint}>
        沿用企业 → 口径治理 → 自动化准入。这里只读当前状态，扩大使用范围仍须由管理员按原流程确认。
      </p>
      {!value ? (
        <p role="alert" className="text-xs text-danger">
          准入状态不可用，请到口径治理核实。
        </p>
      ) : (
        <ul className="mb-0 list-none p-0">
          {value.capabilities.map((c) => (
            <li
              className="flex flex-wrap gap-3 border-t border-separator py-2 text-sm"
              key={c.capability}
            >
              <strong>{CAPABILITY[c.capability].name}</strong>
              <span>{stateName(c.capability, c.state)}</span>
              <span className="bi-num text-muted">
                满足 {c.conditions.filter((x) => x.met).length} / {c.conditions.length} 项
              </span>
              <span>{c.returned ? '已自动退回' : c.ready ? '条件已满足' : '尚未达标'}</span>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

export function ReleasePanel({ hours, revision }: { hours: number; revision: number }) {
  return <Current key={hours + '-' + revision} hours={hours} />
}

function Current({ hours }: { hours: number }) {
  const cacheKey = `releases:${hours}`
  const cached = getDiagnosticsCache<{ report: ReleaseReport; admission?: AdmissionView }>(cacheKey)
  const [report, load] = useState<ReleaseReport | undefined>(cached?.report)
  const [admission, set] = useState<AdmissionView | undefined>(cached?.admission)
  const [error, fail] = useState(false)
  useEffect(() => {
    const ac = new AbortController()
    const epoch = diagnosticsCacheSession()
    void Promise.all([
      loadReleases(hours, ac.signal),
      api.automation.get().catch(() => undefined),
    ]).then(
      ([r, a]) => {
        if (!ac.signal.aborted) {
          setDiagnosticsCache(cacheKey, { report: r, admission: a }, epoch)
          load(r)
          set(a)
        }
      },
      () => {
        if (!ac.signal.aborted) fail(true)
      },
    )
    return () => ac.abort()
  }, [hours, cacheKey])
  if (error)
    return (
      <p role="alert" className="text-danger">
        读取发布对照失败，请刷新重试。
      </p>
    )
  if (!report) return <p role="status">正在核对发布批次…</p>
  return (
    <div className="flex min-w-0 flex-col gap-4">
      <Live report={report} />
      <Frozen report={report} />
      <Gates value={admission} />
    </div>
  )
}
