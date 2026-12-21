import { useState } from 'react'
import { Button } from '@heroui/react'
import { api } from '../../lib/api'
import type { AnalysisLayout, FieldPanel, PanelMetric } from '../../lib/analysis'
import { plotSeries, methodLabels, type SeriesResult } from '../../lib/intelligence'
import { formatCell } from '../../lib/format'
import { Field } from '../Field'
import { BiSelect } from '../ui'

export function SeriesPanel({ layout, fields }: { layout: AnalysisLayout; fields: FieldPanel }) {
  const [available, setAvailable] = useState<boolean | null>(null)
  const [metric, setMetric] = useState(layout.metrics[0] ?? '')
  const [grain, setGrain] = useState('week')
  const [history, setHistory] = useState(8)
  const [horizon, setHorizon] = useState(3)
  const [busy, setBusy] = useState(false)
  const [data, setData] = useState<SeriesResult | null>(null)
  const [error, setError] = useState('')
  const info = fields.metrics.find((x) => x.key === metric)
  async function run() {
    setBusy(true)
    setError('')
    setData(null)
    try {
      setData(
        await api.intelligence.series({ metric, grain, history, horizon, filters: layout.filters }),
      )
    } catch (e) {
      setError((e as Error).message)
    } finally {
      setBusy(false)
    }
  }
  return (
    <details
      className="min-w-0 rounded-xl border border-border bg-surface p-4 text-sm"
      onToggle={(e) => {
        if (e.currentTarget.open)
          api.intelligence.enabled().then(
            (x) => setAvailable(x.enabled),
            () => setAvailable(false),
          )
      }}
    >
      <summary className="cursor-pointer font-semibold">时序预测与异常检测</summary>
      <p className="my-3 text-xs leading-relaxed text-muted">
        按下方周期独立取数，沿用当前维度筛选和数据权限。每期汇总为一个值，忽略行列拆分、指标值条件和排行。
      </p>
      {available === false && (
        <p role="status" className="rounded-lg bg-surface-secondary p-3">
          Python 分析沙箱尚未启用，请联系管理员配置计算容器。
        </p>
      )}
      {available && (
        <form
          onSubmit={(e) => {
            e.preventDefault()
            void run()
          }}
          onChange={() => {
            setData(null)
            setError('')
          }}
        >
          <fieldset
            disabled={busy}
            className="grid min-w-0 grid-cols-2 items-start gap-3 xl:grid-cols-4"
          >
            <legend className="sr-only">预测设置</legend>
            <Field label="预测指标">
              {(id) => (
                <BiSelect id={id} value={metric} onChange={(e) => setMetric(e.target.value)}>
                  {layout.metrics.map((k) => (
                    <option key={k} value={k}>
                      {fields.metrics.find((m) => m.key === k)?.name ?? k}
                    </option>
                  ))}
                </BiSelect>
              )}
            </Field>
            <Field label="预测粒度">
              {(id) => (
                <BiSelect
                  id={id}
                  value={grain}
                  onChange={(e) => {
                    setGrain(e.target.value)
                    setHistory(e.target.value === 'day' ? 28 : 8)
                  }}
                >
                  <option value="day">按日</option>
                  <option value="week">按周</option>
                  <option value="month">按月</option>
                </BiSelect>
              )}
            </Field>
            <Field label="历史期数">
              {(id) => (
                <input
                  className="bi-input"
                  id={id}
                  required
                  type="number"
                  min={8}
                  max={180}
                  value={history || ''}
                  onChange={(e) => setHistory(Number(e.target.value))}
                />
              )}
            </Field>
            <Field label="预测期数">
              {(id) => (
                <input
                  className="bi-input"
                  id={id}
                  required
                  type="number"
                  min={1}
                  max={12}
                  value={horizon || ''}
                  onChange={(e) => setHorizon(Number(e.target.value))}
                />
              )}
            </Field>
          </fieldset>
          <div className="bi-inline-row mt-3 flex-wrap">
            <Button type="submit" size="sm" isDisabled={busy || !info}>
              {busy ? '计算中…' : '开始预测'}
            </Button>
            <span className="text-xs text-muted">需要连续 8–180 期，最多预测 12 期。</span>
          </div>
        </form>
      )}
      {error && (
        <p role="alert" className="mt-3 text-danger">
          {error}
        </p>
      )}
      {data && info && <SeriesView data={data} info={info} />}
    </details>
  )
}

