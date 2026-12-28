import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  invalidateDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import { ConfirmDialog } from '../ui/ConfirmDialog'
import {
  capacityApi,
  canCancel,
  resourceLabel,
  resourceState,
  type Ticket,
  type QueryCapacity,
} from '../../lib/queryResources'

const panel = 'min-w-0 rounded-xl border border-separator bg-surface p-4'
const title = 'm-0 text-sm font-semibold'
const hint = 'm-0 mt-2 text-xs leading-5 text-muted'
const grid =
  'bi-num w-full whitespace-nowrap text-left text-[13px] [&_td]:border-t [&_td]:border-separator [&_td]:py-2 [&_td]:pr-4 [&_th]:py-3 [&_th]:pr-4 [&_th]:font-medium [&_th]:text-xs [&_th]:text-muted'
const time = (at: string) => new Date(at).toLocaleString('zh-CN', { hour12: false })

export function ResourceFairness({ revision }: { revision: number }) {
  const [update, reload] = useState(0)
  return <Current key={revision + '-' + update} refresh={() => reload((n) => n + 1)} />
}
function Current({ refresh }: { refresh: () => void }) {
  const cacheKey = 'resources'
  const [data, setData] = useState<QueryCapacity | undefined>(() =>
    getDiagnosticsCache<QueryCapacity>(cacheKey),
  )
  const [failure, fail] = useState(false)
  const [pending, select] = useState<Ticket>()
  const [busy, save] = useState(false)
  const [error, warn] = useState('')
  useEffect(() => {
    const controller = new AbortController()
    const epoch = diagnosticsCacheSession()
    void capacityApi.read(controller.signal).then(
      (value) => {
        if (!controller.signal.aborted) {
          setDiagnosticsCache(cacheKey, value, epoch)
          setData(value)
        }
      },
      () => {
        if (!controller.signal.aborted) fail(true)
      },
    )
    return () => controller.abort()
  }, [])
  if (failure)
    return (
      <p role="alert" className="text-danger">
        暂时无法读取查询资源，请刷新重试。
      </p>
    )
  if (!data) return <p role="status">正在读取本企业的查询队列…</p>
  async function cancel() {
    if (!pending || busy) return
    save(true)
    try {
      await capacityApi.cancel(pending.ticket)
      invalidateDiagnosticsCache('resources')
      refresh()
    } catch {
      warn('任务可能已结束或无法取消，请刷新后核实。')
      save(false)
    }
  }
  const cards = [
    ['正在执行', data.running + ' / ' + data.tenantLimit],
    ['排队等待', data.waiting + ' / ' + data.queueLimit],
    ['排队时限', data.timeoutMs + ' ms'],
    ['近 24 小时拒绝', data.usage.reduce((n, x) => n + x.rejected, 0)],
  ]
  return (
    <section aria-label="查询资源与排队" className="flex min-w-0 flex-col gap-4 text-sm">
      <div className={panel}>
        <h3 className={title}>查询资源与排队</h3>
        <dl className="m-0 mt-4 grid grid-cols-2 gap-4 lg:grid-cols-4">
          {cards.map(([key, value]) => (
            <div key={key}>
              <dt className="text-xs text-muted">{key}</dt>
              <dd className="bi-num m-0 mt-1 text-xl font-semibold">{value}</dd>
            </div>
          ))}
        </dl>
        <p className={hint}>
          按企业轮流分配空闲名额，同一企业内先来先执行。当前只显示本企业记录，跨节点共享限额。排队计入任务总时限，命中缓存不占用名额。
        </p>
      </div>
      <section className={panel}>
        <h3 className={title}>近 24 小时用量</h3>
        <div className="overflow-x-auto">
          <table aria-label="查询资源用量" className={grid}>
            <thead>
              <tr>
                {[
                  '任务类型',
                  '请求',
                  '完成',
                  '失败或失联',
                  '拒绝',
                  '超时',
                  '取消',
                  '累计排队 ms',
                  '累计执行 ms',
                  '取回行数',
                ].map((k) => (
                  <th key={k} scope="col">
                    {k}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {data.usage.map((r) => (
                <tr key={r.kind}>
                  <td>{resourceLabel(r.kind)}</td>
                  <td>{r.total}</td>
                  <td>{r.completed}</td>
                  <td>{r.failed}</td>
                  <td>{r.rejected}</td>
                  <td>{r.timedOut}</td>
                  <td>{r.cancelled}</td>
                  <td>{r.waitedMs}</td>
                  <td>{r.activeMs}</td>
                  <td>{r.rows}</td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        {!data.usage.length && <p className={hint}>暂无仓库查询记录</p>}
        <p className={hint}>
          截至 {time(data.until)}
          。时长以任务实际占用的毫秒数累计，并发任务分别计时。行数为执行器取回的行数，包含截断探查行，不代表数据库扫描量。
        </p>
      </section>
      <section className={panel}>
        <h3 className={title}>近期查询任务</h3>
        <div className="overflow-x-auto">
          <table aria-label="近期查询任务" className={grid}>
            <thead>
              <tr>
                {[
                  '任务尾号',
                  '提交时间',
                  '任务类型',
                  '状态',
                  '排队 ms',
                  '执行 ms',
                  '取回行数',
                  '操作',
                ].map((k) => (
                  <th key={k} scope="col">
                    {k}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {data.recent.map((r) => (
                <tr key={r.ticket}>
                  <td>{r.ticket.slice(-8)}</td>
                  <td>{time(r.at)}</td>
                  <td>{resourceLabel(r.kind)}</td>
                  <td>{resourceState(r)}</td>
                  <td>{r.waitMs}</td>
                  <td>{r.runMs}</td>
                  <td>{r.rows}</td>
                  <td>
                    {canCancel(r) ? (
                      <Button
                        variant="ghost"
                        size="sm"
                        onPress={() => {
                          warn('')
                          select(r)
                        }}
                      >
                        取消查询
                      </Button>
                    ) : (
                      '—'
                    )}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
        <p className={hint}>
          优先显示执行及排队中的任务，最多列出 30
          条。请求取消后请刷新核对结果，数据库可能需要时间停止。
        </p>
      </section>
      {pending && (
        <ConfirmDialog
          title="取消查询"
          name={resourceLabel(pending.kind) + ' · ' + pending.ticket.slice(-8)}
          description={
            <>
              <span>这会中止本次取数，已完成的任务不受影响。</span>
              {error && (
                <span role="alert" className="mt-2 block text-danger">
                  {error}
                </span>
              )}
            </>
          }
          action="确认取消查询"
          busy={busy}
          onConfirm={() => void cancel()}
          onClose={() => select(undefined)}
        />
      )}
    </section>
  )
}
