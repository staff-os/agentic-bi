import { freshnessLine, type DataFreshness } from '../lib/freshness'

/** {@code · 数据截至 12-14}, after the caliber line; nothing when the dates are unknown. */
export function FreshnessNote({ list }: { list: DataFreshness[] | undefined }) {
  const line = freshnessLine(list)
  if (!line) return null
  return (
    <span
      className={
        line.late
          ? 'freshness late bi-num font-medium text-warning-soft-foreground'
          : 'freshness bi-num text-muted'
      }
      title={line.detail}
    >
      {' · '}
      {line.text}
      {line.late && '（延迟）'}
    </span>
  )
}

/** A warning under a result whose data is late. */
export function LateWarning({ list }: { list: DataFreshness[] | undefined }) {
  const line = freshnessLine(list)
  if (!line?.late) return null
  return (
    <p className="warning m-0" role="note">
      数据未按时更新：{line.detail.replaceAll('\n', '；')}。结果可能不包含最新数据。
    </p>
  )
}
