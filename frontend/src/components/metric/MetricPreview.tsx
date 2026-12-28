import { Button } from '@heroui/react'
import { ArrowUpRight, Database, FunctionSquare, Info } from 'lucide-react'
import { useEffect, useState } from 'react'
import { api } from '../../lib/api'
import {
  ADDITIVITY_LABEL,
  AGG_LABEL,
  OP_LABEL,
  TYPE_LABEL,
  VERSION_LABEL,
  versionOf,
  type Aggregation,
  type MetricDetail,
  type MetricEntry,
} from '../../lib/metrics'

/** Mounted with the metric key. Never show an earlier selection while the next one loads. */
export function MetricPreview({
  entry,
  onOpen,
  reason,
}: {
  entry: MetricEntry
  onOpen: () => void
  reason?: string
}) {
  const [detail, setDetail] = useState<MetricDetail | null>(null)
  const [error, setError] = useState('')
  const [versions, setVersions] = useState(false)
  const [attempt, setAttempt] = useState(0)
  useEffect(() => {
    let live = true
    api.metrics.get(entry.key).then(
      (result) => {
        if (live) setDetail(result)
      },
      (e: Error) => {
        if (live) setError(e.message)
      },
    )
    return () => {
      live = false
    }
  }, [entry.key, attempt])

  return (
    <section aria-label="指标预览" className="bi-metric-preview">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="min-w-0 flex-1">
          <h3 className="flex flex-wrap items-center gap-2 text-xl font-semibold">
            {entry.name}
            {entry.offline && <span className="bi-metric-status">已下线</span>}
            {detail?.current && (
              <span className="bi-metric-status">
                当前口径 {versionOf(detail.current.caliberId)}
              </span>
            )}
          </h3>
          <p className="mt-1 text-[13px] text-muted">
            <span className="mono">{entry.key}</span> · {entry.domainName} ·{' '}
            {TYPE_LABEL[entry.type]}指标{entry.unit && ' · ' + entry.unit}
          </p>
        </div>
        <Button size="sm" variant="secondary" onPress={onOpen}>
          完整详情
          <ArrowUpRight aria-hidden="true" size={15} />
        </Button>
      </div>
      {reason && <p className="mt-2 text-xs text-[var(--bi-teal)]">{reason}</p>}
      {error ? (
        <div className="mt-4">
          <p role="alert">{error}</p>
          <Button
            size="sm"
            variant="secondary"
            onPress={() => {
              setError('')
              setAttempt((a) => a + 1)
            }}
          >
            重试
          </Button>
        </div>
      ) : !detail ? (
        <p role="status" className="my-4 text-muted">
          加载中…
        </p>
      ) : (
        <>
          <div role="group" aria-label="预览内容" className="bi-metric-tabs">
            <button type="button" aria-pressed={!versions} onClick={() => setVersions(false)}>
              口径详情
            </button>
            <button type="button" aria-pressed={versions} onClick={() => setVersions(true)}>
              版本记录 {detail.versions.length}
            </button>
          </div>
          {versions ? (
            <ol className="space-y-5">
              {detail.versions
                .slice()
                .reverse()
                .map((v) => (
                  <li
                    key={v.caliberId}
                    className="border-l-2 border-border pl-4 aria-current:border-[var(--bi-teal)]"
                    aria-current={v.status === 'current' ? true : undefined}
                  >
                    <strong className="mr-2 mono">v{v.version}</strong>
                    {VERSION_LABEL[v.status]}
                    <p className="mt-1 text-xs text-muted">{v.applies}</p>
                    <p className="mt-2">{v.text}</p>
                    {v.reason && <p className="mt-1 text-muted">{v.reason}</p>}
                  </li>
                ))}
            </ol>
          ) : (
            <PreviewDefinition detail={detail} />
          )}
          {detail.editor && (
            <p className="mt-5 flex gap-2 text-xs leading-relaxed text-muted">
              <Info size={14} aria-hidden="true" className="mt-0.5 shrink-0" />
              在完整详情中修改口径，须由另一位数据管理员或平台管理员评审后生效。
            </p>
          )}
        </>
      )}
    </section>
  )
}

function PreviewDefinition({ detail }: { detail: MetricDetail }) {
  const { current, lineage, editor } = detail
  if (!current) return <p>尚无生效口径。请在版本记录中查看待审内容。</p>
  const d = current.definition
  const field = (key: string) => editor?.fields.find((f) => f.key === key)?.name || key
  const agg = (a: Aggregation) => field(a.field) + ' ' + AGG_LABEL[a.fn]
  const calculation =
    d.expression ||
    (d.aggregation
      ? agg(d.aggregation)
      : d.numerator && d.denominator
        ? agg(d.numerator) + ' ÷ ' + agg(d.denominator)
        : '')
  return (
    <>
      <h4 className="text-sm font-semibold">计算方式</h4>
      <div className="my-3 rounded-xl bg-[var(--bi-teal-soft)] p-4">
        {calculation && (
          <div className="mb-2 flex items-center gap-2 text-base font-semibold text-[var(--bi-teal)]">
            <FunctionSquare size={17} aria-hidden="true" className="shrink-0" />
            {calculation}
          </div>
        )}
        <p className="definition-text leading-relaxed">{current.text}</p>
      </div>
      {detail.description && <p className="mb-3 text-muted">{detail.description}</p>}
      <dl className="bi-metric-props">
        {d.expression ? (
          <div>
            <dt>计算自</dt>
            <dd>{lineage.inputs.map((m) => m.name).join('、') || '—'}</dd>
          </div>
        ) : (
          <>
            <div>
              <dt>数据来源</dt>
              <dd>
                <Database
                  size={14}
                  className="mr-1 inline text-[var(--bi-teal)]"
                  aria-hidden="true"
                />{' '}
                {lineage.datasetName || '—'}
              </dd>
            </div>
            <div>
              <dt>过滤条件</dt>
              <dd>
                {d.filters.length === 0
                  ? '无额外筛选条件'
                  : d.filters.map((f, i) => (
                      <p key={i}>
                        {field(f.field)} {f.op === 'between' ? '介于' : (OP_LABEL[f.op] ?? f.op)}{' '}
                        {f.values.join('、')}
                      </p>
                    ))}
              </dd>
            </div>
            <div>
              <dt>时间字段</dt>
              <dd>{field(d.timeField) || '—'}</dd>
            </div>
          </>
        )}
        <div>
          <dt>汇总规则</dt>
          <dd>
            {d.expression
              ? '按各指标的合计重新计算'
              : d.additivity === 'NON_ADDITIVE'
                ? '不可加，合计按口径重新计算'
                : ADDITIVITY_LABEL[d.additivity]}
          </dd>
        </div>
        <div>
          <dt>适用日期</dt>
          <dd>{current.applies}</dd>
        </div>
        {detail.synonyms.length > 0 && (
          <div>
            <dt>同义词</dt>
            <dd className="flex flex-wrap gap-1.5">
              {detail.synonyms.map((s) => (
                <span className="bi-metric-status" key={s}>
                  {s}
                </span>
              ))}
            </dd>
          </div>
        )}
        {detail.owner && (
          <div>
            <dt>负责人</dt>
            <dd>{detail.owner}</dd>
          </div>
        )}
      </dl>
    </>
  )
}
