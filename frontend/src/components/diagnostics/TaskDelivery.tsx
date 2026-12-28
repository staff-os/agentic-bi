import { useEffect, useState } from 'react'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import { backlogAge, readDelivery, rate, type DeliverySummary } from '../../lib/taskDelivery'

const labels: Record<string, string> = {
  REPORT: '经营报告',
  SUBSCRIPTION: '看板订阅',
  ALERT: '指标告警',
  EMAIL: '邮件',
  INBOX: '消息中心',
  WECOM: '企业微信',
  DINGTALK: '钉钉',
  FEISHU: '飞书',
  WEBHOOK: 'Webhook',
  WAITING: '等待数据',
  MISSED: '合并漏跑',
  UNSTARTED: '到期未启动',
  RUNNING: '执行中',
  SKIPPED: '策略跳过',
  WITHHELD: '待复核',
  PARTIAL: '部分完成',
  QUIET: '未触发',
  DELIVERED: '已入队',
  SENT: '已生成',
  TRIGGERED: '已触发',
  PENDING: '等待渠道确认',
  ON_TIME: '按时交付',
  LATE: '逾时交付',
  INCOMPLETE: '渠道不全',
  OPEN: '未到截止',
  UNDELIVERED: '逾期未交付',
}

function Matrix({
  caption,
  columns,
  rows,
}: {
  caption: string
  columns: string[]
  rows: (string | number)[][]
}) {
  return (
    <div className="min-w-0 overflow-x-auto" role="group" aria-label={caption + '，可横向滚动'}>
      <table className="w-full whitespace-nowrap text-left text-[13px]" aria-label={caption}>
        <thead className="text-xs text-muted">
          <tr>
            {columns.map((c, i) => (
              <th
                key={c}
                scope="col"
                className={'py-2 font-medium ' + (i ? 'pl-4 text-right' : '')}
              >
                {c}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map(([first, ...rest], i) => (
            <tr key={i} className="border-t border-separator">
              <th scope="row" className="bi-num py-2.5 font-medium">
                {first}
              </th>
              {rest.map((v, j) => (
                <td className="bi-num py-2.5 pl-4 text-right" key={j}>
                  {v}
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

const section = 'min-w-0 rounded-xl border border-separator bg-surface p-4'
const hint = 'm-0 pt-2 text-xs leading-relaxed text-muted'
const title = 'm-0 pb-2 text-sm font-semibold'
const date = (value: string) => new Date(value).toLocaleString('zh-CN', { hour12: false })

function Summary({ data }: { data: DeliverySummary }) {
  const fields = [
    ['到期批次', data.due, '手动执行 ' + data.manual + ' 次，单独统计'],
    [
      '按时交付率',
      rate(data.onTime, data.eligible),
      data.onTime + ' / ' + data.eligible + ' 批已到截止时间',
    ],
    [
      '到期未启动',
      data.unstarted,
      '另有 ' + data.waiting + ' 批等待数据、' + data.missed + ' 批合并漏跑',
    ],
    ['当前积压', data.backlog, '最久等待 ' + backlogAge(data.oldestSeconds)],
  ]
  return (
    <>
      <div className={section}>
        <dl className="m-0 grid grid-cols-1 gap-4 sm:grid-cols-2 xl:grid-cols-4">
          {fields.map(([k, v, n]) => (
            <div key={k}>
              <dt className="text-xs text-muted">{k}</dt>
              <dd className="bi-num m-0 pt-1 text-2xl font-semibold">{v}</dd>
              <dd className="bi-num m-0 pt-1 text-xs text-muted">{n}</dd>
            </div>
          ))}
        </dl>
        <p className={hint + ' bi-num mt-4 border-t border-separator'}>
          任务时钟 {date(data.from)} 至 {date(data.through)}。整批在到期后 {data.deliveryMinutes}{' '}
          分钟内按约定渠道交付才计为按时。已过截止时间的漏跑、等待与跳过保留在分母，未产生通知的静默告警除外。
          {data.unknown > 0 ? '其中 ' + data.unknown + ' 批状态未知。' : ''}
        </p>
      </div>
      <section className={section} aria-label="调度执行">
        <h3 className={title}>调度执行</h3>
        <Matrix
          caption="分任务执行情况"
          columns={[
            '类型',
            '到期',
            '按时 / 到期应交',
            '逾时交付',
            '未启动',
            '合并漏跑',
            '等数据',
            '执行中',
            '策略跳过',
            '未触发',
            '待复核',
            '部分完成',
            '失败',
            '未知',
            '手动',
          ]}
          rows={data.tasks.map((t) => [
            labels[t.kind] ?? t.kind,
            t.due,
            t.onTime + ' / ' + t.eligible,
            t.late,
            t.unstarted,
            t.missed,
            t.waiting,
            t.running,
            t.skipped,
            t.quiet,
            t.review,
            t.partial,
            t.failed,
            t.unknown,
            t.manual,
          ])}
        />
        <p className={hint}>
          同一任务积压多个周期时，只执行最近一次，先前周期记为合并漏跑。手动执行不抵扣计划批次。升级前无法核实的历史不回填。
        </p>
      </section>
      <section className={section} aria-label="渠道交付">
        <h3 className={title}>渠道交付</h3>
        {data.channels.length ? (
          <Matrix
            caption="分渠道投递情况"
            columns={[
              '渠道',
              '投递项',
              '已接受',
              '发送尝试',
              '重试中',
              '最终失败',
              '重试成功',
              '当前积压',
              '最久等待',
            ]}
            rows={data.channels.map((c) => [
              labels[c.channel] ?? c.channel,
              c.items,
              c.accepted,
              c.attempts,
              c.retrying,
              c.failed,
              c.recovered,
              c.backlog,
              backlogAge(c.oldestSeconds),
            ])}
          />
        ) : (
          <p className={hint}>当前没有可核实的投递记录。</p>
        )}
        <p className={hint}>
          同一发件项重试后仍算一项。合并发送按实际目标计，消息中心按入箱计。渠道接受不代表收件人已读。积压含窗口开始前尚未完成的发件项。
        </p>
      </section>
      <section className={section} aria-label="最近任务批次">
        <h3 className={title}>最近任务批次</h3>
        {data.recent.length ? (
          <Matrix
            caption="最近 30 个批次"
            columns={[
              '触发时间',
              '任务尾号',
              '来源',
              '执行结果',
              '交付状态',
              '已接受 / 应投',
              '发送尝试',
              '发送失败',
            ]}
            rows={data.recent.map((b) => [
              date(b.firedAt),
              (labels[b.kind] ?? b.kind) + ' · ' + b.reference,
              b.manual ? '手动' : '定时',
              b.phase === 'FAILED' ? '执行失败' : (labels[b.phase] ?? '未知'),
              b.delivery === 'FAILED' ? '发送失败' : (labels[b.delivery] ?? '未知'),
              b.requested ? b.accepted + ' / ' + b.requested : '—',
              b.attempts,
              b.failed,
            ])}
          />
        ) : (
          <p className={hint}>当前时段暂无运行批次。</p>
        )}
        <p className={hint}>
          最多列出 30
          批。没有生成投递项或目标无法核实的批次显示「—」。请按任务尾号和触发时间核对原有运行记录。
        </p>
      </section>
    </>
  )
}

export function TaskDelivery({ hours, revision }: { hours: number; revision: number }) {
  return (
    <section className="flex min-w-0 flex-col gap-4" aria-label="任务与投递诊断">
      <Current key={hours + '-' + revision} hours={hours} />
    </section>
  )
}

function Current({ hours }: { hours: number }) {
  const cacheKey = `delivery:${hours}`
  const [data, set] = useState<DeliverySummary | undefined>(() =>
    getDiagnosticsCache<DeliverySummary>(cacheKey),
  )
  const [error, fail] = useState(false)
  useEffect(() => {
    const controller = new AbortController()
    const epoch = diagnosticsCacheSession()
    void readDelivery(hours, controller.signal).then(
      (d) => {
        if (!controller.signal.aborted) {
          setDiagnosticsCache(cacheKey, d, epoch)
          set(d)
        }
      },
      () => {
        if (!controller.signal.aborted) fail(true)
      },
    )
    return () => controller.abort()
  }, [hours, cacheKey])
  if (error)
    return (
      <p role="alert" className="m-0 text-sm text-danger">
        无法读取任务与投递诊断，请缩短观察窗口或刷新重试。
      </p>
    )
  if (!data)
    return (
      <span role="status" className="text-sm text-muted">
        正在核对执行与投递记录…
      </span>
    )
  return <Summary data={data} />
}
