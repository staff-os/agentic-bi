import { Button } from '@heroui/react'
import { ArrowRight, ChevronLeft, ChevronRight } from 'lucide-react'
import { useEffect, useState } from 'react'
import { ApiError } from '../../lib/api'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  invalidateDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import {
  comparison,
  deskApi,
  filters,
  percent,
  type DeskOverview,
  type DeskSegment,
  type DeskRow,
  type Filter,
} from '../../lib/operationDesk'
import { BiDialog, BiSelect } from '../ui'
import { RecordView, labels } from '../chat/Diagnostics'
import { ResolutionDialog } from './ResolutionDialog'

const panel = 'min-w-0 rounded-xl border border-separator bg-surface p-4'
const rule = 'border-b border-separator text-left last:border-b-0'
const title = 'm-0 text-sm font-semibold'
const kinds: Record<string, string> = {
  QUERY: '取数',
  ANALYSIS: '归因',
  REPORT: '报告',
  CHAT: '普通对话',
  HELP: '帮助',
  METADATA: '口径咨询',
  DISCOVERY: '发现数据',
  UNKNOWN: '未分类',
  PLAN: '计划操作',
  REPLACE: '替换',
  APPEND: '补充',
  VALUE: '选取值',
  DATASET: '选数据集',
  REVISE: '修订',
  OTHER: '其他',
}
const causes: Record<string, string> = {
  WRONG: '核实错查',
  FAILURE: '处理失败',
  LATE: '超时',
  DISPLAY: '展示失败',
  QUALITY_HELD: '质量暂停',
  REVIEW_BLOCKED: '审查拦截',
  FALLBACK: '模型回退',
  FEEDBACK: '收到差评',
}
const checks: Record<string, string> = {
  CORRECT: '已核对无误',
  WRONG: '已核实错查',
  INSUFFICIENT: '证据不足',
}
function time(value: string, day = true) {
  const dt = new Date(value)
  const pad = (n: number) => String(n).padStart(2, '0')
  return (
    (day ? pad(dt.getMonth() + 1) + '/' + pad(dt.getDate()) + ' ' : '') +
    pad(dt.getHours()) +
    ':' +
    pad(dt.getMinutes())
  )
}

function Highlights({ data, review }: { data: DeskOverview; review: boolean }) {
  const c = data.current,
    p = data.previous
  const diff = (a: number, b: number, x?: number, y?: number) =>
    p ? comparison(a, b, x ?? 0, y ?? 0) : '上期数据不足'
  const metrics = review
    ? [
        ['可复核结果', c.eligible, '仅统计完成的数值与报告'],
        [
          '人工复核覆盖',
          percent(c.reviewed, c.eligible),
          c.reviewed + ' / ' + c.eligible + ' 份有结论',
        ],
        ['复核发现错查', c.wrong, '在 ' + c.reviewed + ' 份已复核结果中'],
        ['待复核', c.eligible - c.reviewed, '其中证据不足 ' + c.insufficient + ' 份'],
      ]
    : [
        ['收到提交', c.total, '已接收 ' + c.accepted + ' · 未接收 ' + (c.total - c.accepted)],
        [
          '按时完成率',
          percent(c.onTime, c.due),
          c.onTime + ' / ' + c.due + ' 到期 · ' + diff(c.onTime, c.due, p?.onTime, p?.due),
        ],
        [
          '确认展示率',
          percent(c.rendered, c.saved),
          c.rendered + ' / ' + c.saved + ' 终态 · 未确认 ' + c.unknown,
        ],
        ['待处理异常', c.open, '受影响 ' + c.affected + ' 次 · 待处理 ' + c.open + ' 次'],
      ]
  return (
    <div className="grid grid-cols-2 gap-4 rounded-xl border border-separator bg-surface px-5 py-4 xl:grid-cols-4">
      {metrics.map(([key, value, note]) => (
        <div key={key} className="min-w-0">
          <div className="text-xs text-muted">{key}</div>
          <div className="bi-num my-1 text-2xl font-semibold tracking-tight">{value}</div>
          <div className="bi-num text-xs leading-5 text-muted">{note}</div>
        </div>
      ))}
    </div>
  )
}

