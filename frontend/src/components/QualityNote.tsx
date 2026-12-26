import { needsAttention, qualityText, type QueryQuality } from '../lib/quality'

/** 质量与时效分开呈现，历史回答缺少检查依据时不回填。 */
export function QualityNote({
  value,
  compact = false,
}: {
  value?: QueryQuality | null
  compact?: boolean
}) {
  if (!value || (compact && !needsAttention(value))) return null
  return (
    <p
      role="note"
      aria-label="数据质量说明"
      className={
        'm-0 text-xs leading-relaxed wrap-anywhere ' +
        (needsAttention(value) ? 'border-l-2 border-separator pl-2 text-foreground' : 'text-muted')
      }
    >
      {qualityText(value)}
    </p>
  )
}
