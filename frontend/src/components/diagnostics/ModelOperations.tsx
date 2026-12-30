import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import {
  type AttemptStats,
  type ModelOperationsReport,
  type ModelVersionRow,
  loadModelReport,
  setModelPrice,
  money,
  coverage,
  transportFailures,
} from '../../lib/modelOperations'
import {
  diagnosticsCacheSession,
  getDiagnosticsCache,
  invalidateDiagnosticsCache,
  setDiagnosticsCache,
} from '../../lib/diagnosticsCache'
import { Field } from '../Field'
import { BiDialog } from '../ui'

const purpose: Record<string, string> = {
  QUERY: '问数',
  ANALYSIS: '归因',
  CLASSIFY: '意图识别',
  TABLE: '单表推理',
  MODELING: '建模语义推断',
  EMBEDDING: '向量检索',
  TEST: '连接测试',
}

function Counters({ items }: { items: [string, string | number][] }) {
  return (
    <dl className="m-0 grid grid-cols-2 gap-4 lg:grid-cols-4">
      {items.map(([label, value]) => (
        <div key={label} className="min-w-0">
          <dt className="text-xs text-muted">{label}</dt>
          <dd className="bi-num m-0 mt-1 wrap-anywhere text-base font-semibold">{value}</dd>
        </div>
      ))}
    </dl>
  )
}

function Metrics({ stats }: { stats: AttemptStats }) {
  return (
    <Counters
      items={[
        ['调用次数', stats.calls],
        ['请求失败 / 调用', coverage(transportFailures(stats), stats.calls)],
        ['输出无效 / 调用', coverage(stats.invalid, stats.calls)],
        ['已回退 / 调用', coverage(stats.fallbacks, stats.calls)],
        ['已报用量 / 调用', coverage(stats.reported, stats.calls)],
        ['可估价 / 调用', coverage(stats.priced, stats.calls)],
        [stats.priced < stats.calls ? '已覆盖部分估价' : '费用估计', money(stats.cost)],
        ['每次有效交付估价', money(stats.perDelivery)],
      ]}
    />
  )
}

function VersionDetails({ row, onClose }: { row: ModelVersionRow; onClose: () => void }) {
  const s = row.stats
  return (
    <BiDialog
      title="调用明细"
      subtitle={row.name + ' · ' + row.versionKey.slice(0, 8)}
      onClose={onClose}
    >
      <div className="flex flex-col gap-5 text-sm">
        <Metrics stats={s} />
        <div className="border-t border-separator pt-4">
          <Counters
            items={[
              ['超时', s.timeouts],
              ['限流', s.limited],
              ['其他请求失败', s.failures],
              ['条件校验未通过', s.rejected],
              ['修正重试', s.retries],
              ['备用调用', s.backups],
              ['已报 Token', s.reported ? s.tokens : '未知'],
              ['有效交付 / 关联操作', coverage(s.delivered, s.operations)],
            ]}
          />
        </div>
        <div className="border-t border-separator pt-4">
          <h4 className="m-0 mb-2 text-sm font-semibold">调用用途</h4>
          {s.calls ? (
            <div className="bi-num flex flex-wrap gap-x-5 gap-y-1">
              {Object.entries(s.purposes).map(([key, count]) => (
                <span key={key}>
                  {purpose[key] ?? '其他'} · {count} 次
                </span>
              ))}
            </div>
          ) : (
            <p className="m-0 text-muted">没有调用记录。</p>
          )}
        </div>
        {row.price && (
          <p className="bi-num m-0 text-xs leading-relaxed text-muted">
            当前单价每百万 Token 输入 {money(row.price.inputRate)}，输出{' '}
            {money(row.price.outputRate)}。生效于 {new Date(row.price.startsAt).toLocaleString()}。
          </p>
        )}
        <p className="m-0 text-xs leading-relaxed text-muted">
          请求失败包括超时、限流和其他调用异常。输出无效包括响应格式异常或无法编译的查询。条件校验未通过、回退与请求失败可能指向同一轮。有效交付按有数据或报告且已确认显示的操作去重，不能据此判断答案正确。
        </p>
      </div>
    </BiDialog>
  )
}

function PriceForm({
  row,
  onClose,
  onSaved,
}: {
  row: ModelVersionRow
  onClose: () => void
  onSaved: () => void
}) {
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState('')
  const vector = row.origin === 'VECTOR' || row.origin === 'VECTOR_DEFAULT'
  return (
    <BiDialog
      title="设置单价"
      subtitle={row.name + ' · ' + row.versionKey.slice(0, 8)}
      busy={busy}
      onClose={onClose}
      action={{ label: '保存单价', form: 'bi-operation-price', error }}
    >
      <form
        id="bi-operation-price"
        className="text-sm"
        onSubmit={(event) => {
          event.preventDefault()
          if (busy) return
          const data = new FormData(event.currentTarget)
          setError('')
          setBusy(true)
          void setModelPrice(
            row,
            Number(data.get('input')),
            vector ? 0 : Number(data.get('output')),
          ).then(onSaved, (e: unknown) => {
            setError(e instanceof Error ? e.message : '保存失败，请刷新后重试')
            setBusy(false)
          })
        }}
      >
        <fieldset disabled={busy}>
          <legend className="mb-3 font-semibold">人民币元 / 百万 Token</legend>
          <div className="bi-form-grid-2">
            <Field label="输入单价">
              {(id) => (
                <input
                  id={id}
                  type="number"
                  className="bi-num"
                  name="input"
                  min="0"
                  max="9999999999.999999"
                  step="0.000001"
                  required
                  defaultValue={row.price?.inputRate}
                />
              )}
            </Field>
            {!vector && (
              <Field label="输出单价">
                {(id) => (
                  <input
                    id={id}
                    type="number"
                    className="bi-num"
                    name="output"
                    min="0"
                    max="9999999999.999999"
                    step="0.000001"
                    required
                    defaultValue={row.price?.outputRate}
                  />
                )}
              </Field>
            )}
          </div>
        </fieldset>
        <p className="mb-0 mt-3 text-xs leading-relaxed text-muted">
          请核对供应商价目。仅适用于当前配置版本保存后发起的新调用，既往记录保留原估价。
          {vector && '向量模型只按输入计价。'}
        </p>
      </form>
    </BiDialog>
  )
}

