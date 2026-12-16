import { useId, type ReactNode } from 'react'

/** A labelled form control with an optional hint or error, linked by aria-describedby. */
export function Field({
  label,
  error,
  hint,
  children,
}: {
  label: string
  error?: string
  hint?: string
  children: (id: string, describedBy: string | undefined) => ReactNode
}) {
  const id = useId()
  const msg = `${id}-msg`
  return (
    <div className={error ? 'field invalid' : 'field'}>
      <label htmlFor={id}>{label}</label>
      {children(id, error || hint ? msg : undefined)}
      {(error || hint) && (
        <span id={msg} className={error ? 'error' : 'muted'}>
          {error ?? hint}
        </span>
      )}
    </div>
  )
}
