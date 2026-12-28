import { useEffect, useState, type ReactNode } from 'react'
import { dataHealth, needsReview, qualityRange, type DataHealthReport } from '../../lib/dataHealth'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import { ImpactPanel } from '../ImpactPanel'
import { LineageButton } from '../LineageCenter'
import { BiDialog } from '../ui'

const labels: Record<string, string> = {
  FRESH: '按时',
  LATE: '延迟',
  UNDECLARED: '未声明',
  UNKNOWN: '未知',
  UNCHECKED: '未检查',
  PASS: '已通过',
  FAIL: '未通过',
  MATCHED: '一致',
  MISMATCH: '存在差异',
  REVIEW_REQUIRED: '待复核',
  CANCELLED: '已取消',
  FAILED: '失败',
  QUEUED: '排队中',
  RUNNING: '执行中',
  OK: '已同步',
}
function time(value?: string | null) {
  return value ? new Date(value).toLocaleString('zh-CN', { hour12: false }) : '—'
}
function latency(value?: number | null) {
  return value == null ? '—' : value + ' ms'
}

function Table({ name, head, children }: { name: string; head: string[]; children: ReactNode }) {
  return (
    <div className="min-w-0 overflow-x-auto">
      <table
        aria-label={name}
        className="bi-num w-full text-left text-sm [&_td]:border-b [&_td]:border-separator [&_td]:py-3 [&_td]:pr-4 [&_td]:align-top [&_th]:whitespace-nowrap [&_th]:border-b [&_th]:border-separator [&_th]:py-2 [&_th]:pr-4 [&_th]:text-xs [&_th]:font-medium [&_th]:text-muted"
      >
        <thead>
          <tr>
            {head.map((h) => (
              <th key={h} scope="col">
                {h}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>{children}</tbody>
      </table>
    </div>
  )
}

function Impact({
  name,
  asset,
  kind,
}: {
  name: string
  asset: string
  kind: 'metric' | 'dataset'
}) {
  const [open, setOpen] = useState(false)
  return (
    <>
      <button
        type="button"
        className="bi-link-btn"
        aria-label={'查看影响 · ' + name}
        onClick={() => setOpen(true)}
      >
        查看影响
      </button>
      {open && (
        <BiDialog wide title={'当前影响 · ' + name} onClose={() => setOpen(false)}>
          <ImpactPanel target={{ type: kind, key: asset, version: 0 }} overview />
        </BiDialog>
      )}
    </>
  )
}

function Datasets({ report }: { report: DataHealthReport }) {
  const [risk, setRisk] = useState(false)
  const rows = report.datasets
  const visible = risk ? rows.filter(needsReview) : rows
  const count = (test: (row: DataHealthReport['datasets'][number]) => boolean) =>
    rows.filter(test).length
  const indicators = [
    ['可见数据集', rows.length],
    ['延迟', count((r) => r.freshness === 'LATE')],
    ['时效未知或未声明', count((r) => ['UNKNOWN', 'UNDECLARED'].includes(r.freshness))],
    ['质量未通过', count((r) => r.outcome === 'FAIL')],
    ['检查完整覆盖', count((r) => r.coverage === 'FULL') + ' / ' + rows.length],
  ]
  return (
    <section
      aria-label="数据时效与质量"
      className="flex min-w-0 flex-col gap-3 rounded-xl border border-separator bg-surface p-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className="m-0 text-sm font-semibold">数据时效与质量</h3>
        <label className="bi-choice text-xs">
          <input type="checkbox" checked={risk} onChange={(e) => setRisk(e.target.checked)} />
          仅看待核实
        </label>
      </div>
      <dl className="m-0 grid grid-cols-2 gap-4 rounded-lg bg-surface-secondary p-3 sm:grid-cols-3 lg:grid-cols-5">
        {indicators.map(([label, value]) => (
          <div key={label}>
            <dt className="text-xs text-muted">{label}</dt>
            <dd className="bi-num m-0 mt-1 text-lg font-semibold">{value}</dd>
          </div>
        ))}
      </dl>
      <p className="m-0 text-xs text-muted">
        业务日期 {report.businessDay}
        。时效显示最新水位，质量按当前版本核对所选天数，截止应到日。未声明时使用最新数据日或业务日期。仅覆盖部分日期时，检查通过也不代表全期正常。
      </p>
      {visible.length === 0 ? (
        <p className="m-0 text-sm text-muted">
          {rows.length ? '筛选后没有记录' : '当前没有可见数据集'}
        </p>
      ) : (
        <Table
          name="数据集检查"
          head={['数据集', '时效 · 实到 / 应到', '质量 · 覆盖', '检查区间', '关联信息']}
        >
          {visible.map((row) => (
            <tr key={row.key}>
              <td className="min-w-36 max-w-72 break-words">
                <strong className="font-medium">{row.name}</strong>
                <div>
                  <Impact kind="dataset" name={row.name} asset={row.key} />
                </div>
              </td>
              <td className="whitespace-nowrap">
                <span className={row.freshness === 'LATE' ? 'text-danger' : ''}>
                  {labels[row.freshness]}
                </span>
                <div className="mt-1 text-xs text-muted">
                  {row.latest?.replace('T', ' ') ?? '—'} / {row.expected?.replace('T', ' ') ?? '—'}
                </div>
              </td>
              <td className="whitespace-nowrap">
                <span className={row.outcome === 'FAIL' ? 'text-danger' : ''}>
                  {labels[row.outcome]}
                </span>
                {row.held && <span> · 自动判断暂停</span>}
                <div className="mt-1 text-xs text-muted">
                  {qualityRange(row)}
                  {row.ruleVersion > 0 ? ' · 规则 v' + row.ruleVersion : ''}
                </div>
              </td>
              <td className="whitespace-nowrap text-xs">
                {row.fromDay}
                <div className="mt-1 text-muted">至 {row.throughDay}</div>
              </td>
              <td className="min-w-28">
                <details>
                  <summary className="cursor-pointer text-xs">
                    {row.syncState === 'FAILED' ? '同步失败' : '同步与策略'}
                  </summary>
                  <dl className="m-0 mt-2 space-y-2 text-xs">
                    {[
                      ['时效检查', time(row.verifiedAt)],
                      ['最近已提交检查', time(row.checkedAt)],
                      ['数据更新通知', time(row.refreshedAt)],
                      ['最近同步成功', time(row.syncedAt)],
                      ['同步状态', labels[row.syncState ?? ''] ?? '未知'],
                      [
                        '访问策略',
                        row.policyVersion
                          ? 'v' + row.policyVersion + ' · ' + time(row.policyAt)
                          : '未配置',
                      ],
                    ].map(([label, value]) => (
                      <div key={label}>
                        <dt className="text-muted">{label}</dt>
                        <dd className="m-0">{value}</dd>
                      </div>
                    ))}
                  </dl>
                </details>
              </td>
            </tr>
          ))}
        </Table>
      )}
    </section>
  )
}

function Changes({ report }: { report: DataHealthReport }) {
  return (
    <section
      aria-label="口径与对账"
      className="flex min-w-0 flex-col gap-3 rounded-xl border border-separator bg-surface p-4"
    >
      <h3 className="m-0 text-sm font-semibold">口径与对账</h3>
      {report.transitions.length === 0 ? (
        <p className="m-0 text-xs text-muted">所选时段没有记录到可见的口径批准或回滚。</p>
      ) : (
        <Table
          name="已生效的口径变更"
          head={['切换时间', '指标', '当次变更', '当前口径', '影响范围']}
        >
          {report.transitions.map((r, i) => (
            <tr key={r.key + r.changedAt + i}>
              <td className="whitespace-nowrap">{time(r.changedAt)}</td>
              <td>{r.name}</td>
              <td className="whitespace-nowrap">
                {r.rollback ? '回滚' : '批准'} ·{' '}
                {r.previous == null ? '首次生效' : 'v' + r.previous} → v{r.next}
              </td>
              <td>v{r.current}</td>
              <td>
                <Impact kind="metric" name={r.name} asset={r.key} />
              </td>
            </tr>
          ))}
        </Table>
      )}
      <h4 className="m-0 mt-1 text-sm font-semibold">我的财务对账</h4>
      <p className="m-0 text-xs text-muted">
        仅展示本人最近 30 项任务中，所选时段内仍有权限查看的核对结果。差异与待复核不等于已确认错查。
      </p>
      {report.balances.length === 0 ? (
        <p className="m-0 text-sm text-muted">没有可查看的对账任务</p>
      ) : (
        <Table
          name="本人对账结果"
          head={['发起时间', '方案版本', '状态', '差异项', '缺失项', '未确认']}
        >
          {report.balances.map((r, i) => (
            <tr key={r.createdAt + i}>
              <td className="whitespace-nowrap">{time(r.createdAt)}</td>
              <td>v{r.version}</td>
              <td>{labels[r.state] ?? '未知'}</td>
              <td>{r.different ?? '—'}</td>
              <td>{r.missing ?? '—'}</td>
              <td>{r.uncertain ?? '—'}</td>
            </tr>
          ))}
        </Table>
      )}
    </section>
  )
}

function Boards({ report }: { report: DataHealthReport }) {
  return (
    <section
      aria-label="看板运行"
      className="flex min-w-0 flex-col gap-3 rounded-xl border border-separator bg-surface p-4"
    >
      <h3 className="m-0 text-sm font-semibold">看板运行</h3>
      <p className="m-0 text-xs text-muted">
        只含已发布看板的数据组件与整板导出，按服务端收到的同批请求计算。首项成功、最后结束分别取各批次的最大耗时。导出仅统计文件生成，不代表下载完成。血缘以当前发布版为准。
      </p>
      {report.boards.length === 0 ? (
        <p className="m-0 text-sm text-muted">所选时段未记录到可见看板请求</p>
      ) : (
        <Table
          name="看板取数与导出"
          head={[
            '看板 · 版本',
            '批次',
            '局部 / 全部失败',
            '异常请求 / 全部',
            '首项成功 / 最后结束',
            '最慢请求',
            '最近结束',
          ]}
        >
          {report.boards.map((r) => (
            <tr key={r.key + r.version + r.kind}>
              <td className="min-w-36 max-w-72 break-words">
                {r.name} · v{r.version}
                <div className="mt-1 text-xs text-muted">
                  {r.kind === 'EXPORT' ? '导出' : '组件'} ·{' '}
                  <LineageButton
                    label="当前血缘"
                    name={r.name}
                    target={{ kind: 'dashboard', key: r.key }}
                  />
                </div>
              </td>
              <td>{r.batches}</td>
              <td>
                {r.partial} / {r.unsuccessful}
              </td>
              <td>
                {r.errors} / {r.requests}
                {r.errors > 0 && (
                  <div className="mt-1 min-w-28 text-xs text-muted">
                    超时 {r.timeouts} · 中断 {r.cancelled} · 无权 {r.denied}
                  </div>
                )}
              </td>
              <td className="whitespace-nowrap">
                {latency(r.firstMs)} / {latency(r.lastMs)}
              </td>
              <td className="whitespace-nowrap">{latency(r.slowestMs)}</td>
              <td>{time(r.latest)}</td>
            </tr>
          ))}
        </Table>
      )}
    </section>
  )
}

function HealthWindow({ hours }: { hours: number }) {
  const cacheKey = `dataHealth:${hours}`
  const [report, setReport] = useState<DataHealthReport | undefined>(() =>
    getDiagnosticsCache<DataHealthReport>(cacheKey),
  )
  const [error, setError] = useState(false)
  useEffect(() => {
    const abort = new AbortController()
    const epoch = diagnosticsCacheSession()
    void dataHealth(hours, abort.signal).then(
      (data) => {
        if (!abort.signal.aborted) {
          setDiagnosticsCache(cacheKey, data, epoch)
          setReport(data)
        }
      },
      () => {
        if (!abort.signal.aborted) setError(true)
      },
    )
    return () => abort.abort()
  }, [hours, cacheKey])
  if (error)
    return (
      <p role="alert" className="text-sm text-danger">
        数据健康暂时无法加载，请刷新重试。
      </p>
    )
  if (!report)
    return (
      <p role="status" className="text-sm text-muted">
        正在核对数据健康…
      </p>
    )
  return (
    <div className="flex min-w-0 flex-col gap-4">
      <Datasets report={report} />
      <p className="bi-num m-0 text-xs text-muted">
        以下记录按实际运行时间统计 · {time(report.since)} 至 {time(report.until)}
      </p>
      <Changes report={report} />
      <Boards report={report} />
    </div>
  )
}

export function DataHealth({ hours, revision }: { hours: number; revision: number }) {
  return <HealthWindow key={hours + '-' + revision} hours={hours} />
}
