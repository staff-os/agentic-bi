import { Button } from '@heroui/react'
import { useEffect, useState } from 'react'
import type { BusinessCard, BusinessControls } from '../../lib/business'
import type { SessionEvent } from '../../lib/types'
import { Field } from '../Field'

export function BusinessPreview({
  title,
  descriptions,
}: Pick<BusinessCard, 'title' | 'descriptions'>) {
  return (
    <div className="flex min-w-0 flex-col gap-2 wrap-anywhere">
      <h3 className="m-0 text-sm font-semibold">{title}</h3>
      {descriptions.length > 0 && (
        <ul className="bi-num m-0 list-disc space-y-1 pl-5 text-sm text-muted">
          {descriptions.map((line, i) => (
            <li key={i}>{line}</li>
          ))}
        </ul>
      )}
    </div>
  )
}

/** 过期后只允许编辑原句，重新提问时由服务端再次核对范围和权限。 */
export function BusinessChoiceCard({
  event,
  controls,
  onRevise,
}: {
  event: SessionEvent
  controls?: BusinessControls
  onRevise?: (text: string) => void
}) {
  const card = event.payload as Partial<BusinessCard>
  const preview = event.type === 'business_preview'
  const original = card.originSeq && controls?.original(card.originSeq)
  const [asOf, setAsOf] = useState('')
  const deadline = Date.parse(card.expiresAt ?? '')
  const [expired, setExpired] = useState(() => !Number.isFinite(deadline) || deadline <= Date.now())
  const current = controls?.activeSeq === event.seq && card.actionable === true
  useEffect(() => {
    if (!current || expired) return
    const timeout = window.setTimeout(() => setExpired(true), Math.max(0, deadline - Date.now()))
    return () => window.clearTimeout(timeout)
  }, [current, expired, deadline])

  if (!card.title)
    return (
      <p className="m-0 text-sm text-muted">
        {String(event.payload.text ?? '条件已失效，请重新提问。')}
      </p>
    )
  const disabled = controls?.blocked
  const timed = card.precision === 'TIMESTAMP'
  return (
    <section
      className="card flex min-w-0 flex-col gap-3 rounded-xl border border-separator bg-surface p-4 text-sm"
      aria-label={preview ? '核对查询条件' : '补充查询条件'}
    >
      <BusinessPreview title={card.title} descriptions={card.descriptions ?? []} />
      {current && controls && !expired ? (
        <>
          {card.options?.map((o) => (
            <Button
              type="button"
              key={o.id}
              variant="outline"
              size="sm"
              className="h-auto min-h-9 max-w-full justify-start py-2 text-left wrap-anywhere whitespace-normal"
              isDisabled={disabled}
              onPress={() => controls.submit(event.seq, { action: 'select', option: o.id })}
            >
              {o.label}
            </Button>
          ))}
          {(timed || card.precision === 'DATE') && (
            <Field
              label={timed ? '观察时间' : '观察日期'}
              hint="只改变归属依据，统计区间保持不变。"
            >
              {(id, h) => (
                <div className="bi-field-action-row">
                  <input
                    type={timed ? 'datetime-local' : 'date'}
                    step={timed ? 1 : undefined}
                    id={id}
                    aria-describedby={h}
                    value={asOf}
                    disabled={disabled}
                    onChange={(e) => setAsOf(e.currentTarget.value)}
                  />
                  <Button
                    type="button"
                    variant="secondary"
                    size="sm"
                    isDisabled={disabled || !asOf}
                    onPress={() => controls.submit(event.seq, { action: 'setAsOf', asOf })}
                  >
                    核对日期
                  </Button>
                </div>
              )}
            </Field>
          )}
          <p className="m-0 text-xs text-muted">
            {preview
              ? '请在五分钟内核对以上条件。确认后才会取数。'
              : card.precision === 'PERIOD'
                ? '请在下方输入框补充统计时间。'
                : '也可以在下方输入框直接补充条件。'}
          </p>
          <div className="flex flex-wrap items-center gap-2">
            {preview && (
              <>
                <Button
                  type="button"
                  size="sm"
                  isDisabled={disabled}
                  onPress={() => controls.submit(event.seq, { action: 'confirm' })}
                >
                  确认取数
                </Button>
                <Button
                  type="button"
                  size="sm"
                  variant="secondary"
                  isDisabled={disabled}
                  onPress={() => controls.submit(event.seq, { action: 'adjust' })}
                >
                  调整条件
                </Button>
              </>
            )}
            <Button
              type="button"
              variant="ghost"
              size="sm"
              isDisabled={disabled}
              onPress={() => controls.submit(event.seq, { action: 'cancel' })}
            >
              取消
            </Button>
          </div>
        </>
      ) : (
        <div className="flex flex-wrap items-center gap-2 text-xs text-muted">
          <span>
            {card.actionable && expired ? '条件已过期，请重新核对。' : '历史条件，仅供查看。'}
          </span>
          {original && onRevise && (
            <button type="button" className="bi-link-btn" onClick={() => onRevise(original)}>
              编辑原问题
            </button>
          )}
        </div>
      )}
    </section>
  )
}