function SeriesView({ data, info }: { data: SeriesResult; info: PanelMetric }) {
  const a = data.analysis
  const graph = plotSeries(data)
  const fmt = (n: number) =>
    formatCell(n, {
      name: info.key,
      label: info.name,
      role: 'metric',
      format: info.format,
      unit: info.unit,
    })
  const end = graph.x(data.values.length - 1)
  const [cursor, setCursor] = useState(data.values.length)
  const values = [...data.values, ...a.forecast.map((f) => f.value)]
  const dates = [...data.dates, ...data.future]
  const picked = values[cursor] ?? 0
  return (
    <section
      aria-label="预测结果"
      className="mt-5 flex min-w-0 flex-col gap-4 border-t border-separator pt-4"
    >
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <p className="text-xs text-muted">
            下一期 · {data.future[0]} · {info.name}
          </p>
          <strong className="bi-num text-2xl font-semibold">
            {fmt(a.forecast[0]?.value ?? 0)}
          </strong>
        </div>
        <div className="text-xs text-muted">
          {methodLabels[a.method]} · 最近 {a.holdout} 期回测平均绝对误差{' '}
          <span className="bi-num">{fmt(a.mae)}</span>
        </div>
      </div>
      <div className="rounded-lg bg-surface-secondary p-3">
        <div className="flex flex-wrap items-center justify-between gap-2 text-xs">
          <span>实线为历史值，虚线为预测值，红点标记异常，阴影为误差参考范围</span>
          <strong className="bi-num">
            {dates[cursor]} · {cursor < data.values.length ? '实际' : '预测'} {fmt(picked)}
          </strong>
        </div>
        <svg
          viewBox="0 0 600 180"
          className="w-full"
          role="img"
          aria-label={info.name + '历史和预测曲线'}
          onPointerMove={(e) => {
            const box = e.currentTarget.getBoundingClientRect()
            setCursor(
              Math.max(
                0,
                Math.min(
                  dates.length - 1,
                  Math.round(
                    ((((e.clientX - box.left) * 600) / box.width - 16) / 568) * (dates.length - 1),
                  ),
                ),
              ),
            )
          }}
        >
          {[16, 53, 90, 127, 164].map((y) => (
            <line key={y} x1="16" x2="584" y1={y} y2={y} stroke="var(--border)" />
          ))}
          <line x1={end} x2={end} y1="8" y2="172" stroke="var(--muted)" strokeDasharray="2 4" />
          <polygon points={graph.band} fill="var(--bi-teal)" opacity="0.12" />
          <polyline points={graph.history} fill="none" stroke="currentColor" strokeWidth="2" />
          <polyline
            points={graph.projected}
            fill="none"
            stroke="var(--bi-teal)"
            strokeWidth="2"
            strokeDasharray="5 3"
          />
          {a.anomalies.map((x) => (
            <circle
              key={x.index}
              cx={graph.x(x.index)}
              cy={graph.y(x.actual)}
              r="4"
              fill="var(--danger)"
            />
          ))}
          <circle
            cx={graph.x(cursor)}
            cy={graph.y(picked)}
            r="4"
            stroke="var(--surface)"
            fill="var(--bi-teal)"
          />
        </svg>
        <input
          type="range"
          min={0}
          max={values.length - 1}
          aria-label="查看预测时间点"
          aria-valuetext={dates[cursor] + ' ' + fmt(picked)}
          value={cursor}
          className="w-full accent-[var(--bi-teal)]"
          onChange={(e) => setCursor(Number(e.target.value))}
        />
        <div className="bi-num flex justify-between text-xs text-muted">
          <span>{dates[0]}</span>
          <span>{dates.at(-1)}</span>
        </div>
      </div>
      <div className="bi-table-wrap">
        <table className="bi-table" aria-label="预测明细">
          <thead>
            <tr>
              <th>日期</th>
              <th>预测值</th>
              <th>参考下界</th>
              <th>参考上界</th>
            </tr>
          </thead>
          <tbody>
            {a.forecast.map((f, i) => (
              <tr key={i} className="bi-num">
                <td>{data.future[i]}</td>
                <td>{fmt(f.value)}</td>
                <td>{fmt(f.low)}</td>
                <td>{fmt(f.high)}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="grid gap-4 md:grid-cols-2">
        <div>
          <h4 className="font-semibold">异常检测 · {a.anomalies.length} 期</h4>
          {a.anomalies.length === 0 && <p>未发现超出阈值的历史点。</p>}
          {a.anomalies.map((x) => (
            <p key={x.index} className="bi-num">
              {data.dates[x.index]} · {fmt(x.actual)} · 基准 {fmt(x.baseline)}
            </p>
          ))}
          <p className="text-xs text-muted">
            采用历史中位数和中位绝对偏差识别异常。有重复周期时优先比较同周期误差。
          </p>
        </div>
        <div>
          <h4 className="font-semibold">前后两段均值检验</h4>
          <p className="bi-num">
            {fmt(a.test.before)} → {fmt(a.test.after)} · p = {a.test.pValue.toFixed(4)}
          </p>
          <p className="text-xs text-muted">
            双侧置换检验，共 {a.test.trials} 次。时序自相关和季节性会影响检验结果，仅供探索。
          </p>
        </div>
      </div>
      <p className="text-xs text-muted">
        按滚动回测误差选择模型。参考范围来自历史误差，不能保证覆盖未来值。预测不会写入实际业绩。
      </p>
    </section>
  )
}
