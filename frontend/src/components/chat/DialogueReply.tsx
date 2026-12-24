import { Database } from 'lucide-react'
import { useState } from 'react'
import type { TurnContext } from './AssistantTurn'

interface DatasetCard {
  key: string
  name: string
  metrics: string[]
  dimensions: string[]
  selectable: boolean
}

/** 纯对话和目录回答不提供取数操作，选择数据时沿用输入框的权限检查与数量上限。 */
export function DialogueReply({
  payload,
  ctx,
}: {
  payload: Record<string, unknown>
  ctx: TurnContext
}) {
  const [all, setAll] = useState(false)
  const cards = (payload.datasets ?? []) as DatasetCard[]
  const prompts = ((payload.prompts ?? []) as string[]).filter(
    (q) =>
      !cards
        .slice(0, 5)
        .some((d) => d.metrics.slice(0, 4).some((name) => q === name + '的口径是什么？')),
  )
  const visible = all ? cards : cards.slice(0, 5)
  return (
    <section
      aria-label="对话回复"
      className="bi-dialogue flex min-w-0 flex-col gap-3 text-sm leading-relaxed wrap-anywhere"
    >
      <p className="m-0 whitespace-pre-line">{String(payload.text ?? '')}</p>
      {prompts.length > 0 && (
        <div className="flex flex-wrap gap-2">
          {prompts.map((q, i) => (
            <button
              type="button"
              className="cursor-pointer rounded-lg border border-border bg-surface px-3 py-1.5 text-left text-[13px] hover:bg-surface-secondary"
              key={i}
              disabled={ctx.busy}
              onClick={() => ctx.onAsk(q)}
            >
              {q}
            </button>
          ))}
        </div>
      )}
      {cards.length > 0 && (
        <ul className="m-0 list-none divide-y divide-separator rounded-xl border border-separator bg-surface px-4">
          {visible.map((d) => {
            const pinned = ctx.pinnedKeys.includes(d.key)
            const metricButton = (name: string, i: number) => (
              <button
                type="button"
                className="max-w-full cursor-pointer rounded-md border border-border bg-surface-secondary px-2 py-1 text-left text-xs wrap-anywhere hover:bg-surface-tertiary disabled:cursor-default disabled:text-muted"
                key={i}
                title={'查看' + name + '的口径'}
                disabled={ctx.busy}
                onClick={() => ctx.onAsk(d.name + '中' + name + '的口径是什么？')}
              >
                {name}
              </button>
            )
            return (
              <li key={d.key} className="flex flex-col gap-1.5 py-3.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="inline-flex min-w-0 items-center gap-2 font-semibold">
                    <Database size={15} className="shrink-0 text-muted" aria-hidden="true" />
                    {d.name}
                  </span>
                  {d.selectable ? (
                    <button
                      type="button"
                      disabled={pinned || ctx.busy}
                      onClick={() => ctx.onPin(d.key)}
                      aria-label={pinned ? '已选择 ' + d.name : '使用此数据集 ' + d.name}
                      className="cursor-pointer rounded-lg border border-border px-2.5 py-1 text-xs font-medium transition-colors hover:bg-surface-secondary disabled:cursor-default disabled:text-muted"
                    >
                      {pinned ? '已选择' : '使用此数据集'}
                    </button>
                  ) : (
                    <span className="text-xs text-muted">需同时选择关联数据集</span>
                  )}
                </div>
                {d.metrics.length > 0 && (
                  <div className="flex flex-wrap items-center gap-2">
                    <span className="bi-num text-xs text-muted">
                      查看口径 · {d.metrics.length} 个指标
                    </span>
                    {d.metrics.slice(0, 4).map(metricButton)}
                    {d.metrics.length > 4 && (
                      <details className="basis-full">
                        <summary className="w-fit cursor-pointer text-xs font-medium">
                          查看其余 {d.metrics.length - 4} 个指标
                        </summary>
                        <div className="mt-2 flex flex-wrap gap-2">
                          {d.metrics.slice(4).map(metricButton)}
                        </div>
                      </details>
                    )}
                  </div>
                )}
                {d.dimensions.length > 0 && (
                  <div className="text-[13px] text-muted">维度 · {d.dimensions.join('、')}</div>
                )}
              </li>
            )
          })}
        </ul>
      )}
      {cards.length > 5 && (
        <button
          className="w-fit cursor-pointer text-xs text-muted underline"
          type="button"
          aria-expanded={all}
          onClick={() => setAll(!all)}
        >
          {all ? '收起' : '查看全部 ' + cards.length + ' 个数据集'}
        </button>
      )}
    </section>
  )
}
