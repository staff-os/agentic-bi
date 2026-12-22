import { hintsOf, warningsOf, type UsageNote } from '../lib/usage'

/** What readers must know before using the figures; goes above them. */
export function UsageWarnings({ notes }: { notes: UsageNote[] | undefined }) {
  return warningsOf(notes).map((t) => (
    <p key={t} className="warning m-0" role="note">
      {t}
    </p>
  ))
}

/** How the figures are meant; goes below them. */
export function UsageHints({ notes }: { notes: UsageNote[] | undefined }) {
  return hintsOf(notes).map((t) => (
    <p key={t} className="m-0 text-xs text-muted" role="note">
      说明：{t}
    </p>
  ))
}