function Report({ data, onReload }: { data: ModelOperationsReport; onReload: () => void }) {
  const [selected, select] = useState<{ row: ModelVersionRow; price: boolean }>()
  return (
    <div className="flex min-w-0 flex-col gap-4">
      <section
        aria-label="模型运行与成本"
        className="min-w-0 rounded-xl border border-separator bg-surface p-4"
      >
        <h3 className="m-0 mb-3 text-sm font-semibold">模型运行与成本</h3>
        <Metrics stats={data.summary} />
        <p className="bi-num mb-0 mt-3 text-xs leading-relaxed text-muted">
          {new Date(data.from).toLocaleString()} 至 {new Date(data.until).toLocaleString()}
          ，不含连接测试。已报 {data.summary.reported ? data.summary.tokens + ' Token' : '用量未知'}
          。有效交付 / 关联操作 {coverage(data.summary.delivered, data.summary.operations)}
          。仅当所有关联调用都有分项用量与适用单价时，按其总估价除以有效交付数。缺少展示回执不等于交付失败。
        </p>
      </section>
      <section className="min-w-0 rounded-xl border border-separator bg-surface p-4">
        <h3 className="m-0 mb-2 text-sm font-semibold">模型版本对照</h3>
        <p className="m-0 mb-3 text-xs leading-relaxed text-muted">
          版本号标识模型配置。耗时为完整调用平均值。估价只统计已覆盖调用，不能替代供应商账单。调用数较少时请结合样本数判断。
        </p>
        {data.versions.length === 0 ? (
          <p className="m-0 text-sm text-muted">暂无模型配置或调用记录。</p>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full text-left text-sm whitespace-nowrap" aria-label="模型版本对照">
              <thead className="text-xs text-muted">
                <tr>
                  {[
                    '模型 / 版本',
                    '调用',
                    '平均耗时',
                    '失败',
                    '输出无效',
                    '重试',
                    '回退',
                    '可估价 / 调用',
                    '估价',
                    '操作',
                  ].map((label) => (
                    <th key={label} className="px-2 py-2 font-medium">
                      {label}
                    </th>
                  ))}
                </tr>
              </thead>
              <tbody>
                {data.versions.map((row) => {
                  const s = row.stats
                  return (
                    <tr key={row.versionKey} className="border-t border-separator">
                      <th
                        scope="row"
                        className="max-w-60 px-2 py-3 font-medium wrap-anywhere whitespace-normal"
                      >
                        {row.name}
                        <code className="bi-num mt-0.5 block text-xs text-muted">
                          {row.versionKey.slice(0, 8)}
                        </code>
                      </th>
                      {[
                        s.calls,
                        s.averageMs == null ? '—' : s.averageMs + ' ms',
                        transportFailures(s),
                        s.invalid,
                        s.retries,
                        s.fallbacks,
                        coverage(s.priced, s.calls),
                        money(s.cost),
                      ].map((value, index) => (
                        <td className="bi-num px-2 py-2" key={index}>
                          {value}
                        </td>
                      ))}
                      <td className="px-2 py-2">
                        <Button
                          size="sm"
                          variant="ghost"
                          onPress={() => select({ row, price: false })}
                        >
                          查看明细
                        </Button>
                        {row.current && (
                          <Button
                            size="sm"
                            variant="ghost"
                            onPress={() => select({ row, price: true })}
                          >
                            {row.price ? '修改单价' : '设置单价'}
                          </Button>
                        )}
                      </td>
                    </tr>
                  )
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>
      {selected &&
        (selected.price ? (
          <PriceForm row={selected.row} onClose={() => select(undefined)} onSaved={onReload} />
        ) : (
          <VersionDetails row={selected.row} onClose={() => select(undefined)} />
        ))}
    </div>
  )
}

function Load({ hours, onReload }: { hours: number; onReload: () => void }) {
  const cacheKey = `models:${hours}`
  const [data, setData] = useState<ModelOperationsReport | undefined>(() =>
    getDiagnosticsCache<ModelOperationsReport>(cacheKey),
  )
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    const ctrl = new AbortController()
    const epoch = diagnosticsCacheSession()
    void loadModelReport(hours, ctrl.signal).then(
      (report) => {
        if (!ctrl.signal.aborted) {
          setDiagnosticsCache(cacheKey, report, epoch)
          setData(report)
        }
      },
      () => {
        if (!ctrl.signal.aborted) setFailed(true)
      },
    )
    return () => ctrl.abort()
  }, [hours, cacheKey])
  if (failed)
    return (
      <div role="alert" className="text-sm text-danger">
        模型运行数据暂时无法加载，请刷新重试。
      </div>
    )
  return data ? (
    <Report data={data} onReload={onReload} />
  ) : (
    <div role="status" className="text-sm text-muted">
      正在加载模型运行数据…
    </div>
  )
}

export function ModelOperations({ hours, revision }: { hours: number; revision: number }) {
  const [saved, setSaved] = useState(0)
  return (
    <Load
      key={[hours, revision, saved].join('-')}
      hours={hours}
      onReload={() => {
        invalidateDiagnosticsCache('models:')
        setSaved((n) => n + 1)
      }}
    />
  )
}
