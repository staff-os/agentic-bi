import { freshnessLine, repeatedJoins, type DataFreshness } from '../lib/freshness'

/**
 * {@code · 数据截至 12-14}, after the caliber line; nothing when the dates are unknown. Also says
 * when a joined table repeats rows.
 */
export function FreshnessNote({ list }: { list: DataFreshness[] | undefined }) {
  const line = freshnessLine(list)
  const repeated = repeatedJoins(list)
  return (
    <>
      {line && (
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
      )}
      {repeated.length > 0 && (
        <span
          className="font-medium text-warning-soft-foreground"
          title={`${repeated.join('、')}的关联表存在重复记录`}
        >
          {' · 合计可能偏大'}
        </span>
      )}
    </>
  )
}

/** Warnings under a result whose data is late, or whose joined tables repeat rows. */
export function LateWarning({ list }: { list: DataFreshness[] | undefined }) {
  const line = freshnessLine(list)
  const repeated = repeatedJoins(list)
  return (
    <>
      {line?.late && (
        <p className="warning m-0" role="note">
          数据未按时更新：{line.detail.replaceAll('\n', '；')}。结果可能不包含最新数据。
        </p>
      )}
      {repeated.length > 0 && (
        <p className="warning m-0" role="note">
          {repeated.join('、')}的关联表存在重复记录，合计可能偏大。请联系数据管理员处理。
        </p>
      )}
    </>
  )
}
