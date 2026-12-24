import { ArrowUpRight, Check, Database, Plus } from 'lucide-react'
import { useState } from 'react'
import { MAX_PINNED } from '../../lib/workspace'
import type { TurnContext } from './AssistantTurn'

const DATASET_PREVIEW = 5
const METRIC_PREVIEW = 4

interface DatasetCard {
  key: string
  name: string
  metrics: string[]
  dimensions: string[]
  selectable: boolean
}

/** 仅排版 ConversationCatalog 的完整口径模板，旧消息和其他回复原样显示。 */
export function DialogueText({ payload }: { payload: Record<string, unknown> }) {
  const text = String(payload.text ?? '')
  const lines = text.split(/\r?\n/)
  const [heading = '', description, calculation = '', source = '', dimensions = ''] = lines
  const title = /^(.+?) · (默认口径 v\d+)(?: · (.+))?$/.exec(heading)
  if (
    !payload.metric ||
    !title ||
    lines.length !== 5 ||
    !calculation.startsWith('计算方式为') ||
    !source.startsWith('数据来自') ||
    !dimensions.startsWith('可用维度为')
  ) {
    return <p className="m-0 whitespace-pre-line">{text}</p>
  }
  const [, name, version, unit] = title
  return (
    <div className="bi-definition rounded-xl bg-surface p-4 shadow-[var(--surface-shadow)]">
      <div className="flex flex-wrap items-center gap-2">
        <strong className="text-[18px] leading-snug tracking-tight">{name}</strong>
        <span className="text-muted">{' · '}</span>
        <span className="bi-num rounded-md bg-surface-secondary px-2 py-0.5 text-xs text-muted">
          {version}
        </span>
      </div>
      {description && <p className="mt-1 mb-0">{description}</p>}
      <dl className="my-3 flex flex-wrap gap-3 rounded-lg border-l-3 border-[var(--bi-teal)] bg-[var(--bi-teal-soft)] px-3 py-2.5">
        <div className="min-w-0 flex-[3_1_12rem]">
          <dt className="text-xs text-[var(--bi-teal)]">计算方式</dt>
          <dd className="m-0 mt-1 text-base font-semibold">
            {calculation.slice('计算方式为'.length)}
          </dd>
        </div>
        {unit && (
          <div className="min-w-0 flex-[1_1_4rem]">
            <dt className="text-xs text-[var(--bi-teal)]">结果单位</dt>
            <dd className="m-0 mt-1 text-base font-semibold">{unit}</dd>
          </div>
        )}
      </dl>
      <dl className="m-0 grid grid-cols-[auto_1fr] gap-x-4 gap-y-1 text-[13px]">
        <dt className="text-muted">数据来源</dt>
        <dd className="m-0">{source.slice('数据来自'.length)}</dd>
        <dt className="text-muted">可用维度</dt>
        <dd className="m-0">{dimensions.slice('可用维度为'.length)}</dd>
      </dl>
    </div>
  )
}

/** 纯对话和目录回答不提供取数操作，选择数据时沿用输入框的权限检查与数量上限。 */
export function DialogueReply({
  payload,
  ctx,
}: {
  payload: Record<string, unknown>
  ctx: TurnContext
}) {
  const cards = (payload.datasets ?? []) as DatasetCard[]
  const prompts = ((payload.prompts ?? []) as string[]).filter(
    (q) =>
      !cards
        .slice(0, DATASET_PREVIEW)
        .some((d) =>
          d.metrics.slice(0, METRIC_PREVIEW).some((name) => q === name + '的口径是什么？'),
        ),
  )
  return (
    <section
      aria-label="对话回复"
      className="bi-dialogue flex min-w-0 flex-col gap-3 text-sm leading-relaxed wrap-anywhere"
    >
      <DialogueText payload={payload} />
      {prompts.length > 0 && (
        <div className="flex flex-wrap gap-2">
          {prompts.map((q, i) => (
            <button
              type="button"
              className="inline-flex max-w-full cursor-pointer items-center gap-2 rounded-lg border border-border bg-surface px-3 py-1.5 text-left text-[13px] hover:bg-surface-secondary"
              key={i}
              disabled={ctx.busy}
              onClick={() => ctx.onAsk(q)}
            >
              {q}
              <ArrowUpRight size={14} className="shrink-0 text-muted" aria-hidden="true" />
            </button>
          ))}
        </div>
      )}
      {cards.length > 0 && <DatasetList cards={cards} ctx={ctx} />}
    </section>
  )
}