function Timeline({ data }: { data: DeskOverview }) {
  const [hover, highlight] = useState<number>()
  const [chosen, choose] = useState<number>()
  const max = Math.max(1, ...data.trend.map((t) => t.total))
  const focus = hover ?? chosen ?? data.trend.findLastIndex((t) => t.total > 0)
  const item = data.trend[focus]
  return (
    <section className={panel} aria-label="提交趋势">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <h3 className={title}>提交趋势</h3>
        <div className="flex items-center gap-3 text-xs text-muted">
          <span className="inline-flex items-center gap-1">
            <span className="size-2 rounded-sm bg-foreground/70" />
            全部提交
          </span>
          <span className="inline-flex items-center gap-1">
            <span className="size-2 rounded-sm bg-danger" />
            其中受影响
          </span>
        </div>
      </div>
      {data.current.total === 0 ? (
        <div className="flex h-40 items-center justify-center text-sm text-muted">
          当前时段没有问数记录
        </div>
      ) : (
        <>
          <div
            className="mt-4 flex h-32 items-end gap-px border-b border-separator sm:gap-1"
            onMouseLeave={() => highlight(undefined)}
          >
            {data.trend.map((bucket, i) => (
              <button
                key={bucket.from}
                type="button"
                aria-label={
                  time(bucket.from) +
                  ' 起提交 ' +
                  bucket.total +
                  ' 次，受影响 ' +
                  bucket.affected +
                  ' 次'
                }
                aria-pressed={chosen === i}
                onMouseEnter={() => highlight(i)}
                onFocus={() => highlight(i)}
                onBlur={() => highlight(undefined)}
                onClick={() => choose(i)}
                className={`flex h-full min-w-0 flex-1 cursor-pointer flex-col justify-end rounded-t-sm border-0 p-0 focus-visible:outline-2 focus-visible:outline-accent ${focus === i ? 'bg-surface-secondary' : 'bg-transparent'}`}
              >
                {bucket.total > 0 && (
                  <span
                    className="relative block min-h-1 w-full rounded-t-sm bg-foreground/70"
                    style={{ height: (bucket.total / max) * 92 + '%' }}
                  >
                    {bucket.affected > 0 && (
                      <span
                        className="absolute inset-x-0 bottom-0 min-h-0.5 bg-danger"
                        style={{ height: (100 * bucket.affected) / bucket.total + '%' }}
                      />
                    )}
                  </span>
                )}
              </button>
            ))}
          </div>
          <div className="bi-num mt-2 flex justify-between text-xs text-muted">
            {(data.hours === 72 ? [0, 8, 16, 24] : [0, 6, 12, 18, 24]).map((i) => (
              <span key={i}>
                {time(data.trend[i]?.from ?? data.until, data.hours > 24).slice(0, 5)}
              </span>
            ))}
          </div>
          {item && (
            <p className="bi-num mt-3 mb-0 text-xs text-muted">
              {time(item.from)} 起 {data.hours / 24} 小时 · 提交 {item.total} · 已展示{' '}
              {item.rendered} · 澄清 {item.clarified} · 受影响 {item.affected}
            </p>
          )}
        </>
      )}
    </section>
  )
}

