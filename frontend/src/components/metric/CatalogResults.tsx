import {
  ArrowDownAZ,
  ArrowUpAZ,
  ChevronsUpDown,
  ChevronRight,
  Box,
  FunctionSquare,
  Hash,
  Percent,
  Coins,
} from 'lucide-react'
import { TYPE_LABEL, catalogStatus, versionOf, type MetricEntry } from '../../lib/metrics'
import { PagedCatalog, type CatalogNavigation } from '../ui/PagedCatalog'
import { MetricPreview } from './MetricPreview'

interface ResultsProps extends CatalogNavigation {
  rows: MetricEntry[]
  reasons: Map<string, string>
  sort: number
  onSort: () => void
  ranked: boolean
}
export function CatalogResults({ reasons, sort, onSort, ranked, ...navigation }: ResultsProps) {
  const { split, onOpen } = navigation
  const Sort = sort === 0 ? ChevronsUpDown : sort === 1 ? ArrowDownAZ : ArrowUpAZ
  return (
    <PagedCatalog
      {...navigation}
      label="指标"
      describe={(m) => split || !!reasons.get(m.key)}
      preview={(active) => (
        <MetricPreview
          key={active.key}
          entry={active}
          reason={reasons.get(active.key)}
          onOpen={() => onOpen(active.key)}
        />
      )}
      headers={
        <>
          <th
            scope="col"
            aria-sort={
              ranked ? 'none' : sort === 1 ? 'ascending' : sort === -1 ? 'descending' : 'none'
            }
          >
            {ranked ? (
              '指标名称'
            ) : (
              <button type="button" className="bi-sort-button" onClick={onSort}>
                指标名称 <Sort size={14} aria-hidden="true" />
              </button>
            )}
          </th>
          <th scope="col" className="bi-metric-key">
            标识
          </th>
          <th scope="col" className="bi-metric-summary">
            口径摘要
          </th>
          <th scope="col" className="bi-metric-domain">
            业务域
          </th>
          <th scope="col" className="bi-metric-kind">
            类型
          </th>
          <th scope="col" className="bi-metric-unit">
            单位
          </th>
          <th scope="col" className="bi-metric-version">
            当前口径
          </th>
        </>
      }
      cells={(m, button, descriptionId) => {
        const Sign =
          m.format === 'percent' || m.unit === '%'
            ? Percent
            : m.format === 'currency' || ['元', 'CNY'].includes(m.unit)
              ? Coins
              : Hash
        const Kind = m.type === 'atomic' ? Box : FunctionSquare
        const reason = reasons.get(m.key)
        const summary = m.definition || m.description
        const status = catalogStatus(m)

        return (
          <>
            <td>
              <div className="bi-entry-content">
                {split && (
                  <span className="bi-metric-sign">
                    <Sign size={16} aria-hidden="true" />
                  </span>
                )}
                <span className="min-w-0 flex-1">
                  <span className="flex items-center gap-1.5">
                    {button}
                    {m.offline && <span className="bi-metric-status">已下线</span>}
                    {status && <span className="bi-metric-status">{status}</span>}
                  </span>
                  {(split || reason) && (
                    <span
                      id={descriptionId}
                      className={
                        reason
                          ? 'block truncate text-xs text-[var(--bi-teal)]'
                          : 'mono block truncate text-xs text-muted'
                      }
                    >
                      {reason || m.key}
                    </span>
                  )}
                </span>
                {split && (
                  <ChevronRight className="shrink-0 text-muted" size={15} aria-hidden="true" />
                )}
              </div>
            </td>
            {!split && (
              <>
                <td className="bi-metric-key mono" title={m.key}>
                  {m.key}
                </td>
                <td className="bi-metric-summary definition-cell" title={summary}>
                  {summary || '—'}
                </td>
                <td className="bi-metric-domain" title={m.domainName}>
                  {m.domainName}
                </td>
                <td className="bi-metric-kind">
                  <Kind
                    size={14}
                    className="mr-1 inline text-[var(--bi-teal)]"
                    aria-hidden="true"
                  />
                  {TYPE_LABEL[m.type]}
                </td>
                <td className="bi-metric-unit" title={m.unit}>
                  {m.unit || '—'}
                </td>
                <td className="bi-metric-version mono">{versionOf(m.currentCaliber)}</td>
              </>
            )}
          </>
        )
      }}
    />
  )
}