function DatasetList({ cards, ctx }: { cards: DatasetCard[]; ctx: TurnContext }) {
  const [all, setAll] = useState(false)
  const [search, setSearch] = useState('')
  const searchable = cards.length > DATASET_PREVIEW
  const term = searchable ? search.trim().toLowerCase() : ''
  // 仅过滤本轮已经返回的可见内容，不从全局目录补充指标。
  const visible = term
    ? cards.flatMap((card) => {
        if (card.name.toLowerCase().includes(term)) return [card]
        const metrics = card.metrics.filter((m) => m.toLowerCase().includes(term))
        return metrics.length ? [{ ...card, metrics }] : []
      })
    : all
      ? cards
      : cards.slice(0, DATASET_PREVIEW)

  return (
    <div className="flex min-w-0 flex-col gap-2">
      <div className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted">
        <span>
          {ctx.pinLimitReached ? '已达上限，请先取消一份再选择' : '选择数据集，或点击指标查看口径'}
        </span>
        <span className="bi-num font-medium" role="status">
          已选 {ctx.pinnedKeys.length} / {MAX_PINNED}
        </span>
      </div>
      {searchable && (
        <input
          type="search"
          aria-label="搜索本轮数据集或指标"
          placeholder="搜索本轮数据集或指标"
          className="bi-input w-full min-w-0"
          value={search}
          onChange={(e) => setSearch(e.target.value)}
        />
      )}
      {visible.length ? (
        <ul className="m-0 list-none divide-y divide-separator overflow-hidden rounded-xl border border-separator bg-surface p-0">
          {visible.map((d) => (
            <DatasetRow key={d.key} dataset={d} ctx={ctx} />
          ))}
        </ul>
      ) : (
        <p className="m-0 py-2 text-sm text-muted" role="status">
          本轮没有匹配的数据集或指标。
        </p>
      )}
      {searchable && !term && (
        <button
          className="w-fit cursor-pointer text-xs text-muted underline"
          type="button"
          aria-expanded={all}
          onClick={() => setAll(!all)}
        >
          {all ? '收起' : '查看全部 ' + cards.length + ' 个数据集'}
        </button>
      )}
    </div>
  )
}

function DatasetRow({ dataset: d, ctx }: { dataset: DatasetCard; ctx: TurnContext }) {
  const pinned = ctx.pinnedKeys.includes(d.key)
  const blocked = !pinned && ctx.pinLimitReached
  const toggle = () => (pinned ? ctx.onUnpin(d.key) : ctx.onPin(d.key))
  const extra = d.metrics.slice(METRIC_PREVIEW)
  const metricButton = (name: string, i: number) => (
    <button
      type="button"
      key={i}
      className="inline-flex max-w-full cursor-pointer items-center gap-1.5 rounded-md border border-border bg-surface px-2 py-1 text-left text-xs wrap-anywhere hover:border-[var(--bi-teal)] hover:text-[var(--bi-teal)] disabled:cursor-default disabled:text-muted"
      title={'查看' + name + '的口径'}
      disabled={ctx.busy}
      onClick={() => ctx.onAsk(d.name + '中' + name + '的口径是什么？')}
    >
      {name}
      <ArrowUpRight size={13} className="shrink-0" aria-hidden="true" />
    </button>
  )
  return (
    <li
      className={`flex flex-col gap-2 border-l-3 px-4 py-3 ${pinned ? 'border-l-[var(--bi-teal)] bg-[var(--bi-teal-soft)]' : 'border-l-transparent'}`}
    >
      <div className="flex flex-wrap items-center justify-between gap-2">
        <span className="inline-flex min-w-0 items-center gap-2 text-[15px] font-semibold">
          <Database
            size={17}
            className={pinned ? 'shrink-0 text-[var(--bi-teal)]' : 'shrink-0 text-muted'}
            aria-hidden="true"
          />
          {d.name}
        </span>
        {d.selectable ? (
          <button
            type="button"
            disabled={ctx.busy || blocked}
            onClick={toggle}
            aria-label={pinned ? '已选择 ' + d.name + '，取消选择' : '使用此数据集 ' + d.name}
            className={`inline-flex cursor-pointer items-center gap-1.5 rounded-lg border bg-surface px-2.5 py-1.5 text-xs font-medium hover:bg-surface-secondary disabled:cursor-default disabled:text-muted ${pinned ? 'border-[var(--bi-teal-border)] text-[var(--bi-teal)]' : 'border-border'}`}
          >
            {pinned ? (
              <>
                <Check size={15} aria-hidden="true" />
                已选择
                <span className="border-l border-[var(--bi-teal-border)] pl-1.5">取消</span>
              </>
            ) : (
              <>
                <Plus size={15} aria-hidden="true" />
                使用此数据集
              </>
            )}
          </button>
        ) : (
          <span className="text-xs text-muted">需同时选择关联数据集</span>
        )}
      </div>
      {d.metrics.length > 0 && (
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-xs text-muted">查看口径</span>
          {d.metrics.slice(0, METRIC_PREVIEW).map(metricButton)}
          {extra.length > 0 && (
            <details className="basis-full">
              <summary className="w-fit cursor-pointer text-xs text-muted">
                查看其余 {extra.length} 个指标
              </summary>
              <div className="mt-2 flex flex-wrap gap-2">{extra.map(metricButton)}</div>
            </details>
          )}
        </div>
      )}
      {d.dimensions.length > 0 && (
        <div className="text-[13px] text-muted">维度 · {d.dimensions.join('、')}</div>
      )}
    </li>
  )
}