function Segments({
  rows,
  versions = false,
  intents = false,
}: {
  rows: DeskSegment[]
  versions?: boolean
  intents?: boolean
}) {
  return (
    <div className="overflow-x-auto">
      <table
        className="bi-num w-full whitespace-nowrap text-left text-xs"
        aria-label={versions ? '语义版本对照' : intents ? '问法分类' : '查询路径对照'}
      >
        <thead>
          <tr className={rule}>
            {[
              versions ? '语义版本' : intents ? '问法' : '处理路径',
              '提交',
              '按时 / 到期',
              '直接出数 / 首问',
              '澄清',
              '回退',
              '质量或审查阻断',
              '错查 / 已核实',
            ].map((x) => (
              <th key={x} className="py-3 pr-4 font-medium text-muted">
                {x}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map(({ key, counts: c }) => (
            <tr className={rule} key={key}>
              <th className="py-3 pr-4 font-medium">
                {versions
                  ? key === '0'
                    ? '版本未知'
                    : 'v' + key
                  : intents
                    ? (kinds[key] ?? '其他')
                    : key === 'STANDARD'
                      ? '普通问数与对话'
                      : '分析与计划'}
              </th>
              <td>{c.total}</td>
              <td>
                {c.onTime} / {c.due}
              </td>
              <td>
                {c.direct} / {c.questions}
              </td>
              <td>{c.clarified}</td>
              <td>{c.fallback}</td>
              <td>{c.blocked}</td>
              <td>
                {c.wrong} / {c.reviewed}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}

function Reliability({ data, inspect }: { data: DeskOverview; inspect: (id: string) => void }) {
  const c = data.current
  return (
    <>
      <div className="grid min-w-0 gap-4 xl:grid-cols-[minmax(0,1.5fr)_minmax(360px,1fr)]">
        <Timeline data={data} />
        <section className={panel} aria-label="异常分布">
          <h3 className={title}>异常分布</h3>
          {data.incidents.length === 0 ? (
            <p className="my-10 text-center text-xs text-muted">本时段未记录受影响的操作</p>
          ) : (
            <>
              <div className="my-2 flex justify-between gap-2 text-xs text-muted">
                <span>主要信号 · 最早出现</span>
                <span>待处理 / 受影响</span>
              </div>
              {data.incidents.map((v) => (
                <button
                  type="button"
                  key={v.cause}
                  onClick={() => inspect(v.example)}
                  className="flex w-full cursor-pointer flex-wrap items-center justify-between gap-1 border-0 border-t border-separator bg-transparent py-2 text-left text-xs hover:bg-surface-secondary"
                >
                  <span>
                    {causes[v.cause]}
                    <span className="bi-num ml-2 text-muted">{time(v.since)}</span>
                  </span>
                  <span className="bi-num inline-flex items-center gap-2">
                    {v.open} / {v.affected}
                    <ArrowRight className="size-3.5" aria-hidden="true" />
                  </span>
                </button>
              ))}
            </>
          )}
          <p className="m-0 mt-3 text-xs leading-5 text-muted">
            每次操作按首要信号归类。点击可查看近期样例。
          </p>
        </section>
      </div>
      <section className={panel} aria-label="处理与交付">
        <h3 className={title}>处理与交付</h3>
        <Segments rows={data.routes} />
        <div className="bi-num mt-2 flex flex-wrap gap-x-6 gap-y-1 text-xs leading-5 text-muted">
          <span>
            接收可靠性 {percent(c.accepted, c.accepted + c.dispatchFailures)}（{c.accepted} /{' '}
            {c.accepted + c.dispatchFailures}）
          </span>
          <span>派发失败 {c.dispatchFailures}</span>
          <span>处理中 {c.pending}</span>
          <span>主动停止 {c.stopped}</span>
          <span>展示失败 {c.displayFailed}</span>
          <span>断线恢复 {c.recovery}</span>
          <span>
            展示 P95 {c.p95Ms == null ? '—' : c.p95Ms + ' ms'}（计时 {c.timed} / {c.saved}）
          </span>
        </div>
        <p className="mt-2 mb-0 text-xs leading-5 text-muted">
          按时完成仅统计已到期的操作，排除提前停止。澄清、待确认可以正常完成。无回执按未知处理。
        </p>
      </section>
    </>
  )
}

function Quality({ data }: { data: DeskOverview }) {
  const c = data.current,
    r = data.resolution
  return (
    <>
      <section className={panel} aria-label="问题解决">
        <h3 className={title}>问题解决</h3>
        <div className="bi-num mt-3 flex flex-wrap items-center gap-x-6 gap-y-2 text-sm">
          <span>
            首轮直接出数 {percent(c.direct, c.questions)}（{c.direct} / {c.questions}）
          </span>
          <span>
            24 小时内解决 {percent(r.solved, r.mature)}（{r.solved} / {r.mature}）
          </span>
          <span>编辑追问 {c.edited}</span>
          <span>用户差评 {c.negative}</span>
        </div>
        {data.intents.length > 0 && <Segments rows={data.intents} intents />}
        {c.clarified > 0 && (
          <div className="bi-num mt-2 flex flex-wrap gap-x-4 text-xs">
            <strong>澄清类型</strong>
            {Object.entries(data.clarifications).map(([key, n]) => (
              <span key={key}>
                {kinds[key] ?? '其他'} {n}
              </span>
            ))}
          </div>
        )}
        <p className="mt-2 mb-0 text-xs leading-5 text-muted">
          首轮统计非选项、非已确认编辑的取数请求。澄清只统计本时段发起且已满一天的链，建议选择近 3
          天或 7 天。仍待澄清 {r.waiting}，无后续 {r.unanswered}，其他未解决 {r.other}
          ，无法关联的选择 {r.unmapped} 次。
        </p>
      </section>
      <section className={panel} aria-label="语义版本对照">
        <h3 className={title}>语义版本对照</h3>
        {data.versions.length ? (
          <Segments rows={data.versions} versions />
        ) : (
          <p className="text-sm text-muted">暂无版本记录</p>
        )}
        <p className="mt-2 mb-0 text-xs leading-5 text-muted">
          按语义模型版本统计，最多列出最新 20
          个版本。人工按需复核，差评与证据不足均不计为错查，不能推出全量准确率。
        </p>
      </section>
    </>
  )
}

function DeskList({
  data,
  filter,
  setFilter,
  onPage,
  inspect,
  act,
}: {
  data: DeskOverview
  filter: Filter
  setFilter: (f: Filter) => void
  onPage: (p: number) => void
  inspect: (id: string) => void
  act: (row: DeskRow) => void
}) {
  return (
    <section className={panel} aria-label="操作记录">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <h3 className={title}>
          操作记录{' '}
          <span className="bi-num ml-2 text-xs font-normal text-muted">{data.matched} 条</span>
        </h3>
        <BiSelect
          size="sm"
          aria-label="筛选操作记录"
          value={filter}
          onChange={(e) => setFilter(e.target.value as Filter)}
        >
          {Object.entries(filters).map(([key, label]) => (
            <option value={key} key={key}>
              {label}
            </option>
          ))}
        </BiSelect>
      </div>
      {!data.items.length ? (
        <p className="my-6 text-center text-sm text-muted">当前筛选没有操作记录</p>
      ) : (
        <div className="overflow-x-auto">
          <table className="w-full whitespace-nowrap text-xs" aria-label="操作明细">
            <thead>
              <tr className={rule}>
                {['提交时间', '类型', '业务结果', '处理状态', '页面交付', '复核与处理', '操作'].map(
                  (t) => (
                    <th key={t} className="py-3 pr-4 font-medium text-muted">
                      {t}
                    </th>
                  ),
                )}
              </tr>
            </thead>
            <tbody>
              {data.items.map((x) => (
                <tr key={x.id} className={rule}>
                  <td className="bi-num py-3 pr-4">{time(x.at)}</td>
                  <td className="pr-4">
                    {labels[x.entry] ?? '其他'}
                    {x.edited ? ' · 编辑' : ''}
                  </td>
                  <td className="pr-4">
                    {labels[x.outcome] ?? '尚未确定'}
                    {x.truncated ? ' · 截断' : ''}
                    {x.negative ? ' · 差评' : ''}
                  </td>
                  <td className="bi-num pr-4">
                    {labels[x.status] ?? '未知'} · {x.elapsedMs} ms{x.late ? ' · 超时' : ''}
                    {x.fallback ? ' · 回退' : ''}
                  </td>
                  <td className="pr-4">{labels[x.delivery] ?? '尚未确认'}</td>
                  <td className="pr-4">
                    {checks[x.review.decision] ?? (x.eligible ? '待复核' : '—')}
                    {x.handling.revision
                      ? ' · ' +
                        (x.handling.decision === 'CLOSED'
                          ? '已处理'
                          : x.handling.mine
                            ? '我在处理'
                            : '已认领')
                      : x.issue
                        ? ' · 待认领'
                        : ''}
                  </td>
                  <td>
                    <div className="flex gap-1">
                      <Button variant="ghost" size="sm" onPress={() => inspect(x.id)}>
                        查看过程
                      </Button>
                      {(x.eligible || x.issue || x.handling.revision > 0) && (
                        <Button variant="ghost" size="sm" onPress={() => act(x)}>
                          处理记录
                        </Button>
                      )}
                    </div>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {data.matched > 12 && (
        <div className="mt-3 flex items-center justify-end gap-2">
          <Button
            size="sm"
            isIconOnly
            variant="secondary"
            aria-label="上一页"
            isDisabled={data.page === 0}
            onPress={() => onPage(data.page - 1)}
          >
            <ChevronLeft className="size-4" />
          </Button>
          <span className="bi-num text-xs">
            {data.page + 1} / {Math.ceil(data.matched / 12)}
          </span>
          <Button
            size="sm"
            isIconOnly
            variant="secondary"
            aria-label="下一页"
            isDisabled={(data.page + 1) * 12 >= data.matched}
            onPress={() => onPage(data.page + 1)}
          >
            <ChevronRight className="size-4" />
          </Button>
        </div>
      )}
    </section>
  )
}

export function OperationOverview({
  hours,
  revision,
  review,
}: {
  hours: number
  revision: number
  review: boolean
}) {
  const [filter, setFilter] = useState<Filter>(review ? 'REVIEW' : 'ALL')
  const [page, onPage] = useState(0)
  const [refresh, update] = useState(0)
  const [result, receive] = useState<{ key: string; data?: DeskOverview; error?: string }>()
  const [selected, inspect] = useState('')
  const [active, act] = useState<DeskRow>()
  const key = [hours, revision, filter, page, refresh].join('-')
  const cacheKey = `overview:${hours}:${filter}:${page}`
  const cached = getDiagnosticsCache<DeskOverview>(cacheKey)
  useEffect(() => {
    const abort = new AbortController()
    const epoch = diagnosticsCacheSession()
    void deskApi.load(hours, filter, page, abort.signal).then(
      (data) => {
        if (!abort.signal.aborted) {
          setDiagnosticsCache(cacheKey, data, epoch)
          receive({ key, data })
        }
      },
      (err) => {
        if (!abort.signal.aborted)
          receive({ key, error: err instanceof ApiError ? err.message : '暂时无法读取运营记录' })
      },
    )
    return () => abort.abort()
  }, [hours, filter, page, key, cacheKey])
  const current = result?.key === key ? result : cached ? { key, data: cached } : undefined
  if (!current) return <p role="status">正在汇总记录…</p>
  if (!current.data)
    return (
      <p role="alert" className="text-danger">
        {current.error}
      </p>
    )
  const data = current.data,
    c = data.current
  return (
    <div className="flex min-w-0 flex-col gap-4">
      {(data.limited ||
        data.invalid > 0 ||
        c.missingProjection > 0 ||
        c.missingTerminal > 0 ||
        c.legacy > 0) && (
        <p className="m-0 rounded-lg bg-surface-secondary p-3 text-xs leading-5" role="status">
          统计范围有限。{data.limited ? '保留期限不足或超过统计上限。' : ''}投影缺失{' '}
          {c.missingProjection}，到期缺终态 {c.missingTerminal}，损坏记录 {data.invalid}
          ，无版本分类的历史记录 {c.legacy}。以下为可核对样本。
        </p>
      )}
      <Highlights data={data} review={review} />
      {review ? <Quality data={data} /> : <Reliability data={data} inspect={inspect} />}
      <DeskList
        data={data}
        filter={filter}
        setFilter={(f) => {
          setFilter(f)
          onPage(0)
        }}
        onPage={onPage}
        inspect={inspect}
        act={act}
      />
      <p className="bi-num m-0 text-xs text-muted">
        {time(data.from)} — {time(data.until)} · {c.total} 次操作 · 当前时段按接收时间统计
      </p>
      {selected && (
        <BiDialog title="处理过程" onClose={() => inspect('')}>
          <RecordView id={selected} />
        </BiDialog>
      )}
      {active && (
        <ResolutionDialog
          item={active}
          onClose={() => act(undefined)}
          onSaved={() => {
            invalidateDiagnosticsCache('overview:')
            act(undefined)
            onPage(0)
            update((v) => v + 1)
          }}
        />
      )}
    </div>
  )
}
